package com.minimumviablegrind.millstone.sync

import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.org.OrgParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotReaderTest {
    @Test
    fun createsFoldersAndReadsOnlyDirectSortedInputsWithoutMutatingOutbox() = runTest {
        val storage = MemoryTree()
        val reader = SnapshotReader(storage)
        reader.prepareRoot("root")
        val outbox = storage.bytes("root/outbox", "day.jsonl", "{\"event\":\"fixture\"}\n")
        storage.bytes("root/inbox", "z.org", "* Z\n")
        storage.bytes("root/inbox", "a.org", "* A\n")
        storage.bytes("root/inbox", "init.lua", "return {}\n")
        storage.bytes("root/inbox", "ignore.txt", "* Ignored\n")
        storage.createDirectory(SharedDocument("root/inbox", "inbox", true), "sub")
        storage.bytes("root/inbox/sub", "nested.org", "* Nested\n")

        val result = reader.read("root") as SnapshotRead.Ready
        assertEquals(listOf("a.org", "z.org"), result.snapshot.sources.map { it.filename })
        assertEquals(listOf("A", "Z"), result.snapshot.entries.map { it.title })
        assertEquals(listOf("init.lua"), result.snapshot.scripts.map { it.filename })
        assertEquals(listOf("a.org", "init.lua", "z.org"), storage.reads)
        assertArrayEquals("{\"event\":\"fixture\"}\n".encodeToByteArray(), storage.data.getValue(outbox))
        assertEquals(setOf("inbox", "outbox", "sounds", "wallpapers"),
            storage.children(storage.root("root")).map { it.name }.toSet())
    }

    @Test
    fun distinguishesEmptyInboxFromFailedListingOrUnreadableFile() = runTest {
        val storage = MemoryTree()
        val reader = SnapshotReader(storage)
        assertTrue((reader.read("root") as SnapshotRead.Ready).snapshot.entries.isEmpty())
        storage.failedListing = "root/inbox"
        assertEquals("listing_failed", runCatching { reader.read("root") }.exceptionOrNull().problemCode())
        storage.failedListing = null
        storage.bytes("root/inbox", "a.org", "* Task")
        storage.failedRead = "a.org"
        assertEquals("storage_io", runCatching { reader.read("root") }.exceptionOrNull().problemCode())
    }

    @Test
    fun reportsMissingAssetsAndKeepsAnOtherwiseValidReminder() = runTest {
        val storage = MemoryTree()
        val reader = SnapshotReader(storage)
        reader.prepareRoot("root")
        storage.bytes("root/inbox", "tasks.org", """
            * Task
            SCHEDULED: <2026-12-08 21:00>
            :PROPERTIES:
            :ID: 41fac95f-bce8-426a-8da6-068d51e44b20
            :MILLSTONE_REMINDER: true
            :MILLSTONE_SOUND: tone/missing.wav
            :MILLSTONE_SCRIPT: missing.lua
            :END:
        """.trimIndent())

        val result = reader.read("root") as SnapshotRead.Ready
        val entry = result.snapshot.entries.single()
        assertTrue(entry.requestsReminder)
        assertEquals("default", entry.reminder.sound)
        assertEquals("tone/missing.wav", entry.rawProperties["MILLSTONE_SOUND"])
        assertEquals("missing.lua", entry.scriptFilename)
        assertEquals(setOf("missing_script", "missing_sound"), result.diagnostics.map { it.code }.toSet())
        assertEquals(DiagnosticSeverity.Error, result.diagnostics.single { it.code == "missing_script" }.severity)
        assertTrue(result.diagnostics.all { it.filename == "tasks.org" && it.line == 1 })
    }

    @Test
    fun rejectsInvalidUtf8AndDetectsChangesWhileReading() = runTest {
        val storage = MemoryTree()
        val reader = SnapshotReader(storage)
        reader.prepareRoot("root")
        val org = storage.bytes("root/inbox", "tasks.org", "* Good")
        storage.data[org] = byteArrayOf(0xc3.toByte(), 0x28)
        val malformed = reader.read("root") as SnapshotRead.Failed
        assertEquals("invalid_utf8", malformed.diagnostics.single().code)
        storage.data[org] = "* Stable".encodeToByteArray()
        storage.onRead = { uri -> storage.data[uri] = "* Changed during transfer".encodeToByteArray() }
        assertEquals("inbox_changed", runCatching { reader.read("root") }.exceptionOrNull().problemCode())
    }

    @Test
    fun respectsLimitsBeforePassingBytesToParser() = runTest {
        val storage = MemoryTree()
        val reader = SnapshotReader(storage)
        reader.prepareRoot("root")
        val uri = storage.bytes("root/inbox", "large.org", "")
        storage.data[uri] = ByteArray(OrgParser.MAX_FILE_BYTES + 1)
        assertEquals("file_too_large", runCatching { reader.read("root") }.exceptionOrNull().problemCode())
    }

    private fun Throwable?.problemCode() = (this as? StorageProblem)?.code

    private class MemoryTree : SharedTree {
        private val directories = mutableSetOf("root")
        val data = mutableMapOf<String, ByteArray>()
        val reads = mutableListOf<String>()
        var failedListing: String? = null
        var failedRead: String? = null
        var onRead: (String) -> Unit = {}

        fun bytes(dir: String, name: String, text: String): String =
            "$dir/$name".also { data[it] = text.encodeToByteArray() }

        override suspend fun retain(treeUri: String) = Unit
        override suspend fun release(treeUri: String) = Unit
        override suspend fun root(treeUri: String) = SharedDocument(treeUri, "Millstone", true)

        override suspend fun children(parent: SharedDocument): List<SharedDocument> {
            if (parent.uri == failedListing) throw StorageProblem("listing_failed", "Fixture listing failed")
            return (directories + data.keys).filter { it.substringBeforeLast('/', "") == parent.uri }.map {
                SharedDocument(it, it.substringAfterLast('/'), it in directories, data[it]?.size?.toLong())
            }.reversed()
        }

        override suspend fun createDirectory(parent: SharedDocument, name: String): SharedDocument {
            val uri = parent.uri + "/" + name
            directories += uri
            return SharedDocument(uri, name, true)
        }

        override suspend fun read(document: SharedDocument, maxBytes: Int): ByteArray {
            if (failedRead == document.name) throw StorageProblem("storage_io", "Fixture read failed")
            reads += document.name
            val bytes = data.getValue(document.uri)
            if (bytes.size > maxBytes) throw StorageProblem("file_too_large", "Fixture file exceeds limit")
            onRead(document.uri)
            return bytes
        }
    }
}
