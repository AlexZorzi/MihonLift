package com.owlynights.mihonlift.storage

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

data class DocFile(
    val documentId: String,
    val name: String,
    val mime: String,
    val size: Long,
    val lastModified: Long,
) {
    val isDirectory: Boolean get() = mime == Document.MIME_TYPE_DIR
}

/**
 * Thin, fast wrapper over a persisted SAF tree. Listing uses one ContentResolver query per folder
 * (DocumentFile is far slower on big trees).
 *
 * Read-only helpers are free to use anywhere. Mutating calls ([createFile], [createDir],
 * [openOutputTruncate], [delete]) must only be used by [ChapterIo] and [BackupStore].
 */
class SafTree(context: Context, val treeUri: Uri) {

    private val resolver: ContentResolver = context.contentResolver

    val rootDocumentId: String = DocumentsContract.getTreeDocumentId(treeUri)

    fun documentUri(documentId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)

    fun list(parentDocumentId: String): List<DocFile> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val out = ArrayList<DocFile>()
        resolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += DocFile(
                    documentId = c.getString(0),
                    name = c.getString(1) ?: continue,
                    mime = c.getString(2) ?: "",
                    size = if (c.isNull(3)) 0L else c.getLong(3),
                    lastModified = if (c.isNull(4)) 0L else c.getLong(4),
                )
            }
        } ?: throw FileNotFoundException("Cannot list $parentDocumentId")
        return out
    }

    fun stat(documentId: String): DocFile? = try {
        resolver.query(documentUri(documentId), PROJECTION, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            DocFile(
                documentId = c.getString(0),
                name = c.getString(1) ?: "",
                mime = c.getString(2) ?: "",
                size = if (c.isNull(3)) 0L else c.getLong(3),
                lastModified = if (c.isNull(4)) 0L else c.getLong(4),
            )
        }
    } catch (e: Exception) {
        // FileNotFound / IllegalArgument / SecurityException: the document is gone.
        null
    }

    fun child(parentDocumentId: String, name: String): DocFile? = list(parentDocumentId).firstOrNull { it.name == name }

    fun openInput(documentId: String): InputStream =
        resolver.openInputStream(documentUri(documentId)) ?: throw FileNotFoundException(documentId)

    fun openReadFd(documentId: String): ParcelFileDescriptor =
        resolver.openFileDescriptor(documentUri(documentId), "r") ?: throw FileNotFoundException(documentId)

    /**
     * Opens for overwrite with truncation. Some providers ignore "w" truncation and leave trailing
     * garbage, so always "wt", falling back to "rwt". Callers must verify the size afterwards.
     */
    internal fun openOutputTruncate(documentId: String): OutputStream {
        val uri = documentUri(documentId)
        return try {
            resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException(documentId)
        } catch (e: IllegalArgumentException) {
            resolver.openOutputStream(uri, "rwt") ?: throw FileNotFoundException(documentId)
        } catch (e: UnsupportedOperationException) {
            resolver.openOutputStream(uri, "rwt") ?: throw FileNotFoundException(documentId)
        }
    }

    /** Creates a file with the exact [name] (octet-stream keeps providers from appending extensions). */
    internal fun createFile(parentDocumentId: String, name: String): DocFile {
        val uri = DocumentsContract.createDocument(
            resolver,
            documentUri(parentDocumentId),
            "application/octet-stream",
            name,
        ) ?: throw FileNotFoundException("Cannot create $name")
        val created = stat(DocumentsContract.getDocumentId(uri)) ?: throw FileNotFoundException("Cannot stat $name")
        if (created.name != name) {
            // The provider renamed it (name clash, invalid chars). Never leave a stray file behind.
            delete(created.documentId)
            throw IllegalStateException("Provider created '${created.name}' instead of '$name'")
        }
        return created
    }

    internal fun createDir(parentDocumentId: String, name: String): DocFile {
        val uri = DocumentsContract.createDocument(resolver, documentUri(parentDocumentId), Document.MIME_TYPE_DIR, name)
            ?: throw FileNotFoundException("Cannot create dir $name")
        return stat(DocumentsContract.getDocumentId(uri)) ?: throw FileNotFoundException("Cannot stat dir $name")
    }

    /** Walks [names] below [parentDocumentId], creating missing directories. */
    internal fun ensureDirs(parentDocumentId: String, names: List<String>): String {
        var current = parentDocumentId
        for (n in names) {
            val existing = child(current, n)
            current = when {
                existing == null -> createDir(current, n).documentId
                existing.isDirectory -> existing.documentId
                else -> throw IllegalStateException("$n exists and is not a directory")
            }
        }
        return current
    }

    /** Resolves [names] below [parentDocumentId] without creating anything. */
    fun resolve(parentDocumentId: String, names: List<String>): DocFile? {
        var current: DocFile? = stat(parentDocumentId) ?: return null
        for (n in names) {
            current = child(current!!.documentId, n) ?: return null
        }
        return current
    }

    internal fun delete(documentId: String): Boolean = try {
        DocumentsContract.deleteDocument(resolver, documentUri(documentId))
    } catch (e: FileNotFoundException) {
        true
    } catch (e: Exception) {
        false
    }

    companion object {
        private val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}

/** Where things are inside the picked tree. */
data class MihonLocation(
    val tree: SafTree,
    /** The picked folder (the Mihon storage root, or "downloads" itself). */
    val root: DocFile,
    val downloads: DocFile,
    /** True when the user picked the storage root (so backups can live next to downloads/). */
    val pickedStorageRoot: Boolean,
) {
    companion object {
        const val DOWNLOADS_DIR = "downloads"

        /** Resolve the picked tree. Returns null when neither the folder nor a child is "downloads". */
        fun resolve(context: Context, treeUri: Uri): MihonLocation? {
            val tree = SafTree(context, treeUri)
            val root = tree.stat(tree.rootDocumentId) ?: return null
            if (root.name.equals(DOWNLOADS_DIR, ignoreCase = true)) {
                return MihonLocation(tree, root, root, pickedStorageRoot = false)
            }
            val downloads = try {
                tree.list(root.documentId).firstOrNull { it.isDirectory && it.name.equals(DOWNLOADS_DIR, ignoreCase = true) }
            } catch (e: Exception) {
                null
            } ?: return null
            return MihonLocation(tree, root, downloads, pickedStorageRoot = true)
        }
    }
}
