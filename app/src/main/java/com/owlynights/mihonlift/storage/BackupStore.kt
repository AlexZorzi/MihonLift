package com.owlynights.mihonlift.storage

import android.content.Context
import java.io.File
import java.io.InputStream

/**
 * Originals backup: "<Mihon storage root>/MihonLift-originals/<same path as under downloads/>".
 * Mihon only scans downloads/, local/ and autobackup/, so it never sees this folder.
 * When the user picked "downloads" itself there is no writable sibling, so backups go to the
 * app's external files dir instead.
 *
 * All paths are relative to the downloads folder, using '/' separators.
 */
interface BackupStore {
    val description: String

    /** Size of the backed-up file, or null if missing. */
    fun size(relPath: String): Long?

    fun openInput(relPath: String): InputStream?

    /** Files (name, size) directly inside the backed-up directory [relPath]; empty if none. */
    fun list(relPath: String): List<Pair<String, Long>>

    /** Writes (overwrites) [relPath] from [input]; returns the size reported by storage afterwards. */
    fun write(relPath: String, input: InputStream): Long

    /** Deletes a file or a whole directory. */
    fun delete(relPath: String): Boolean

    /** Total bytes used. */
    fun usage(): Long

    /** Deletes chapter-level entries (source/manga/chapter) last modified before [cutoffMillis]. Returns count. */
    fun deleteOlderThan(cutoffMillis: Long): Int

    /** Chapter-level entries ("source/manga/chapter" folder or "source/manga/chapter.cbz" file). */
    fun listChapters(): List<String>

    /** Small file directly in the backup root (e.g. the settings copy); null if missing. */
    fun readMeta(name: String): ByteArray?

    fun writeMeta(name: String, bytes: ByteArray)

    companion object {
        const val DIR_NAME = "MihonLift-originals"

        /** MihonLift settings, mirrored here so a reinstall can offer to restore them. */
        const val SETTINGS_FILE = ".mihonlift-settings.json"

        fun create(context: Context, location: MihonLocation): BackupStore =
            if (location.pickedStorageRoot) {
                SafBackupStore(location.tree, location.root.documentId)
            } else {
                FileBackupStore(File(context.getExternalFilesDir(null) ?: context.filesDir, DIR_NAME))
            }
    }
}

private fun String.parts(): List<String> = split('/').filter { it.isNotEmpty() }

class FileBackupStore(private val dir: File) : BackupStore {
    override val description: String = dir.absolutePath

    private fun file(rel: String) = File(dir, rel)

    override fun size(relPath: String): Long? = file(relPath).takeIf { it.isFile }?.length()

    override fun openInput(relPath: String): InputStream? = file(relPath).takeIf { it.isFile }?.inputStream()

    override fun list(relPath: String): List<Pair<String, Long>> =
        file(relPath).listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.map { it.name to it.length() }.orEmpty()

    override fun write(relPath: String, input: InputStream): Long {
        val f = file(relPath)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".${f.name}.part")
        tmp.outputStream().use { out -> input.copyTo(out) }
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IllegalStateException("Cannot write backup $relPath")
        }
        return f.length()
    }

    override fun delete(relPath: String): Boolean {
        val f = file(relPath)
        val ok = if (f.exists()) f.deleteRecursively() else true
        // Prune now-empty manga / source folders.
        var parent = f.parentFile
        while (ok && parent != null && parent != dir && parent.listFiles()?.isEmpty() == true) {
            parent.delete()
            parent = parent.parentFile
        }
        return ok
    }

    override fun usage(): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    override fun readMeta(name: String): ByteArray? = File(dir, name).takeIf { it.isFile }?.readBytes()

    override fun writeMeta(name: String, bytes: ByteArray) {
        dir.mkdirs()
        val tmp = File(dir, "$name.part")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(File(dir, name))) {
            File(dir, name).delete()
            tmp.renameTo(File(dir, name))
        }
    }

    override fun listChapters(): List<String> = buildList {
        dir.listFiles()?.filter { it.isDirectory }?.forEach { source ->
            source.listFiles()?.filter { it.isDirectory }?.forEach { manga ->
                manga.listFiles()?.filter { !it.name.startsWith(".") }?.forEach { add("${source.name}/${manga.name}/${it.name}") }
            }
        }
    }

    override fun deleteOlderThan(cutoffMillis: Long): Int {
        var n = 0
        dir.listFiles()?.forEach { source ->
            source.listFiles()?.forEach { manga ->
                manga.listFiles()?.forEach { chapter ->
                    val newest = chapter.walkBottomUp().maxOfOrNull { it.lastModified() } ?: 0L
                    if (newest < cutoffMillis && chapter.deleteRecursively()) n++
                }
            }
        }
        return n
    }
}

