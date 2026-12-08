package com.minimumviablegrind.millstone.events

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventEnvelope
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ExportCheckpoint
import com.minimumviablegrind.millstone.domain.ExportLedger
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.TaskEventSource
import com.minimumviablegrind.millstone.sync.StorageProblem
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OutboxExporterTest {
    private val now = Instant.parse("2026-12-08T07:59:59Z")
    private val zone = ZoneId.of("America/Los_Angeles")
    private val beforeMidnight = LocalDate.parse("2026-12-07")
    private val afterMidnight = beforeMidnight.plusDays(1)

    @Test
    fun writesUtf8OnLocalCaptureDateAndKeepsLedgerOrderAcrossWallClockChanges() = runTest {
        val fixture = Fixture(this)
        val title = "Café \"🍐\"\nNext line"
        val first = event(1, now, title)
        val second = event(2, now.minusSeconds(5))
        val third = event(3, now.plusSeconds(1))
        fixture.ledger.events += listOf(first, second, third)
        fixture.export()
        assertEquals(setOf(beforeMidnight, afterMidnight), fixture.files.keys)
        val day = fixture.files.getValue(beforeMidnight).bytes
        assertEquals(2, day.count { it == 10.toByte() })
        assertTrue("Café" in day.decodeToString())
        assertEquals(title, Json.parseToJsonElement(day.decodeToString().lineSequence().first())
            .jsonObject.getValue("data").jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals(listOf(first.event.id, second.event.id), ids(day))
        assertEquals(listOf(third.event.id), ids(fixture.files.getValue(afterMidnight).bytes))
        assertEquals(ExportState.Current, fixture.exporter.status.value.state)
    }

    @Test
    fun repairsLongPartialTailAndRetriesWithSameIdsWhilePreservingExistingRecords() = runTest {
        val fixture = Fixture(this)
        val preexisting = event(99, now)
        val first = event(1, now)
        val second = event(2, now, "é".repeat(5_000))
        fixture.ledger.events += listOf(first, second)
        val file = ByteFile(EventJson.line(preexisting).encodeToByteArray())
        fixture.files[beforeMidnight] = file
        file.bytesBeforeFailure = EventJson.line(first).encodeToByteArray().size + 5_001

        fixture.export()
        assertEquals(ExportState.Blocked, fixture.exporter.status.value.state)
        assertEquals(0L, fixture.ledger.exportCheckpoint(beforeMidnight)?.scannedThroughSequence)
        val interruptedPull = file.bytes
        assertFalse(interruptedPull.last() == 10.toByte())
        assertEquals(listOf(preexisting.event.id, first.event.id), ids(interruptedPull))

        fixture.export()
        val retriedPull = file.bytes
        assertEquals(listOf(preexisting.event.id, first.event.id, first.event.id, second.event.id), ids(retriedPull))
        assertEquals(listOf(preexisting.event.id, first.event.id, second.event.id),
            (ids(interruptedPull) + ids(retriedPull)).distinct())
        assertEquals(2L, fixture.ledger.exportCheckpoint(beforeMidnight)?.scannedThroughSequence)

        fixture.export()
        assertTrue(retriedPull.contentEquals(file.bytes))
        assertEquals(listOf(first, second), fixture.ledger.events)
    }

    @Test
    fun retriesWhenCheckpointFailsAfterWritingCompleteLine() = runTest {
        val fixture = Fixture(this)
        val record = event(1, now)
        fixture.ledger.events += record
        fixture.ledger.failCheckpointOnce = true
        fixture.export()
        assertEquals(0L, fixture.ledger.exportCheckpoint(beforeMidnight)?.scannedThroughSequence)
        assertEquals(listOf(record.event.id), ids(fixture.files.getValue(beforeMidnight).bytes))

        fixture.export()
        assertEquals(listOf(record.event.id, record.event.id), ids(fixture.files.getValue(beforeMidnight).bytes))
        assertEquals(ExportState.Current, fixture.exporter.status.value.state)
    }

    @Test
    fun resumesAfterMissingAndRevokedStorageAndLeavesArchivedDatesAlone() = runTest {
        val fixture = Fixture(this)
        val original = event(1, now)
        fixture.ledger.events += original
        fixture.root = null
        fixture.export()
        assertEquals(ExportState.FolderRequired, fixture.exporter.status.value.state)
        assertNull(fixture.ledger.exportCheckpoint(beforeMidnight))
        assertTrue(fixture.files.isEmpty())

        fixture.root = "content://fixture"
        fixture.granted = false
        fixture.export()
        assertEquals("grant_required", fixture.exporter.status.value.problemCode)
        assertEquals("grant_required", fixture.ledger.exportCheckpoint(beforeMidnight)?.lastFailure)
        fixture.granted = true
        fixture.export()
        assertEquals(listOf(original.event.id), ids(fixture.files.getValue(beforeMidnight).bytes))
        assertNull(fixture.ledger.exportCheckpoint(beforeMidnight)?.lastFailure)

        fixture.files.remove(beforeMidnight)
        fixture.ledger.events += event(2, now.plusSeconds(60))
        fixture.export()
        assertEquals(setOf(afterMidnight), fixture.files.keys)
        assertEquals(2, fixture.ledger.events.size)
    }

    private fun event(sequence: Long, instant: Instant, title: String = "Fixture"): RecordedEvent {
        val reading = ClockReading(instant, zone, 100, 1)
        val correlation = EventCorrelation(taskId = UUID.randomUUID(), occurrenceId = UUID.randomUUID(), sessionId = UUID.randomUUID())
        val payload = EventPayload.Task(EventType.TaskStarted, title, TaskEventSource.User)
        val draft = NewEvent.capture(UUID.randomUUID(), payload, reading, correlation)
        return RecordedEvent(sequence, UUID.randomUUID(), EventEnvelope(
            draft.id, draft.type, draft.timestamp, draft.exportDate, correlation, EventJson.payload(draft), 1,
        ))
    }

    private fun ids(bytes: ByteArray): List<UUID> = bytes.decodeToString().substringBeforeLast('\n', "")
        .lineSequence().filter { it.isNotEmpty() }
        .map { UUID.fromString(Json.parseToJsonElement(it).jsonObject.getValue("event_id").jsonPrimitive.content) }
        .toList()

    private inner class Fixture(private val scope: TestScope) {
        val files = mutableMapOf<LocalDate, ByteFile>()
        val ledger = MemoryLedger()
        var root: String? = "content://fixture"
        var granted = true
        val exporter = OutboxExporter(
            scope.backgroundScope, ledger, OutboxFiles {
                if (!granted) throw StorageProblem("grant_required", "Fixture grant revoked")
                DailyOutbox { date, lines -> files.getOrPut(date) { ByteFile() }.appendJsonl(lines) }
            },
            { root }, MillstoneClock { ClockReading(now, zone, 100, 1) }, {},
        )

        fun export() {
            exporter.request()
            scope.runCurrent()
        }
    }

    private class MemoryLedger : ExportLedger {
        val events = mutableListOf<RecordedEvent>()
        private val checkpoints = mutableMapOf<LocalDate, ExportCheckpoint>()
        var failCheckpointOnce = false

        override suspend fun pendingExportDates(): List<LocalDate> = events.filter {
            it.sequence > (checkpoints[it.event.exportDate]?.scannedThroughSequence ?: 0L)
        }.map { it.event.exportDate }.distinct().sorted()

        override suspend fun exportBatch(date: LocalDate, after: Long, limit: Int) =
            events.filter { it.event.exportDate == date && it.sequence > after }.take(limit)

        override suspend fun exportCheckpoint(date: LocalDate) = checkpoints[date]

        override suspend fun saveExportCheckpoint(checkpoint: ExportCheckpoint) {
            if (failCheckpointOnce && checkpoint.lastFailure == null) {
                failCheckpointOnce = false
                throw IOException("Fixture failed between append and checkpoint")
            }
            checkpoints[checkpoint.date] = checkpoint
        }

        override suspend fun latestSuccessfulExport() = checkpoints.values
            .filter { it.lastFailure == null }.maxByOrNull { it.updatedAt }
    }

    private class ByteFile(initial: ByteArray = byteArrayOf()) : OutboxFile {
        var bytes = initial
        var bytesBeforeFailure: Int? = null

        override fun size() = bytes.size.toLong()
        override fun readFully(offset: Long, buffer: ByteArray, length: Int) {
            bytes.copyInto(buffer, startIndex = offset.toInt(), endIndex = offset.toInt() + length)
        }

        override fun truncate(size: Long) {
            bytes = bytes.copyOf(size.toInt())
        }

        override fun writeFully(offset: Long, bytes: ByteArray) {
            check(offset == size())
            val remaining = bytesBeforeFailure
            if (remaining != null && remaining < bytes.size) {
                this.bytes += bytes.copyOf(remaining)
                bytesBeforeFailure = null
                throw IOException("Fixture interrupted write")
            }
            this.bytes += bytes
            bytesBeforeFailure = remaining?.minus(bytes.size)
        }

        override fun sync() = Unit
    }
}
