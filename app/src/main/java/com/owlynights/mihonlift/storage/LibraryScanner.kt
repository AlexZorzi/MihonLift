package com.owlynights.mihonlift.storage

import com.owlynights.mihonlift.data.AppDatabase
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.data.ChapterStatus
import com.owlynights.mihonlift.data.ChapterType

data class ScanResult(
    val chapters: Int,
    val added: Int,
    val removed: Int,
    val redownloaded: Int,
    val autoQueued: Int,
    /**
     * Every chapter-level entry under downloads/ ("source/manga/name"), including ones the scan
     * skipped (unreadable or empty folders, Mihon's "_tmp" / ".tmp" in-progress names, which are
     * also listed under their final name). Used to find backups of chapters that no longer exist.
     */
    val present: Set<String> = emptySet(),
    /** Chapters Mihon downloaded again since we upscaled them: their old backups are stale. */
    val redownloadedPaths: List<String> = emptyList(),
)

/**
 * Walks downloads/<source>/<manga>/<chapter dir | chapter.cbz> and syncs the Room cache.
 * Folders ending in "_tmp" are Mihon downloads in progress and are never touched.
 */
class LibraryScanner(private val db: AppDatabase) {

    private data class Found(
        val relPath: String,
        val source: String,
        val manga: String,
        val name: String,
        val type: ChapterType,
        val doc: DocFile,
        val pageCount: Int,
        val size: Long,
        val lastModified: Long,
        val fingerprint: String,
        val markerHash: String?,
    )

