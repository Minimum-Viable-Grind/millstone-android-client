package com.minimumviablegrind.millstone.org

import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal data class ResolvedOccurrence(val localTime: LocalDateTime, val scheduledAt: Instant)

internal object RecurrenceCalculator {
    fun resolve(localTime: LocalDateTime, zone: ZoneId): ResolvedOccurrence {
        val rules = zone.rules
        val offset = rules.getValidOffsets(localTime).firstOrNull()
        val instant = if (offset != null) localTime.toInstant(offset)
        else checkNotNull(rules.getTransition(localTime)).instant
        return ResolvedOccurrence(localTime, instant)
    }

    fun next(
        original: OrgSchedule,
        current: LocalDateTime,
        completedAt: Instant,
        zone: ZoneId,
    ): ResolvedOccurrence? {
        val repeater = original.repeater ?: return null
        return when (repeater.mode) {
            RepeaterMode.Add -> resolve(shift(current, repeater, 1), zone)
            RepeaterMode.CatchUp -> catchUp(original.localTime, current, repeater, completedAt, zone)
            RepeaterMode.FromCompletion -> {
                if (repeater.unit == RepeaterUnit.Hour) {
                    val instant = completedAt.plus(repeater.amount.toLong(), ChronoUnit.HOURS)
                    ResolvedOccurrence(LocalDateTime.ofInstant(instant, zone), instant)
                } else {
                    val completionDate = LocalDateTime.ofInstant(completedAt, zone).toLocalDate()
                    val base = completionDate.atTime(original.localTime.toLocalTime())
                    resolve(shift(base, repeater, 1), zone)
                }
            }
        }
    }

    private fun catchUp(
        original: LocalDateTime,
        current: LocalDateTime,
        repeater: Repeater,
        completedAt: Instant,
        zone: ZoneId,
    ): ResolvedOccurrence {
        fun candidate(intervals: Long): ResolvedOccurrence {
            val shifted = shift(current, repeater, intervals)
            val localTime = when (repeater.unit) {
                RepeaterUnit.Month, RepeaterUnit.Year -> {
                    val anchoredDay = minOf(original.dayOfMonth, shifted.toLocalDate().lengthOfMonth())
                    shifted.withDayOfMonth(anchoredDay)
                }
                else -> shifted
            }
            return resolve(localTime, zone)
        }

        fun afterCompletion(intervals: Long): Boolean = try {
            candidate(intervals).scheduledAt > completedAt
        } catch (_: DateTimeException) {
            true
        } catch (_: ArithmeticException) {
            true
        }

        var lower = 1L
        var upper = 1L
        while (!afterCompletion(upper)) {
            lower = upper + 1
            upper *= 2
        }
        while (lower < upper) {
            val middle = lower + (upper - lower) / 2
            if (afterCompletion(middle)) upper = middle else lower = middle + 1
        }
        return candidate(lower)
    }

    private fun shift(base: LocalDateTime, repeater: Repeater, intervals: Long): LocalDateTime {
        val amount = Math.multiplyExact(repeater.amount.toLong(), intervals)
        return when (repeater.unit) {
            RepeaterUnit.Hour -> base.plusHours(amount)
            RepeaterUnit.Day -> base.plusDays(amount)
            RepeaterUnit.Week -> base.plusWeeks(amount)
            RepeaterUnit.Month -> base.plusMonths(amount)
            RepeaterUnit.Year -> base.plusYears(amount)
        }
    }
}
