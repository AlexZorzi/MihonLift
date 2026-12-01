package com.owlynights.mihonlift.storage

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.owlynights.mihonlift.data.AppSettings
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.data.ChapterStatus
import com.owlynights.mihonlift.data.ChapterType
import com.owlynights.mihonlift.data.PageDao
import com.owlynights.mihonlift.data.PageEntity
import com.owlynights.mihonlift.data.PageState
import com.owlynights.mihonlift.engine.PageResult
import com.owlynights.mihonlift.engine.PageUpscaler
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Hooks the worker passes in: cancellation, thermal pause, progress. */
interface ProcessControl {
    /** Suspends while paused (thermal); throws CancellationException when cancelled. */
    suspend fun checkpoint()

    fun isAborted(): Boolean

    fun onPage(index: Int, total: Int, name: String)

    fun onPageFinished(millis: Long)

    /** A verified copy of the original exists now (persist it before anything is overwritten). */
    suspend fun onOriginalSecured()
}

sealed interface ChapterOutcome {
    data class Done(
        val pagesDone: Int,
        val pagesSkipped: Int,
        val pagesFailed: Int,
        val bytesBefore: Long,
        val bytesAfter: Long,
        val fingerprint: String,
        val hasBackup: Boolean,
        val lastError: String?,
    ) : ChapterOutcome

    /** Found our marker in a chapter the database did not know as upscaled. */
    data class AlreadyUpscaled(val configHash: String?, val fingerprint: String, val hasBackup: Boolean) : ChapterOutcome

    data class Gone(val reason: String) : ChapterOutcome

    data class Failed(val reason: String, val pagesDone: Int = 0, val pagesSkipped: Int = 0) : ChapterOutcome

    data object Cancelled : ChapterOutcome
}

data class RestoreOutcome(val restored: Int, val missing: Int, val error: String?, val fingerprint: String?)

/**
 * The ONLY code path that writes into Mihon's downloads tree. Every destructive step is preceded by
 * a verified copy of the original (backup tree, or the app's private storage when backups are off)
 * and followed by a size + decode verification of what was written.
 */