    suspend fun scan(location: MihonLocation, io: ChapterIo, settings: AppSettings): ScanResult {
        val tree = location.tree
        val found = ArrayList<Found>()
        val present = HashSet<String>()
        for (source in tree.list(location.downloads.documentId)) {
            if (!source.isDirectory || source.name.startsWith(".")) continue
            for (manga in tree.list(source.documentId)) {
                if (!manga.isDirectory || manga.name.startsWith(".")) continue
                for (entry in tree.list(manga.documentId)) {
                    val base = "${source.name}/${manga.name}/"
                    present += base + entry.name
                    present += base + entry.name.removeSuffix(TMP_SUFFIX).removeSuffix(".tmp")
                    if (entry.name.endsWith(TMP_SUFFIX) || entry.name.startsWith(".")) continue
                    val rel = "${source.name}/${manga.name}/${entry.name}"
                    if (entry.isDirectory) {
                        val pages = try {
                            io.listPages(entry.documentId)
                        } catch (e: Exception) {
                            continue
                        }
                        if (pages.isEmpty()) continue
                        found += Found(
                            relPath = rel,
                            source = source.name,
                            manga = manga.name,
                            name = entry.name,
                            type = ChapterType.FOLDER,
                            doc = entry,
                            pageCount = pages.size,
                            size = pages.sumOf { it.size },
                            lastModified = maxOf(entry.lastModified, pages.maxOf { it.lastModified }),
                            fingerprint = ChapterIo.fingerprint(pages),
                            markerHash = null,
                        )
                    } else if (entry.name.endsWith(".cbz", ignoreCase = true)) {
                        found += Found(
                            relPath = rel,
                            source = source.name,
                            manga = manga.name,
                            name = entry.name.dropLast(4),
                            type = ChapterType.CBZ,
                            doc = entry,
                            pageCount = 0,
                            size = entry.size,
                            lastModified = entry.lastModified,
                            fingerprint = ChapterIo.cbzFingerprint(entry),
                            markerHash = null,
                        )
                    }
                }
            }
        }

        val dao = db.chapters()
        val existing = dao.getAll().associateBy { it.relPath }
        val now = System.currentTimeMillis()
        var added = 0
        var redownloaded = 0
        var autoQueued = 0
        val clearJournal = ArrayList<String>()
        val redownloadedPaths = ArrayList<String>()
        var backedUp: Set<String>? = null
        val upserts = ArrayList<ChapterEntity>(found.size)

        for (f in found) {
            val old = existing[f.relPath]
            // The worker owns a chapter while it is being upscaled; don't race its writes.
            if (old?.status == ChapterStatus.RUNNING) continue
            var e = if (old == null) {
                added++
                // First time we see this chapter (new install, or a folder an earlier install worked
                // on): recognize our own work from the marker and the originals backup.
                val marker = when (f.type) {
                    ChapterType.FOLDER -> io.readFolderMarker(f.doc.documentId)
                    ChapterType.CBZ -> io.readCbzMarker(f.doc.documentId)
                }
                val backups = backedUp ?: io.backedUpChapters().also { backedUp = it }
                val markerPages = marker?.let { it.optInt("pages") + it.optInt("skipped") } ?: 0
                ChapterEntity(
                    relPath = f.relPath,
                    source = f.source,
                    manga = f.manga,
                    name = f.name,
                    type = f.type,
                    documentId = f.doc.documentId,
                    pageCount = if (f.type == ChapterType.CBZ) markerPages else f.pageCount,
                    sizeBytes = f.size,
                    lastModified = f.lastModified,
                    fingerprint = f.fingerprint,
                    hasBackup = f.relPath in backups,
                    pagesDone = marker?.optInt("pages") ?: 0,
                    pagesSkipped = marker?.optInt("skipped") ?: 0,
                    status = if (marker != null) ChapterStatus.DONE else ChapterStatus.NEW,
                    configHash = marker?.optString("configHash")?.ifEmpty { null },
                    configSummary = marker?.optString("summary")?.ifEmpty { null },
                    doneFingerprint = if (marker != null) f.fingerprint else null,
                    upscaledAt = marker?.optLong("date") ?: 0,
                    seenAt = now,
                )
            } else {
                var status = old.status
                var configHash = old.configHash
                var doneFp = old.doneFingerprint
                var hasBackup = old.hasBackup
                val changedSinceWrite = old.doneFingerprint != null && old.doneFingerprint != f.fingerprint
                when {
                    old.status == ChapterStatus.GONE -> {
                        status = ChapterStatus.NEW
                        clearJournal += f.relPath
                    }
                    old.status in setOf(ChapterStatus.DONE, ChapterStatus.SKIPPED, ChapterStatus.RESTORED) && changedSinceWrite -> {
                        // Mihon re-downloaded the chapter: fresh originals, start over.
                        status = ChapterStatus.NEW
                        configHash = null
                        doneFp = null
                        hasBackup = false
                        redownloaded++
                        clearJournal += f.relPath
                        if (old.hasBackup) redownloadedPaths += f.relPath
                    }
                }
                old.copy(
                    documentId = f.doc.documentId,
                    pageCount = if (f.type == ChapterType.FOLDER) f.pageCount else old.pageCount,
                    sizeBytes = f.size,
                    lastModified = f.lastModified,
                    fingerprint = f.fingerprint,
                    status = status,
                    configHash = configHash,
                    doneFingerprint = doneFp,
                    hasBackup = hasBackup,
                    seenAt = now,
                )
            }
            // No settle check here: the worker waits SETTLE_MILLIS (with "Start now") before touching it.
            if (settings.autoUpscaleNewDownloads && e.status == ChapterStatus.NEW &&
                !settings.isExcluded(e.source, e.mangaKey)
            ) {
                e = e.copy(status = ChapterStatus.PENDING, queuedAt = now)
                autoQueued++
            }
            upserts += e
        }

        val foundPaths = found.mapTo(HashSet()) { it.relPath }
        val removed = existing.values.filter { it.relPath !in foundPaths && it.status != ChapterStatus.RUNNING }.map { it.relPath }
        dao.upsertAll(upserts)
        if (removed.isNotEmpty()) {
            dao.deleteAll(removed)
            db.pages().clearChapters(removed)
        }
        if (clearJournal.isNotEmpty()) db.pages().clearChapters(clearJournal)
        return ScanResult(found.size, added, removed.size, redownloaded, autoQueued, present, redownloadedPaths)
    }

    companion object {
        /** Mihon's in-progress download suffix (Downloader.TMP_DIR_SUFFIX). */
        const val TMP_SUFFIX = "_tmp"

        /** Files changed in the last 2 minutes may still be settling. */
        const val SETTLE_MILLIS = 2 * 60 * 1000L
    }
}
