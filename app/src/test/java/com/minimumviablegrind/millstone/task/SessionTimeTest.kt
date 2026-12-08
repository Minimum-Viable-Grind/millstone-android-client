package com.minimumviablegrind.millstone.task

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.SessionInterval
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTimeTest {
    private val start = Instant.parse("2026-12-07T17:00:00Z")
    private val interval = SessionInterval(UUID.randomUUID(), UUID.randomUUID(), start, 10_000, 3)

    @Test
    fun ignoresWallJumpsWithinSameBoot() {
        assertEquals(TrackedTime(5_000, false), interval.trackedTime(reading(-3600, 15_000, 3)))
        assertEquals(TrackedTime(5_000, false), interval.trackedTime(reading(3600, 15_000, 3)))
    }

    @Test
    fun rebootOrUnknownBootUsesWallTimeAndClampsBackwardsClock() {
        assertEquals(TrackedTime(90_000, true), interval.trackedTime(reading(90, 2_000, 4)))
        assertEquals(TrackedTime(0, true), interval.trackedTime(reading(-90, 2_000, 4)))
        assertEquals(TrackedTime(90_000, true), interval.trackedTime(reading(90, 15_000, null)))
        assertEquals(TrackedTime(90_000, true), interval.trackedTime(reading(90, 2_000, 3)))
        assertEquals(TrackedTime(90_000, true),
            interval.copy(startBootCount = null).trackedTime(reading(90, 15_000, null)))
    }

    @Test
    fun sumsOnlyIntervalsAndKeepsStoredEstimate() {
        val closed = interval.copy(endedAt = start.plusSeconds(2), elapsedMillis = 2_000, estimated = true)
        val resumed = interval.copy(startedAt = start.plusSeconds(60), startElapsedRealtimeMillis = 70_000)
        assertEquals(TrackedTime(2_000, true), listOf(closed).trackedTime(reading(63, 73_000, 3)))
        assertEquals(TrackedTime(5_000, true), listOf(closed, resumed).trackedTime(reading(63, 73_000, 3)))
    }

    private fun reading(seconds: Long, elapsed: Long, boot: Int?) =
        ClockReading(start.plusSeconds(seconds), ZoneOffset.UTC, elapsed, boot)
}
