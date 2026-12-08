package com.minimumviablegrind.millstone.task

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.SessionInterval
import java.time.Duration

internal data class TrackedTime(val millis: Long, val estimated: Boolean)

internal fun SessionInterval.trackedTime(now: ClockReading?): TrackedTime {
    elapsedMillis?.let { return TrackedTime(it, estimated) }
    if (now == null) return TrackedTime(0, false)
    if (startBootCount != null && startBootCount == now.bootCount &&
        now.elapsedRealtimeMillis >= startElapsedRealtimeMillis
    ) {
        return TrackedTime(now.elapsedRealtimeMillis - startElapsedRealtimeMillis, false)
    }
    return TrackedTime(Duration.between(startedAt, now.instant).toMillis().coerceAtLeast(0), true)
}

internal fun List<SessionInterval>.trackedTime(now: ClockReading? = null): TrackedTime =
    fold(TrackedTime(0, false)) { total, interval ->
        val time = interval.trackedTime(now)
        TrackedTime(total.millis + time.millis, total.estimated || time.estimated)
    }