class ChapterIo(
    private val context: Context,
    private val location: MihonLocation,
    private val backups: BackupStore,
    private val pageDao: PageDao,
    private val upscaler: PageUpscaler,
) {
    private val tree get() = location.tree

    // ------------------------------------------------------------------ listing / fingerprints

    fun listPages(dirDocumentId: String): List<DocFile> =
        tree.list(dirDocumentId)
            .filter { !it.isDirectory && ImageFiles.isImage(it.name) { tree.openInput(it.documentId) } }
            .sortedWith { a, b -> ImageFiles.compareNatural(a.name, b.name) }

    fun readFolderMarker(dirDocumentId: String): JSONObject? = try {
        tree.child(dirDocumentId, ImageFiles.MARKER_NAME)?.let { m ->
            tree.openInput(m.documentId).use { JSONObject(it.readBytes().decodeToString()) }
        }
    } catch (e: Exception) {
        null
    }

    /** Our marker inside a CBZ, read from the end of the zip only (no copy of the archive). */
    fun readCbzMarker(documentId: String): JSONObject? = try {
        tree.openReadFd(documentId).use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                ZipTail.readEntry(ch, ImageFiles.MARKER_NAME)?.let { JSONObject(it.decodeToString()) }
            }
        }
    } catch (e: Exception) {
        null
    }

    /** Chapter-level entries in the originals backup ("source/manga/chapter[.cbz]"). */
    fun backedUpChapters(): Set<String> = runCatching { backups.listChapters().toHashSet() }.getOrDefault(emptySet())

    /** Deletes the backed-up originals of these chapters (stale after Mihon re-downloaded them). */
    fun deleteBackups(relPaths: Collection<String>) {
        for (rel in relPaths) {
            runCatching { backups.delete(rel) }
            originalsDir(rel).deleteRecursively()
        }
    }

    /** MihonLift settings mirrored next to the backups (see SettingsRepository.exportJson). */
    fun readSettingsCopy(): JSONObject? =
        runCatching { backups.readMeta(BackupStore.SETTINGS_FILE)?.let { JSONObject(it.decodeToString()) } }.getOrNull()

    fun writeSettingsCopy(json: JSONObject) {
        backups.writeMeta(BackupStore.SETTINGS_FILE, json.toString(2).toByteArray())
    }

    // ------------------------------------------------------------------ upscale

    suspend fun upscale(chapter: ChapterEntity, settings: AppSettings, ctl: ProcessControl): ChapterOutcome = try {
        when (chapter.type) {
            ChapterType.FOLDER -> upscaleFolder(chapter, settings, ctl)
            ChapterType.CBZ -> upscaleCbz(chapter, settings, ctl)
        }
    } catch (e: FileNotFoundException) {
        if (tree.stat(chapter.documentId) == null) {
            ChapterOutcome.Gone("Chapter was deleted")
        } else {
            ChapterOutcome.Failed(e.message ?: "File not found")
        }
    } finally {
        upscaler.cleanWorkDir()
    }

    private suspend fun upscaleFolder(ch: ChapterEntity, s: AppSettings, ctl: ProcessControl): ChapterOutcome {
        inProgressFolders += ch.relPath
        try {
            return upscaleFolderInner(ch, s, ctl)
        } finally {
            inProgressFolders -= ch.relPath
        }
    }

    private suspend fun upscaleFolderInner(ch: ChapterEntity, s: AppSettings, ctl: ProcessControl): ChapterOutcome {
        val dir = tree.stat(ch.documentId)?.takeIf { it.isDirectory } ?: return ChapterOutcome.Gone("Chapter folder is gone")
        val hash = s.configHash
        val live = listPages(dir.documentId)
        val liveByName = live.associateBy { it.name }.toMutableMap()
        val journal = pageDao.forChapter(ch.relPath).associateBy { it.origName }.toMutableMap()

        if (journal.isEmpty()) {
            // No journal (new install, database lost): the backups are the truth. Pages backed up by an
            // earlier run were overwritten with upscaled versions, even if that run stopped before
            // writing the marker, so they must be redone from the backup, never from the live file.
            val backed = backups.list(ch.relPath)
            if (backed.isEmpty()) {
                readFolderMarker(dir.documentId)?.let { marker ->
                    // Upscaled without backups: never upscale an upscaled page.
                    return ChapterOutcome.AlreadyUpscaled(marker.optString("configHash").ifEmpty { null }, fingerprint(live), hasBackup = false)
                }
            } else {
                for ((name, size) in backed) {
                    val base = name.substringBeforeLast('.')
                    val liveName = liveByName.keys.firstOrNull { it == name }
                        ?: liveByName.keys.firstOrNull { it.substringBeforeLast('.') == base } ?: name
                    val row = PageEntity(ch.relPath, name, liveName, PageState.DONE, size, origLocation = LOC_BACKUP, configHash = null)
                    pageDao.put(row)
                    journal[name] = row
                }
            }
        }

        // Drop journal rows whose page no longer exists at all.
        for (row in journal.values.toList()) {
            if (row.origName !in liveByName && row.liveName !in liveByName) {
                pageDao.put(row.copy(state = PageState.SKIPPED, note = "missing"))
                journal.remove(row.origName)
            }
        }
        val journalLiveNames = journal.values.map { it.liveName }.toSet()
        val logical = (journal.keys + live.map { it.name }.filter { it !in journalLiveNames || it in journal })
            .distinct()
            .sortedWith(ImageFiles.naturalOrder)
        if (logical.isEmpty()) return ChapterOutcome.Failed("No pages found")

        var done = 0
        var skipped = 0
        var failed = 0
        var consecutiveEngineFailures = 0
        var before = 0L
        var after = 0L
        var lastError: String? = null

        logical.forEachIndexed { index, orig ->
            ctl.checkpoint()
            ctl.onPage(index, logical.size, orig)
            val row = journal[orig]
            val fresh = row?.configHash == hash

            if (row != null && fresh && row.state == PageState.DONE) {
                val f = liveByName[row.liveName]
                if (f != null && f.size == row.writtenSize) {
                    done++
                    before += row.origSize
                    after += f.size
                    return@forEachIndexed
                }
            }
            if (row != null && fresh && row.state == PageState.SKIPPED && orig in liveByName) {
                skipped++
                return@forEachIndexed
            }

            // ---- load the original bytes
            val fromBackup = row?.origLocation == LOC_BACKUP && backups.size("${ch.relPath}/$orig") == row.origSize
            val cacheFile = File(originalsDir(ch.relPath), orig)
            val fromCache = !fromBackup && row?.origLocation == LOC_CACHE && cacheFile.length() == row.origSize
            val bytes: ByteArray = when {
                fromBackup -> backups.openInput("${ch.relPath}/$orig")!!.use { it.readBytes() }
                fromCache -> cacheFile.readBytes()
                row != null && row.state == PageState.DONE -> {
                    // Upscaled before, original not kept (backups off): leave it as it is.
                    done++
                    liveByName[row.liveName]?.let { after += it.size }
                    before += row.origSize
                    return@forEachIndexed
                }
                else -> {
                    val f = liveByName[orig] ?: return@forEachIndexed
                    tree.openInput(f.documentId).use { it.readBytes() }
                }
            }
            val originalIsSafe = fromBackup || fromCache
            val wasModified = originalIsSafe

            val result = upscaler.process(bytes, orig, s, ctl::isAborted)
            when (result) {
                PageResult.Aborted -> return ChapterOutcome.Cancelled

                is PageResult.Skipped, is PageResult.Failed -> {
                    if (wasModified) {
                        // The live file may be an older upscale or half-written: put the original back.
                        writeLiveVerified(dir.documentId, orig, liveByName, bytes.size.toLong(), verifyDecode = false) {
                            bytes.inputStream()
                        }
                        row!!.liveName.takeIf { it != orig }?.let { n -> liveByName.remove(n)?.let { tree.delete(it.documentId) } }
                    }
                    if (result is PageResult.Skipped) {
                        skipped++
                        pageDao.put(
                            (row ?: PageEntity(ch.relPath, orig, orig, PageState.SKIPPED, bytes.size.toLong(), origLocation = LOC_NONE))
                                .copy(state = PageState.SKIPPED, liveName = orig, configHash = hash, note = result.reason),
                        )
                    } else {
                        result as PageResult.Failed
                        failed++
                        lastError = "$orig: ${result.reason}"
                        if (result.engineFailure) consecutiveEngineFailures++
                        if (consecutiveEngineFailures >= 3) {
                            return ChapterOutcome.Failed(result.reason, done, skipped)
                        }
                    }
                }

                is PageResult.Upscaled -> {
                    consecutiveEngineFailures = 0
                    // ---- 1. secure the original before touching the live file
                    var loc = row?.origLocation ?: LOC_NONE
                    if (!originalIsSafe) {
                        loc = secureFolderOriginal(ch.relPath, orig, bytes, s.backups)
                        pageDao.put(
                            PageEntity(ch.relPath, orig, row?.liveName ?: orig, PageState.BACKED_UP, bytes.size.toLong(), origLocation = loc),
                        )
                    }

                    // ---- 2. pick the name (never clobber another page)
                    var target = result.outputName
                    if (target != orig && target in liveByName && target != row?.liveName) {
                        target = orig
                    }

                    // ---- 3. overwrite / create + verify
                    try {
                        writeLiveVerified(dir.documentId, target, liveByName, result.file.length(), verifyDecode = true) {
                            result.file.inputStream()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Write failed for ${ch.relPath}/$target", e)
                        if (tree.stat(dir.documentId) == null) return ChapterOutcome.Gone("Chapter was deleted")
                        runCatching {
                            writeLiveVerified(dir.documentId, orig, liveByName, bytes.size.toLong(), verifyDecode = false) {
                                bytes.inputStream()
                            }
                            if (target != orig) liveByName.remove(target)?.let { tree.delete(it.documentId) }
                        }
                        return ChapterOutcome.Failed("Write failed for $orig: ${e.message}", done, skipped)
                    }
                    if (target != orig) {
                        liveByName.remove(orig)?.let { tree.delete(it.documentId) }
                    }
                    row?.liveName?.takeIf { it != target && it != orig }?.let { n ->
                        liveByName.remove(n)?.let { tree.delete(it.documentId) }
                    }
                    pageDao.put(
                        PageEntity(
                            chapterPath = ch.relPath,
                            origName = orig,
                            liveName = target,
                            state = PageState.DONE,
                            origSize = bytes.size.toLong(),
                            writtenSize = result.file.length(),
                            origLocation = loc,
                            configHash = hash,
                            note = "${result.srcWidth}x${result.srcHeight} -> ${result.width}x${result.height}",
                        ),
                    )
                    done++
                    before += bytes.size
                    after += result.file.length()
                    ctl.onPageFinished(result.millis)
                    result.file.delete()
                }
            }
        }

        if (done > 0 || skipped > 0) {
            writeFolderMarker(dir.documentId, s, done, skipped)
        }
        val rows = pageDao.forChapter(ch.relPath)
        val hasBackup = rows.filter { it.state == PageState.DONE }.let { d -> d.isNotEmpty() && d.all { it.origLocation == LOC_BACKUP } }
        if (!s.backups && failed == 0) {
            originalsDir(ch.relPath).deleteRecursively()
        }
        return ChapterOutcome.Done(
            pagesDone = done,
            pagesSkipped = skipped,
            pagesFailed = failed,
            bytesBefore = before,
            bytesAfter = after,
            fingerprint = fingerprint(listPages(dir.documentId)),
            hasBackup = hasBackup,
            lastError = lastError,
        )
    }

    private fun secureFolderOriginal(chapterRel: String, name: String, bytes: ByteArray, useBackups: Boolean): String {
        return if (useBackups) {
            val written = backups.write("$chapterRel/$name", bytes.inputStream())
            if (written != bytes.size.toLong()) throw IOException("Backup verification failed for $name ($written != ${bytes.size})")
            LOC_BACKUP
        } else {
            val f = File(originalsDir(chapterRel), name)
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
            if (f.length() != bytes.size.toLong()) throw IOException("Could not keep original of $name")
            LOC_CACHE
        }
    }

    /**
     * Overwrites (or creates) [name] in the chapter folder with "wt", then checks the stored size and,
     * optionally, that the file decodes. Throws on any mismatch.
     */
    private fun writeLiveVerified(
        dirId: String,
        name: String,
        liveByName: MutableMap<String, DocFile>,
        expectedSize: Long,
        verifyDecode: Boolean,
        source: () -> InputStream,
    ): DocFile {
        val doc = liveByName[name] ?: tree.createFile(dirId, name)
        tree.openOutputTruncate(doc.documentId).use { out -> source().use { it.copyTo(out) } }
        val st = tree.stat(doc.documentId) ?: throw FileNotFoundException(name)
        if (st.size != expectedSize) throw IOException("Size mismatch after write: ${st.size} != $expectedSize")
        if (verifyDecode) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            tree.openInput(doc.documentId).use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) throw IOException("Written page does not decode")
        }
        liveByName[name] = st
        return st
    }

    private fun markerJson(s: AppSettings, done: Int, skipped: Int): ByteArray = JSONObject()
        .put("app", "MihonLift")
        .put("configHash", s.configHash)
        .put("model", s.engineConfig.model.id)
        .put("scale", s.engineConfig.effectiveScale)
        .put("noise", s.engineConfig.effectiveNoise)
        .put("summary", s.configSummary(context))
        .put("date", System.currentTimeMillis())
        .put("pages", done)
        .put("skipped", skipped)
        .toString(2)
        .toByteArray()

    private fun writeFolderMarker(dirId: String, s: AppSettings, done: Int, skipped: Int) {
        val bytes = markerJson(s, done, skipped)
        val doc = tree.child(dirId, ImageFiles.MARKER_NAME) ?: tree.createFile(dirId, ImageFiles.MARKER_NAME)
        tree.openOutputTruncate(doc.documentId).use { it.write(bytes) }
    }

    private suspend fun upscaleCbz(ch: ChapterEntity, s: AppSettings, ctl: ProcessControl): ChapterOutcome {
        val doc = tree.stat(ch.documentId) ?: return ChapterOutcome.Gone("Chapter file is gone")
        val work = File(context.cacheDir, "work/cbz-${key(ch.relPath)}").apply {
            deleteRecursively()
            mkdirs()
        }
        // Finished pages outlive the run when it is stopped (Android ends background work after
        // ~10 minutes): the next run reuses them instead of starting the chapter over.
        val progress = CbzProgress(File(context.noBackupFilesDir, "cbz-progress/${key(ch.relPath)}"))
        CbzProgress.deleteStale(File(context.noBackupFilesDir, "cbz-progress"))
        var keepProgress = false
        val finishedPages = java.util.concurrent.ConcurrentHashMap<String, File>()
        inProgressCbz[ch.relPath] = finishedPages
        val keep = originalsDir(ch.relPath)
        val keptOriginal = File(keep, "original.cbz")
        val keptOk = File(keep, "original.ok")
        try {
            // ---- 1. get the original into the cache. Decide from the files themselves, not the DB:
            // the live .cbz carries our marker once upscaled; then the original is the backup.
            val src = File(work, "src.cbz")
            tree.openInput(doc.documentId).use { input -> src.outputStream().use { input.copyTo(it) } }
            if (src.length() != doc.size) return ChapterOutcome.Failed("Chapter is still being written")
            val liveMarker: JSONObject? = try {
                ZipFile(src).use { z ->
                    z.getEntry(ImageFiles.MARKER_NAME)?.let { m -> runCatching { JSONObject(z.getInputStream(m).readBytes().decodeToString()) }.getOrDefault(JSONObject()) }
                }
            } catch (e: Exception) {
                // Unreadable live archive (e.g. interrupted overwrite): only the kept original can help.
                JSONObject().put("unreadable", true)
            }
            var originalIsSafe = false
            var hadBackup = false
            if (liveMarker != null) {
                val backupSize = backups.size(ch.relPath)
                when {
                    backupSize != null && backupSize > 0 -> {
                        backups.openInput(ch.relPath)!!.use { input -> src.outputStream().use { input.copyTo(it) } }
                        if (src.length() != backupSize) return ChapterOutcome.Failed("Could not read the backup")
                        hadBackup = true
                    }
                    keptOk.exists() && keptOriginal.exists() -> keptOriginal.copyTo(src, overwrite = true)
                    liveMarker.optBoolean("unreadable") -> return ChapterOutcome.Failed("Archive is unreadable and no original is kept")
                    else -> return ChapterOutcome.AlreadyUpscaled(liveMarker.optString("configHash").ifEmpty { null }, cbzFingerprint(doc), hasBackup = false)
                }
                originalIsSafe = true
            }

            // Pages from a stopped run, if it worked on this exact archive with these settings.
            val resumed = progress.open(sha256(src), s.configHash)
            for ((name, page) in resumed) finishedPages[name] = page.file
            if (resumed.isNotEmpty()) Log.i(TAG, "Resuming ${ch.relPath}: ${resumed.size} page(s) already done")

            val out = File(work, "out.cbz")
            var done = 0
            var skipped = 0
            var failed = 0
            var consecutiveEngineFailures = 0
            var before = 0L
            var after = 0L
            var lastError: String? = null
            var total: Int

            ZipFile(src).use { zip ->
                val entries = zip.entries().toList()
                val images = entries.filter { e ->
                    !e.isDirectory && e.name != ImageFiles.MARKER_NAME && ImageFiles.isImage(e.name.substringAfterLast('/')) { zip.getInputStream(e) }
                }.toSet()
                total = images.size
                if (total == 0) return ChapterOutcome.Failed("No pages found")
                val usedNames = entries.map { it.name }.toMutableSet()
                var processed = 0

                ZipOutputStream(out.outputStream().buffered()).use { zos ->
                    for (e in entries) {
                        if (e.name == ImageFiles.MARKER_NAME) continue
                        if (e.isDirectory) {
                            zos.putNextEntry(ZipEntry(e.name))
                            zos.closeEntry()
                            continue
                        }
                        val bytes = zip.getInputStream(e).use { it.readBytes() }
                        if (e !in images) {
                            putLike(zos, e, e.name, bytes)
                            continue
                        }
                        ctl.checkpoint()
                        val index = processed++
                        before += bytes.size
                        resumed[e.name]?.let { page ->
                            val dirPrefix = e.name.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                            var outName = dirPrefix + page.outputName
                            if (outName != e.name && outName in usedNames) outName = e.name
                            usedNames += outName
                            val data = page.file.readBytes()
                            putStored(zos, outName, data, e.time)
                            after += data.size
                            done++
                            continue
                        }
                        // Not for reused pages: the progress jumps straight to the first page left to do.
                        ctl.onPage(index, total, e.name)
                        when (val r = upscaler.process(bytes, e.name.substringAfterLast('/'), s, ctl::isAborted)) {
                            PageResult.Aborted -> {
                                keepProgress = true
                                return ChapterOutcome.Cancelled
                            }
                            is PageResult.Upscaled -> {
                                consecutiveEngineFailures = 0
                                val dirPrefix = e.name.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                                var outName = dirPrefix + r.outputName
                                if (outName != e.name && outName in usedNames) outName = e.name
                                usedNames += outName
                                // Kept until the chapter is written: for the preview, and to resume a stopped run.
                                val page = progress.add(e.name, r.outputName, r.file)
                                val data = page.readBytes()
                                putStored(zos, outName, data, e.time)
                                after += data.size
                                done++
                                finishedPages[e.name] = page
                                ctl.onPageFinished(r.millis)
                                r.file.delete()
                            }
                            is PageResult.Skipped -> {
                                putLike(zos, e, e.name, bytes)
                                after += bytes.size
                                skipped++
                            }
                            is PageResult.Failed -> {
                                putLike(zos, e, e.name, bytes)
                                after += bytes.size
                                failed++
                                lastError = "${e.name}: ${r.reason}"
                                if (r.engineFailure && ++consecutiveEngineFailures >= 3) {
                                    return ChapterOutcome.Failed(r.reason, done, skipped)
                                }
                            }
                        }
                    }
                    val marker = ZipEntry(ImageFiles.MARKER_NAME).apply { method = ZipEntry.DEFLATED }
                    zos.putNextEntry(marker)
                    zos.write(markerJson(s, done, skipped))
                    zos.closeEntry()
                }
            }

            if (done == 0) {
                // Nothing got larger: leave the .cbz untouched.
                return ChapterOutcome.Done(0, skipped, failed, before, before, cbzFingerprint(doc), hadBackup, lastError)
            }

            // ---- 2. verify the new archive in the cache
            val outCount = ZipFile(out).use { z -> z.entries().toList().count { !it.isDirectory && ImageFiles.hasImageExtension(it.name) } }
            val srcCount = ZipFile(src).use { z -> z.entries().toList().count { !it.isDirectory && ImageFiles.hasImageExtension(it.name) } }
            if (outCount != srcCount) return ChapterOutcome.Failed("Archive verification failed ($outCount != $srcCount pages)")

            // ---- 3. secure the original
            var hasBackup = hadBackup
            if (!originalIsSafe) {
                if (s.backups) {
                    val written = src.inputStream().use { backups.write(ch.relPath, it) }
                    if (written != src.length()) return ChapterOutcome.Failed("Backup verification failed ($written != ${src.length()})")
                    hasBackup = true
                } else {
                    keep.mkdirs()
                    src.copyTo(keptOriginal, overwrite = true)
                    if (keptOriginal.length() != src.length()) return ChapterOutcome.Failed("Could not keep the original")
                    keptOk.writeText("ok")
                }
                ctl.onOriginalSecured()
            }

            // ---- 4. overwrite in place ("wt") + verify; never rename the .cbz
            ctl.checkpoint()
            try {
                tree.openOutputTruncate(doc.documentId).use { o -> out.inputStream().use { it.copyTo(o) } }
                val st = tree.stat(doc.documentId) ?: throw FileNotFoundException(doc.name)
                if (st.size != out.length()) throw IOException("Size mismatch after write: ${st.size} != ${out.length()}")
                val liveCount = countZipImages { tree.openInput(doc.documentId) }
                if (liveCount != outCount) throw IOException("Written archive has $liveCount pages, expected $outCount")
            } catch (e: Exception) {
                Log.e(TAG, "CBZ write failed for ${ch.relPath}", e)
                if (tree.stat(doc.documentId) == null) return ChapterOutcome.Gone("Chapter was deleted")
                runCatching { tree.openOutputTruncate(doc.documentId).use { o -> src.inputStream().use { it.copyTo(o) } } }
                return ChapterOutcome.Failed("Write failed: ${e.message}", done, skipped)
            }

            if (!s.backups) keep.deleteRecursively()
            val newDoc = tree.stat(doc.documentId) ?: doc
            return ChapterOutcome.Done(done, skipped, failed, before, after, cbzFingerprint(newDoc), hasBackup, lastError)
        } catch (e: kotlinx.coroutines.CancellationException) {
            keepProgress = true
            throw e
        } finally {
            inProgressCbz.remove(ch.relPath)
            work.deleteRecursively()
            if (!keepProgress) progress.delete()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Upscaled pages of one CBZ chapter, kept across runs. index.json ties them to the source
     * archive (SHA-256) and the settings (configHash); anything else starts over.
     */
    private class CbzProgress(private val dir: File) {
        data class Page(val file: File, val outputName: String)

        private val pagesDir = File(dir, "pages")
        private val indexFile = File(dir, "index.json")
        private var index = JSONObject()

        /** Pages done by an earlier run for this source and config (entry name -> page); resets otherwise. */
        fun open(sourceHash: String, configHash: String): Map<String, Page> {
            val old = runCatching { JSONObject(indexFile.readText()) }.getOrNull()
            val valid = old != null && old.optString("source") == sourceHash && old.optString("config") == configHash
            if (!valid) {
                dir.deleteRecursively()
                index = JSONObject().put("source", sourceHash).put("config", configHash).put("pages", JSONObject())
                pagesDir.mkdirs()
                save()
                return emptyMap()
            }
            index = old!!
            pagesDir.mkdirs()
            val pages = index.getJSONObject("pages")
            return pages.keys().asSequence().mapNotNull { name ->
                val p = pages.getJSONObject(name)
                val f = File(pagesDir, p.getString("file"))
                if (f.isFile && f.length() == p.optLong("size", -1)) name to Page(f, p.getString("name")) else null
            }.toMap()
        }

        /** Moves the encoded page in and records it; returns the kept file. */
        fun add(entryName: String, outputName: String, encoded: File): File {
            val f = File(pagesDir, "${key(entryName)}_$outputName")
            if (!encoded.renameTo(f)) {
                encoded.copyTo(f, overwrite = true)
                encoded.delete()
            }
            index.getJSONObject("pages").put(entryName, JSONObject().put("file", f.name).put("name", outputName).put("size", f.length()))
            save()
            return f
        }

        fun delete() {
            dir.deleteRecursively()
        }

        private fun save() {
            dir.mkdirs()
            val tmp = File(dir, "index.json.tmp")
            tmp.writeText(index.toString())
            if (!tmp.renameTo(indexFile)) {
                indexFile.delete()
                tmp.renameTo(indexFile)
            }
        }

        companion object {
            /** Progress for chapters that were never resumed (dequeued, deleted, ...): drop after 14 days. */
            fun deleteStale(root: File) {
                val cutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000
                root.listFiles()?.filter { File(it, "index.json").lastModified() < cutoff }?.forEach { it.deleteRecursively() }
            }
        }
    }

    private fun countZipImages(open: () -> InputStream): Int {
        var n = 0
        ZipInputStream(open().buffered()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (!e.isDirectory && ImageFiles.hasImageExtension(e.name)) n++
            }
        }
        return n
    }

    private fun putStored(zos: ZipOutputStream, name: String, data: ByteArray, time: Long) {
        val crc = CRC32().apply { update(data) }
        val e = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = data.size.toLong()
            compressedSize = data.size.toLong()
            this.crc = crc.value
            if (time > 0) this.time = time
        }
        zos.putNextEntry(e)
        zos.write(data)
        zos.closeEntry()
    }

    private fun putLike(zos: ZipOutputStream, orig: ZipEntry, name: String, data: ByteArray) {
        if (orig.method == ZipEntry.STORED) {
            putStored(zos, name, data, orig.time)
        } else {
            val e = ZipEntry(name).apply {
                method = ZipEntry.DEFLATED
                if (orig.time > 0) time = orig.time
            }
            zos.putNextEntry(e)
            zos.write(data)
            zos.closeEntry()
        }
    }

    // ------------------------------------------------------------------ restore

    suspend fun restore(ch: ChapterEntity): RestoreOutcome = when (ch.type) {
        ChapterType.FOLDER -> restoreFolder(ch)
        ChapterType.CBZ -> restoreCbz(ch)
    }

    private suspend fun restoreFolder(ch: ChapterEntity): RestoreOutcome {
        val dir = tree.stat(ch.documentId)?.takeIf { it.isDirectory } ?: return RestoreOutcome(0, 0, "Chapter folder is gone", null)
        val liveByName = tree.list(dir.documentId).filter { !it.isDirectory }.associateBy { it.name }.toMutableMap()
        var rows = pageDao.forChapter(ch.relPath).filter { it.state == PageState.DONE || it.state == PageState.BACKED_UP }
        if (rows.isEmpty()) {
            // Journal lost (app data cleared): rebuild it from the backup folder. A converted page has
            // the same base name with another extension.
            rows = backups.list(ch.relPath).map { (name, size) ->
                val base = name.substringBeforeLast('.')
                val live = liveByName.keys.firstOrNull { it == name } ?: liveByName.keys.firstOrNull { it.substringBeforeLast('.') == base } ?: name
                PageEntity(ch.relPath, name, live, PageState.DONE, size, origLocation = LOC_BACKUP)
            }
        }
        var restored = 0
        var missing = 0
        for (row in rows) {
            val rel = "${ch.relPath}/${row.origName}"
            val cache = File(originalsDir(ch.relPath), row.origName)
            val open: (() -> InputStream)? = when {
                row.origLocation == LOC_BACKUP && backups.size(rel) == row.origSize -> { { backups.openInput(rel)!! } }
                row.origLocation == LOC_CACHE && cache.length() == row.origSize -> { { cache.inputStream() } }
                else -> null
            }
            if (open == null) {
                missing++
                continue
            }
            try {
                writeLiveVerified(dir.documentId, row.origName, liveByName, row.origSize, verifyDecode = false, source = open)
                if (row.liveName != row.origName) liveByName.remove(row.liveName)?.let { tree.delete(it.documentId) }
                restored++
            } catch (e: Exception) {
                return RestoreOutcome(restored, missing, "Restore failed for ${row.origName}: ${e.message}", null)
            }
        }
        liveByName.remove(ImageFiles.MARKER_NAME)?.let { tree.delete(it.documentId) }
        if (missing == 0) {
            backups.delete(ch.relPath)
            originalsDir(ch.relPath).deleteRecursively()
            pageDao.clearChapter(ch.relPath)
        }
        return RestoreOutcome(restored, missing, if (missing > 0) "$missing page(s) have no original" else null, fingerprint(listPages(dir.documentId)))
    }

    private suspend fun restoreCbz(ch: ChapterEntity): RestoreOutcome {
        val doc = tree.stat(ch.documentId) ?: return RestoreOutcome(0, 0, "Chapter file is gone", null)
        val keptOriginal = File(originalsDir(ch.relPath), "original.cbz")
        val size = backups.size(ch.relPath)
        val open: () -> InputStream = when {
            size != null -> { { backups.openInput(ch.relPath)!! } }
            keptOriginal.exists() -> { { keptOriginal.inputStream() } }
            else -> return RestoreOutcome(0, 1, "No backup of this chapter", null)
        }
        val expected = size ?: keptOriginal.length()
        try {
            tree.openOutputTruncate(doc.documentId).use { o -> open().use { it.copyTo(o) } }
            val st = tree.stat(doc.documentId) ?: throw FileNotFoundException(doc.name)
            if (st.size != expected) throw IOException("Size mismatch after restore: ${st.size} != $expected")
            backups.delete(ch.relPath)
            originalsDir(ch.relPath).deleteRecursively()
            pageDao.clearChapter(ch.relPath)
            return RestoreOutcome(1, 0, null, cbzFingerprint(st))
        } catch (e: Exception) {
            return RestoreOutcome(0, 0, "Restore failed: ${e.message}", null)
        }
    }

    // ------------------------------------------------------------------ preview (read only)

    /** Before / after pages of a chapter, for the compare screen. */
    inner class Preview(
        val pages: List<String>,
        private val loadOriginal: suspend (Int) -> ByteArray?,
        private val loadCurrent: suspend (Int) -> ByteArray?,
        private val loadPending: suspend (Int) -> Boolean,
        private val onClose: () -> Unit,
    ) : AutoCloseable {
        suspend fun original(i: Int): ByteArray? = runCatching { loadOriginal(i) }.getOrNull()
        suspend fun current(i: Int): ByteArray? = runCatching { loadCurrent(i) }.getOrNull()

        /** The chapter is being upscaled and this page isn't done yet: "current" is still the original. */
        suspend fun pending(i: Int): Boolean = runCatching { loadPending(i) }.getOrDefault(false)
        override fun close() = onClose()
    }

    /** [configHash]: the settings the chapter is being upscaled with (folder pages done with older ones count as pending). */
    suspend fun openPreview(ch: ChapterEntity, configHash: String? = null): Preview? {
        // Never upscaled, or its originals restored: the live pages ARE the originals, so there is
        // no upscaled version to show.
        val notUpscaled = ch.status in setOf(ChapterStatus.NEW, ChapterStatus.RESTORED, ChapterStatus.EXCLUDED)
        val preview = openPreviewFiles(ch, configHash) ?: return null
        if (!notUpscaled) return preview
        // A folder chapter stopped part way (paused, then removed from the queue) keeps the pages it
        // finished: those are upscaled on disk. A CBZ is only replaced once every page is done.
        val done = if (ch.type == ChapterType.FOLDER) {
            pageDao.forChapter(ch.relPath).filter { it.state == PageState.DONE }.mapTo(HashSet()) { it.origName }
        } else {
            emptySet()
        }
        return Preview(
            preview.pages,
            { preview.original(it) },
            { i -> if (preview.pages[i] in done) preview.current(i) else null },
            { i -> preview.pages[i] !in done },
            { preview.close() },
        )
    }

    private suspend fun openPreviewFiles(ch: ChapterEntity, configHash: String?): Preview? = when (ch.type) {
        ChapterType.FOLDER -> {
            val rows = pageDao.forChapter(ch.relPath).associateBy { it.origName }
            val live = listPages(ch.documentId)
            val liveByName = live.associateBy { it.name }
            val liveNames = rows.values.map { it.liveName }.toSet()
            val names = (rows.keys + live.map { it.name }.filter { it !in liveNames }).distinct().sortedWith(ImageFiles.naturalOrder)
            Preview(
                pages = names,
                loadOriginal = { i ->
                    val n = names[i]
                    val row = rows[n]
                    val cache = File(originalsDir(ch.relPath), n)
                    when {
                        row == null || row.state == PageState.SKIPPED -> liveByName[n]?.let { f -> tree.openInput(f.documentId).use { it.readBytes() } }
                        row.origLocation == LOC_BACKUP -> backups.openInput("${ch.relPath}/$n")?.use { it.readBytes() }
                        cache.exists() -> cache.readBytes()
                        else -> null
                    }
                },
                loadCurrent = { i ->
                    // Looked up now, not at open: a page upscaled since may have a new name (.avif -> .webp).
                    val n = names[i]
                    val liveName = pageDao.forChapter(ch.relPath).firstOrNull { it.origName == n }?.liveName ?: n
                    tree.child(ch.documentId, liveName)?.let { f -> tree.openInput(f.documentId).use { it.readBytes() } }
                },
                loadPending = { i ->
                    ch.relPath in inProgressFolders &&
                        pageDao.forChapter(ch.relPath).firstOrNull { it.origName == names[i] }.let { row ->
                            // Not done in this run yet: missing, backed up only, or done with older settings.
                            row == null || row.state != PageState.DONE || (configHash != null && row.configHash != configHash)
                        }
                },
                onClose = {},
            )
        }
        ChapterType.CBZ -> {
            val dir = File(context.cacheDir, "preview/${key(ch.relPath)}").apply {
                deleteRecursively()
                mkdirs()
            }
            val liveFile = File(dir, "live.cbz")
            tree.openInput(ch.documentId).use { input -> liveFile.outputStream().use { input.copyTo(it) } }
            val origFile = File(dir, "orig.cbz")
            val kept = File(originalsDir(ch.relPath), "original.cbz")
            val hasOrig = (backups.openInput(ch.relPath) ?: kept.takeIf { it.exists() }?.inputStream())
                ?.use { input -> origFile.outputStream().use { input.copyTo(it) }; true } ?: false
            val liveZip = ZipFile(liveFile)
            val origZip = if (hasOrig) ZipFile(origFile) else null
            fun imageNames(z: ZipFile) = z.entries().toList().filter { !it.isDirectory && ImageFiles.hasImageExtension(it.name) }
                .map { it.name }.sortedWith(ImageFiles.naturalOrder)
            val liveNames = imageNames(liveZip)
            val origNames = origZip?.let { imageNames(it) }
            val liveByBase = liveNames.associateBy { it.substringBeforeLast('.') }
            val names = origNames ?: liveNames
            Preview(
                pages = names,
                loadOriginal = { i -> (origZip ?: liveZip).let { z -> z.getInputStream(z.getEntry(names[i])).use { it.readBytes() } } },
                loadCurrent = { i ->
                    // Being upscaled: finished pages are in the work dir until the .cbz is replaced.
                    inProgressCbz[ch.relPath]?.get(names[i])?.let { f -> runCatching { f.readBytes() }.getOrNull() }
                        ?: liveByBase[names[i].substringBeforeLast('.')]?.let { n ->
                            liveZip.getInputStream(liveZip.getEntry(n)).use { it.readBytes() }
                        }
                },
                loadPending = { i -> inProgressCbz[ch.relPath]?.let { !it.containsKey(names[i]) } ?: false },
                onClose = {
                    runCatching { liveZip.close() }
                    runCatching { origZip?.close() }
                    dir.deleteRecursively()
                },
            )
        }
    }

    /** First page of a chapter (for library covers). */
    fun firstPageBytes(type: ChapterType, documentId: String): ByteArray? = try {
        when (type) {
            ChapterType.FOLDER -> listPages(documentId).firstOrNull()?.let { f -> tree.openInput(f.documentId).use { it.readBytes() } }
            ChapterType.CBZ -> {
                // Mihon writes STORED entries with data descriptors, which ZipInputStream cannot read:
                // copy to the cache and use the central directory.
                val tmp = File(context.cacheDir, "cover-${key(documentId)}.cbz")
                try {
                    tree.openInput(documentId).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    ZipFile(tmp).use { z ->
                        z.entries().toList()
                            .filter { !it.isDirectory && ImageFiles.hasImageExtension(it.name) }
                            .minWithOrNull { a, b -> ImageFiles.compareNatural(a.name, b.name) }
                            ?.let { e -> z.getInputStream(e).use { it.readBytes() } }
                    }
                } finally {
                    tmp.delete()
                }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "firstPageBytes failed", e)
        null
    }

    // ------------------------------------------------------------------ helpers

    private fun originalsDir(chapterRel: String) = File(context.noBackupFilesDir, "originals/${key(chapterRel)}")

    /**
     * Deletes the originals of chapters that no longer exist in Mihon's downloads/ (manga removed,
     * chapter deleted): the backup store entries and MihonLift's own kept copies. [present] must
     * come from a complete scan. Returns the number of chapters whose originals were deleted.
     */
    fun deleteOrphanOriginals(present: Set<String>, stillTracked: Set<String>): Int {
        val keep = present + stillTracked
        val entries = backups.listChapters()
        // An empty downloads listing next to existing backups looks like a storage glitch (SD card
        // not mounted, folder moved): never treat it as "everything was deleted".
        if (present.isEmpty() && entries.isNotEmpty()) {
            Log.w(TAG, "Downloads look empty; not deleting ${entries.size} backups")
            return 0
        }
        var deleted = 0
        for (rel in entries) {
            if (rel in keep) continue
            if (runCatching { backups.delete(rel) }.getOrDefault(false)) {
                deleted++
                Log.i(TAG, "Deleted originals of removed chapter $rel")
            }
        }
        // Kept copies in app storage are named by key(relPath).
        val keepKeys = keep.mapTo(HashSet()) { key(it) }
        File(context.noBackupFilesDir, "originals").listFiles()?.forEach { dir ->
            if (dir.isDirectory && dir.name !in keepKeys && dir.deleteRecursively()) deleted++
        }
        return deleted
    }

    companion object {
        private const val TAG = "ChapterIo"

        /**
         * CBZ chapters being upscaled: relPath -> (original entry name -> finished page in the work
         * dir). The live .cbz is only replaced at the end, so the preview reads finished pages here.
         */
        private val inProgressCbz = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, File>>()

        /** Folder chapters being upscaled (their pages are written in place as they finish). */
        private val inProgressFolders = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        const val LOC_BACKUP = "backup"
        const val LOC_CACHE = "cache"
        const val LOC_NONE = "none"

        fun key(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

        fun fingerprint(pages: List<DocFile>): String {
            val md = MessageDigest.getInstance("SHA-1")
            // Names + sizes only: mtimes on FUSE / SD cards settle after a write and would look like a change.
            // A Mihon re-download always brings back the original sizes, which differ from ours.
            pages.sortedBy { it.name }.forEach { md.update("${it.name}|${it.size}\n".toByteArray()) }
            return md.digest().joinToString("") { "%02x".format(it) }.take(16)
        }

        fun cbzFingerprint(doc: DocFile): String = "size:${doc.size}"
    }
}
