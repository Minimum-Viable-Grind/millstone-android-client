package com.minimumviablegrind.millstone.sync

import android.content.ContentResolver
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runInterruptible

internal class AndroidSharedTree(
    private val resolver: ContentResolver,
    private val dispatcher: CoroutineDispatcher,
) : SharedTree {
    override suspend fun retain(treeUri: String) = access {
        val uri = parseTree(treeUri)
        resolver.takePersistableUriPermission(uri, ACCESS_FLAGS)
    }

    override suspend fun release(treeUri: String) = access {
        val uri = parseTree(treeUri)
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        if (grant != null) {
            val read = Intent.FLAG_GRANT_READ_URI_PERMISSION.takeIf { grant.isReadPermission } ?: 0
            val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION.takeIf { grant.isWritePermission } ?: 0
            resolver.releasePersistableUriPermission(uri, read or write)
        }
    }

    override suspend fun root(treeUri: String): SharedDocument = access {
        val tree = parseTree(treeUri)
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission && it.isWritePermission }) {
            throw StorageProblem("grant_required", "Choose the Millstone folder to restore read and write access")
        }
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        query(uri, tree).singleOrNull()?.takeIf(SharedDocument::directory)
            ?: throw StorageProblem("root_unavailable", "The selected folder is unavailable")
    }

    override suspend fun children(parent: SharedDocument): List<SharedDocument> = access(parent.name) {
        val uri = parent.uri.toUri()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        query(children, uri)
    }

    override suspend fun createDirectory(parent: SharedDocument, name: String): SharedDocument = access(name) {
        val uri = DocumentsContract.createDocument(resolver, parent.uri.toUri(), Document.MIME_TYPE_DIR, name)
            ?: throw StorageProblem("create_directory_failed", "The provider could not create the required folder", name)
        query(uri, parent.uri.toUri()).singleOrNull()?.takeIf { it.directory && it.name == name }
            ?: throw StorageProblem("create_directory_failed", "The provider did not return the required folder", name)
    }

    override suspend fun read(document: SharedDocument, maxBytes: Int): ByteArray = access(document.name) {
        if (document.size != null && document.size > maxBytes) throw tooLarge(document.name, maxBytes)
        val stream = resolver.openInputStream(document.uri.toUri())
            ?: throw StorageProblem("read_failed", "The provider could not open the file", document.name)
        stream.use { input ->
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = input.read(buffer)
                if (count < 0) break
                if (count > maxBytes - data.size()) throw tooLarge(document.name, maxBytes)
                data.write(buffer, 0, count)
            }
            data.toByteArray()
        }
    }

    private fun query(uri: Uri, tree: Uri): List<SharedDocument> {
        val result = resolver.query(uri, COLUMNS, null, null, null)
            ?: throw StorageProblem("listing_failed", "The provider did not return a listing")
        return result.use { cursor ->
            checkListing(cursor)
            buildList {
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    if (size == MAX_DIRECTORY_ENTRIES) {
                        throw StorageProblem("directory_too_large", "Directory contains too many documents")
                    }
                    val id = cursor.getString(0)
                    val name = cursor.getString(1)
                    val mimeType = cursor.getString(2)
                    if (id.isNullOrBlank() || name.isNullOrBlank() || mimeType.isNullOrBlank()) {
                        throw StorageProblem("listing_failed", "The provider omitted document metadata")
                    }
                    add(SharedDocument(
                        DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(),
                        name,
                        mimeType == Document.MIME_TYPE_DIR,
                        if (cursor.isNull(3)) null else cursor.getLong(3).takeIf { it >= 0 },
                        if (cursor.isNull(4)) null else cursor.getLong(4),
                    ))
                }
                checkListing(cursor)
            }
        }
    }

    private fun checkListing(cursor: Cursor) {
        if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
            cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)
        ) {
            throw StorageProblem("listing_failed", "The provider did not return a complete directory listing")
        }
    }

    private fun parseTree(treeUri: String): Uri {
        val uri = treeUri.toUri()
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(uri)) {
            throw StorageProblem("invalid_tree", "Choose a folder using the Android document picker")
        }
        return uri
    }

    private suspend fun <Result> access(filename: String? = null, block: () -> Result): Result =
        runInterruptible(dispatcher) {
            try {
                block()
            } catch (problem: StorageProblem) {
                if (problem.filename != null || filename == null) throw problem
                throw StorageProblem(problem.code, problem.message.orEmpty(), filename)
            } catch (_: SecurityException) {
                throw StorageProblem("grant_required", "The storage provider denied access. Choose the folder again", filename)
            } catch (_: IllegalArgumentException) {
                throw StorageProblem("document_unavailable", "The storage provider could not open the document", filename)
            } catch (_: IOException) {
                throw StorageProblem("storage_io", "Could not read or update the selected storage", filename)
            }
        }

    private fun tooLarge(name: String, maxBytes: Int) =
        StorageProblem("file_too_large", "File exceeds $maxBytes bytes", name)

    private companion object {
        const val ACCESS_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val MAX_DIRECTORY_ENTRIES = 2048
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
    }
}
