package com.minimumviablegrind.millstone.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal fun interface MillstoneClock {
    suspend fun read(): ClockReading
}

internal data class ClockReading(
    val instant: Instant,
    val zoneId: ZoneId,
    val elapsedRealtimeMillis: Long,
    val bootCount: Int?,
) {
    val localDate: LocalDate get() = instant.atZone(zoneId).toLocalDate()

    init {
        require(elapsedRealtimeMillis >= 0)
        require(bootCount == null || bootCount >= 0)
    }
}