class SafBackupStore(private val tree: SafTree, private val storageRootId: String) : BackupStore {
    override val description: String = BackupStore.DIR_NAME + " (next to downloads)"

    private var rootIdCache: String? = null

    @Synchronized
    private fun rootId(create: Boolean): String? {
        rootIdCache?.let { return it }
        val existing = tree.child(storageRootId, BackupStore.DIR_NAME)
        val id = when {
            existing != null -> existing.documentId
            create -> tree.createDir(storageRootId, BackupStore.DIR_NAME).documentId
            else -> return null
        }
        rootIdCache = id
        return id
    }

    private fun find(relPath: String): DocFile? {
        val root = rootId(create = false) ?: return null
        return tree.resolve(root, relPath.parts())
    }

    override fun size(relPath: String): Long? = find(relPath)?.takeIf { !it.isDirectory }?.size

    override fun openInput(relPath: String): InputStream? = find(relPath)?.takeIf { !it.isDirectory }?.let { tree.openInput(it.documentId) }

    override fun list(relPath: String): List<Pair<String, Long>> {
        val d = find(relPath)?.takeIf { it.isDirectory } ?: return emptyList()
        return tree.list(d.documentId).filter { !it.isDirectory && !it.name.startsWith(".") }.map { it.name to it.size }
    }

    override fun write(relPath: String, input: InputStream): Long {
        val parts = relPath.parts()
        val root = rootId(create = true)!!
        val parentId = tree.ensureDirs(root, parts.dropLast(1))
        val name = parts.last()
        val doc = tree.child(parentId, name) ?: tree.createFile(parentId, name)
        tree.openOutputTruncate(doc.documentId).use { out -> input.copyTo(out) }
        return tree.stat(doc.documentId)?.size ?: -1L
    }

    override fun delete(relPath: String): Boolean {
        val doc = find(relPath) ?: return true
        if (!tree.delete(doc.documentId)) return false
        // Prune now-empty manga / source folders.
        val parts = relPath.parts()
        for (depth in parts.size - 1 downTo 1) {
            val dirDoc = find(parts.take(depth).joinToString("/")) ?: break
            if (!dirDoc.isDirectory || tree.list(dirDoc.documentId).isNotEmpty()) break
            tree.delete(dirDoc.documentId)
        }
        return true
    }

    override fun usage(): Long {
        val root = rootId(create = false) ?: return 0L
        fun walk(id: String): Long = tree.list(id).sumOf { if (it.isDirectory) walk(it.documentId) else it.size }
        return try {
            walk(root)
        } catch (e: Exception) {
            0L
        }
    }

    override fun readMeta(name: String): ByteArray? {
        val root = rootId(create = false) ?: return null
        val doc = tree.child(root, name)?.takeIf { !it.isDirectory } ?: return null
        return tree.openInput(doc.documentId).use { it.readBytes() }
    }

    override fun writeMeta(name: String, bytes: ByteArray) {
        val root = rootId(create = true)!!
        val doc = tree.child(root, name) ?: tree.createFile(root, name)
        tree.openOutputTruncate(doc.documentId).use { it.write(bytes) }
    }

    override fun listChapters(): List<String> {
        val root = rootId(create = false) ?: return emptyList()
        return buildList {
            for (source in tree.list(root).filter { it.isDirectory }) {
                for (manga in tree.list(source.documentId).filter { it.isDirectory }) {
                    tree.list(manga.documentId).filter { !it.name.startsWith(".") }.forEach { add("${source.name}/${manga.name}/${it.name}") }
                }
            }
        }
    }

    override fun deleteOlderThan(cutoffMillis: Long): Int {
        val root = rootId(create = false) ?: return 0
        fun newest(d: DocFile): Long =
            if (d.isDirectory) tree.list(d.documentId).maxOfOrNull { newest(it) } ?: d.lastModified else d.lastModified
        var n = 0
        for (source in tree.list(root).filter { it.isDirectory }) {
            for (manga in tree.list(source.documentId).filter { it.isDirectory }) {
                for (chapter in tree.list(manga.documentId)) {
                    if (newest(chapter) < cutoffMillis && tree.delete(chapter.documentId)) n++
                }
            }
        }
        return n
    }
}
