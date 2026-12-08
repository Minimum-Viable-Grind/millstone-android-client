package com.minimumviablegrind.millstone.sync

import java.io.IOException

internal data class SharedDocument(
    val uri: String,
    val name: String,
    val directory: Boolean,
    val size: Long? = null,
    val modifiedAt: Long? = null,
)

internal class StorageProblem(
    val code: String,
    message: String,
    val filename: String? = null,
) : IOException(message)

internal interface SharedTree {
    suspend fun retain(treeUri: String)
    suspend fun release(treeUri: String)
    suspend fun root(treeUri: String): SharedDocument
    suspend fun children(parent: SharedDocument): List<SharedDocument>
    suspend fun createDirectory(parent: SharedDocument, name: String): SharedDocument
    suspend fun read(document: SharedDocument, maxBytes: Int): ByteArray
}

internal fun List<SharedDocument>.named(name: String): SharedDocument? {
    val matches = filter { it.name == name }
    if (matches.size > 1) {
        throw StorageProblem("ambiguous_document", "The provider returned more than one document with this name", name)
    }
    return matches.firstOrNull()
}
