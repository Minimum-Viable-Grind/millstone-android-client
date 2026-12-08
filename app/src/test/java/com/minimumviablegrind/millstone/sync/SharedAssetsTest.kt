package com.minimumviablegrind.millstone.sync

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class SharedAssetsTest {
    @Test
    fun resolvesWithinTheSelectedAssetFolderAndRejectsTraversal() = runTest {
        val tree = Fixture()
        val assets = SharedAssets(tree)
        assertArrayEquals(byteArrayOf(1, 2), assets.read("selected", AssetDirectory.Sounds, "album/clip.wav", 3))
        for (name in listOf("../clip.wav", "/album/clip.wav", "content://clip", "album\\clip.wav")) {
            expect("invalid_asset_name") { assets.read("selected", AssetDirectory.Sounds, name, 3) }
        }
        expect("asset_not_found") { assets.read("selected", AssetDirectory.Wallpapers, "album/clip.wav", 3) }
        assertEquals(1, tree.reads)
    }

    @Test
    fun rejectsAmbiguousOversizedAndChangedAssets() = runTest {
        val tree = Fixture()
        val assets = SharedAssets(tree)
        expect("asset_too_large") { assets.read("selected", AssetDirectory.Sounds, "album/clip.wav", 1) }
        assertEquals(0, tree.reads)
        tree.bytes = byteArrayOf(1)
        expect("asset_changed") { assets.read("selected", AssetDirectory.Sounds, "album/clip.wav", 3) }
        tree.duplicate = true
        expect("asset_ambiguous") { assets.read("selected", AssetDirectory.Sounds, "album/clip.wav", 3) }
        assertEquals(1, tree.reads)
    }

    private suspend fun expect(code: String, work: suspend () -> Unit) {
        try {
            work()
            fail("Expected $code")
        } catch (unavailable: AssetUnavailable) {
            assertEquals(code, unavailable.code)
        }
    }

    private class Fixture : SharedTree {
        var reads = 0
        var bytes = byteArrayOf(1, 2)
        var duplicate = false
        override suspend fun retain(treeUri: String) = Unit
        override suspend fun release(treeUri: String) = Unit
        override suspend fun root(treeUri: String): SharedDocument {
            assertEquals("selected", treeUri)
            return SharedDocument("root", "selected", true)
        }
        override suspend fun children(parent: SharedDocument): List<SharedDocument> = when (parent.uri) {
            "root" -> listOf(SharedDocument("sound-dir", "sounds", true), SharedDocument("photo-dir", "wallpapers", true))
            "sound-dir" -> listOf(SharedDocument("album-id", "album", true))
            "album-id" -> List(if (duplicate) 2 else 1) { SharedDocument("clip-$it", "clip.wav", false, 2) }
            else -> emptyList()
        }
        override suspend fun createDirectory(parent: SharedDocument, name: String): SharedDocument =
            error("Unexpected directory creation")
        override suspend fun read(document: SharedDocument, maxBytes: Int): ByteArray {
            assertEquals("clip-0", document.uri)
            reads++
            return bytes
        }
    }
}
