package com.minimumviablegrind.millstone.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistenceDomainTest {
    @Test
    fun eventUsesWallInstantAndLocalDateFromSameClockReading() = runTest {
        val reading = ClockReading(
            Instant.parse("2026-12-08T07:59:00Z"), ZoneId.of("America/Los_Angeles"), 42, 1,
        )
        val clock = MillstoneClock { reading }
        val event = NewEvent.capture(UUID.randomUUID(), EventPayload.AppStarted, clock.read())

        assertEquals(reading.instant, event.timestamp)
        assertEquals(LocalDate.of(2026, 12, 7), event.exportDate)
    }

    @Test
    fun occurrenceIdentityIgnoresTitleAndResolvedInstant() {
        val localTime = LocalDateTime.parse("2026-12-07T09:00")
        val occurrence = Occurrence(UUID.randomUUID(), UUID.randomUUID(), "Before", localTime, null)
        val edited = occurrence.copy(title = "After", scheduledAt = Instant.parse("2026-12-07T17:00:00Z"))

        assertEquals(occurrence.identityStamp, edited.identityStamp)
        assertEquals(localTime.toString(), occurrence.identityStamp)
    }

    @Test
    fun defaultsEnableExportAndGateAutomationOnStorage() {
        val defaults = SettingsPreferences()
        assertTrue(EventCategory.entries.all(defaults.export::isEnabled))
        assertFalse(defaults.canRunAutomation)
        assertTrue(defaults.copy(storageTreeUri = "content://fixture/tree/Millstone").canRunAutomation)
        assertEquals(listOf(Duration.ofMinutes(5), Duration.ofMinutes(15)), ReminderOptions().snooze)
        assertFalse(
            ImportedEntry(sourceFilename = "tasks.org", line = 1, level = 1, title = "Fixture").reminderEnabled,
        )
    }

    @Test
    fun invalidSessionIntervalAndReminderTimingAreRejected() {
        val now = Instant.parse("2026-12-07T17:00:00Z")
        assertThrows(IllegalArgumentException::class.java) {
            SessionInterval(UUID.randomUUID(), UUID.randomUUID(), now, 0, null, elapsedMillis = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReminderInstance(UUID.randomUUID(), null, "Fixture", now, timeoutAt = now)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ReminderOptions(snooze = listOf(Duration.ZERO))
        }
    }
}
