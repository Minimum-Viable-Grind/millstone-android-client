package com.minimumviablegrind.millstone.org

import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecurrenceCalculatorTest {
    @Test
    fun exercisesEveryModeAndUnitWithLateCompletion() {
        val fixtures = listOf(
            ModeFixture(
                RepeaterUnit.Hour, 2, "2026-12-07T09:00", "2026-12-07T13:20",
                "2026-12-07T11:00", "2026-12-07T15:00", "2026-12-07T15:20",
            ),
            ModeFixture(
                RepeaterUnit.Day, 2, "2026-12-07T09:00", "2026-12-10T09:00",
                "2026-12-09T09:00", "2026-12-11T09:00", "2026-12-12T09:00",
            ),
            ModeFixture(
                RepeaterUnit.Week, 1, "2026-12-07T09:00", "2026-12-25T12:20",
                "2026-12-14T09:00", "2026-12-28T09:00", "2027-01-01T09:00",
            ),
            ModeFixture(
                RepeaterUnit.Month, 1, "2025-01-31T09:00", "2025-04-30T10:20",
                "2025-02-28T09:00", "2025-05-31T09:00", "2025-05-30T09:00",
            ),
            ModeFixture(
                RepeaterUnit.Year, 1, "2024-02-29T09:00", "2027-02-28T12:00",
                "2025-02-28T09:00", "2028-02-29T09:00", "2028-02-28T09:00",
            ),
        )
        for (fixture in fixtures) {
            val original = local(fixture.original)
            val completion = local(fixture.completed).toInstant(ZoneOffset.UTC)
            val expected = mapOf(
                RepeaterMode.Add to fixture.add,
                RepeaterMode.CatchUp to fixture.catchUp,
                RepeaterMode.FromCompletion to fixture.fromCompletion,
            )
            for ((mode, nextTime) in expected) {
                val schedule = OrgSchedule(original, Repeater(mode, fixture.amount, fixture.unit))
                val next = RecurrenceCalculator.next(schedule, original, completion, ZoneOffset.UTC)
                assertEquals("$mode " + fixture.unit, local(nextTime), next?.localTime)
                assertEquals(local(nextTime).toInstant(ZoneOffset.UTC), next?.scheduledAt)
            }
        }
    }

    @Test
    fun catchUpTakesAtLeastOneStepAndSkipsEqualInstantsForEveryUnit() {
        val original = local("2026-01-15T09:00")
        for (unit in RepeaterUnit.entries) {
            val catchUp = OrgSchedule(original, Repeater(RepeaterMode.CatchUp, 1, unit))
            val add = catchUp.copy(repeater = Repeater(RepeaterMode.Add, 1, unit))
            val early = original.minusHours(1).toInstant(ZoneOffset.UTC)
            val first = checkNotNull(RecurrenceCalculator.next(add, original, early, ZoneOffset.UTC))
            assertEquals(first, RecurrenceCalculator.next(catchUp, original, early, ZoneOffset.UTC))
            val afterEquality = checkNotNull(RecurrenceCalculator.next(
                catchUp, original, first.scheduledAt, ZoneOffset.UTC,
            ))
            assertTrue(afterEquality.scheduledAt > first.scheduledAt)
        }
    }

    @Test
    fun savedLocalCursorRecoversMonthAndLeapDayAnchorsAfterClamping() {
        val january = local("2025-01-31T09:00")
        val februaryCursor = local("2025-02-28T09:00")
        val monthly = OrgSchedule(january, Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Month))
        val completed = februaryCursor.toInstant(ZoneOffset.UTC)
        assertEquals(local("2025-03-31T09:00"), RecurrenceCalculator.next(
            monthly, februaryCursor, completed, ZoneOffset.UTC,
        )?.localTime)
        val addMonthly = monthly.copy(repeater = Repeater(RepeaterMode.Add, 1, RepeaterUnit.Month))
        assertEquals(local("2025-03-28T09:00"), RecurrenceCalculator.next(
            addMonthly, februaryCursor, completed, ZoneOffset.UTC,
        )?.localTime)

        val yearly = OrgSchedule(local("2024-02-29T09:00"), Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Year))
        val beforeLeap = local("2027-02-28T09:00")
        assertEquals(local("2028-02-29T09:00"), RecurrenceCalculator.next(
            yearly, beforeLeap, beforeLeap.toInstant(ZoneOffset.UTC), ZoneOffset.UTC,
        )?.localTime)
    }

    @Test
    fun reimportedScheduleAndRestoredCursorAreSufficientInputs() {
        fun imported(timestamp: String, title: String): OrgSchedule {
            val source = """
                * TODO $title
                SCHEDULED: $timestamp
                :PROPERTIES:
                :ID: 9ad24e8b-dbe0-44b4-bb85-85847f634d41
                :END:
            """.trimIndent()
            val result = OrgParser.parse(listOf(OrgSource("tasks.org", source.encodeToByteArray())))
                as OrgParseResult.Parsed
            return checkNotNull(result.entries.single().schedule)
        }
        val initial = imported("<2026-12-07 09:00 +1d>", "Before")
        val reimport = imported("<2026-12-07 Sat 09:00 +1d>", "After")
        assertEquals(initial, reimport)
        val cursor = local("2026-12-14T09:00")
        val completion = cursor.plusMinutes(20).toInstant(ZoneOffset.UTC)
        val restored = RecurrenceCalculator.next(reimport, cursor, completion, ZoneOffset.UTC)
        assertEquals(local("2026-12-15T09:00"), restored?.localTime)
        assertEquals(restored, RecurrenceCalculator.next(initial, cursor, completion, ZoneOffset.UTC))
    }

    @Test
    fun resolvesGapAtFirstValidInstantAndUsesEarlierOffsetInOverlap() {
        val pacific = ZoneId.of("America/Los_Angeles")
        val gap = local("2026-03-08T02:30")
        assertEquals(
            ResolvedOccurrence(gap, Instant.parse("2026-03-08T10:00:00Z")),
            RecurrenceCalculator.resolve(gap, pacific),
        )
        val overlap = local("2026-11-01T01:30")
        assertEquals(Instant.parse("2026-11-01T08:30:00Z"),
            RecurrenceCalculator.resolve(overlap, pacific).scheduledAt)
        val hourly = OrgSchedule(overlap, Repeater(RepeaterMode.FromCompletion, 1, RepeaterUnit.Hour))
        assertEquals(
            ResolvedOccurrence(overlap, Instant.parse("2026-11-01T09:30:00Z")),
            RecurrenceCalculator.next(hourly, overlap, Instant.parse("2026-11-01T08:30:00Z"), pacific),
        )
    }

    @Test
    fun catchUpSkipsCollapsedInstantsAcrossWholeSkippedCivilDay() {
        val apia = ZoneId.of("Pacific/Apia")
        val original = local("2011-12-29T23:30")
        val schedule = OrgSchedule(original, Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Hour))
        assertEquals(
            ResolvedOccurrence(local("2011-12-31T00:30"), Instant.parse("2011-12-30T10:30:00Z")),
            RecurrenceCalculator.next(schedule, original, Instant.parse("2011-12-30T10:00:00Z"), apia),
        )
    }

    @Test(timeout = 2_000)
    fun longOverdueHourlyCatchUpIsBoundedAndUnrepresentableTimesFail() {
        val original = local("0001-01-01T00:00")
        val schedule = OrgSchedule(original, Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Hour))
        val late = Instant.parse("9999-12-31T23:00:00Z")
        assertEquals(late.plusSeconds(3600), RecurrenceCalculator.next(
            schedule, original, late, ZoneOffset.UTC,
        )?.scheduledAt)
        assertThrows(DateTimeException::class.java) {
            RecurrenceCalculator.next(schedule, LocalDateTime.MAX, Instant.MAX, ZoneOffset.UTC)
        }
        assertNull(RecurrenceCalculator.next(OrgSchedule(original), original, late, ZoneOffset.UTC))
    }

    @Test
    fun matchesDocumentedPolicyForEmacsReferenceCases() {
        val fixtures = orgFixture("repeater-reference.tsv").decodeToString().lineSequence().drop(1).filter {
            it.isNotBlank()
        }
        for (fixture in fixtures) {
            val (expression, original, completion, emacs, expected) = fixture.split('\t')
            val timestamp = original.replace('T', ' ')
            val source = """
                * TODO Fixture
                SCHEDULED: <$timestamp $expression>
                :PROPERTIES:
                :ID: 9ad24e8b-dbe0-44b4-bb85-85847f634d41
                :END:
            """.trimIndent()
            val parsed = OrgParser.parse(listOf(OrgSource("reference.org", source.encodeToByteArray())))
                as OrgParseResult.Parsed
            val schedule = checkNotNull(parsed.entries.single().schedule)
            val actual = RecurrenceCalculator.next(
                schedule, local(original), local(completion).toInstant(ZoneOffset.UTC), ZoneOffset.UTC,
            )
            assertEquals("$expression (Emacs: $emacs)", local(expected), actual?.localTime)
        }
    }

    private fun local(value: String): LocalDateTime = LocalDateTime.parse(value)

    private data class ModeFixture(
        val unit: RepeaterUnit,
        val amount: Int,
        val original: String,
        val completed: String,
        val add: String,
        val catchUp: String,
        val fromCompletion: String,
    )
}
