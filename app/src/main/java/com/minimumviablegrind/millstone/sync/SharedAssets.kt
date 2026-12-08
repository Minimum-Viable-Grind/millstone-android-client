package com.minimumviablegrind.millstone.sync

import com.minimumviablegrind.millstone.org.isRelativeAssetPath
import kotlinx.coroutines.CancellationException

internal enum class AssetDirectory(val folder: String) { Sounds("sounds"), Wallpapers("wallpapers") }

internal fun isLogicalAssetName(name: String): Boolean = name.length <= 256 && isRelativeAssetPath(name)

internal suspend fun SharedTree.asset(treeUri: String, directory: AssetDirectory, filename: String): SharedDocument? {
    require(isRelativeAssetPath(filename))
    var document = children(root(treeUri)).named(directory.folder) ?: return null
    for (segment in filename.split('/')) {
        if (!document.directory) return null
        document = children(document).named(segment) ?: return null
    }
    return document.takeUnless { it.directory }
}

internal class AssetUnavailable(val code: String) : Exception(code)

internal fun interface AssetReader {
    suspend fun read(treeUri: String, directory: AssetDirectory, filename: String, maxBytes: Int): ByteArray
}

internal class SharedAssets(private val storage: SharedTree) : AssetReader {
    override suspend fun read(treeUri: String, directory: AssetDirectory, filename: String, maxBytes: Int): ByteArray {
        if (!isLogicalAssetName(filename)) throw AssetUnavailable("invalid_asset_name")
        return try {
            val document = storage.asset(treeUri, directory, filename) ?: throw AssetUnavailable("asset_not_found")
            if (document.size?.let { it > maxBytes } == true) throw AssetUnavailable("asset_too_large")
            val bytes = storage.read(document, maxBytes)
            when {
                bytes.size > maxBytes -> throw AssetUnavailable("asset_too_large")
                bytes.isEmpty() -> throw AssetUnavailable("asset_empty")
                document.size?.let { it != bytes.size.toLong() } == true -> throw AssetUnavailable("asset_changed")
            }
            bytes
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: StorageProblem) {
            throw AssetUnavailable(when (problem.code) {
                "grant_required", "invalid_tree", "root_unavailable" -> "storage_unavailable"
                "file_too_large" -> "asset_too_large"
                "ambiguous_document" -> "asset_ambiguous"
                else -> "asset_unreadable"
            })
        }
    }
}
