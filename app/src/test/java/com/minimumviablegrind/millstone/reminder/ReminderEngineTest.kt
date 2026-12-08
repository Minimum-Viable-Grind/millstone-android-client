package com.minimumviablegrind.millstone.reminder

import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.EventEnvelope
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderPriority
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RuntimeReader
import com.minimumviablegrind.millstone.domain.RuntimeRepository
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.events.EventJson
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderEngineTest {
    private val clock = FakeClock()
    private val runtime = MemoryRuntime()
    private val alarms = FakeAlarms()
    private val notices = FakeNotices(clock)
    private val alerts = FakeAlerts()
    private val surface = UUID.randomUUID()

    @Test
    fun priorityThenDueTimeThenUuidOrderDoesNotPreemptPresentation() = runTest {
        val engine = engine()
        val normal = add(priority = ReminderPriority.Normal)
        val later = add(priority = ReminderPriority.High, due = clock.now.minusSeconds(1))
        val early = add(priority = ReminderPriority.High, due = clock.now.minusSeconds(5), id = UUID(0, 1))
        val tied = add(priority = ReminderPriority.High, due = clock.now.minusSeconds(5), id = UUID(0, 2))
        engine.setSurface(surface, true)
        engine.refresh()
        assertEquals(listOf(early, tied, later, normal).map { it.id }, engine.board.value.queued.map { it.id })
        assertEquals(4, runtime.events.count { it.type == EventType.ReminderTriggered })
        engine.shownOnScreen(surface, early.token)
        engine.shownOnScreen(surface, early.token)
        val lateArrival = add(priority = ReminderPriority.High, due = clock.now.minusSeconds(10))
        engine.refresh()
        assertEquals(early.id, engine.board.value.active?.id)
        assertEquals(lateArrival.id, engine.board.value.queued.first().id)
        assertEquals(listOf(early.token), alerts.started)
        engine.act(early.token, ReminderAction.Acknowledge)
        assertEquals(lateArrival.id, engine.board.value.active?.id)
        assertEquals(1, runtime.events.count { it.type == EventType.ReminderAcknowledged })
    }

    @Test
    fun deniedNotificationNeverStartsTimeoutAndForegroundRestoresIt() = runTest {
        notices.enabled = false
        val due = add(timeout = Duration.ofSeconds(5))
        val engine = engine()
        engine.refresh()
        assertEquals(NoticeIssue.NotificationsUnavailable, engine.board.value.noticeIssue)
        clock.now = clock.now.plusSeconds(60)
        engine.refresh()
        assertEquals(ReminderStatus.Queued, runtime.reminder(due.id)?.status)
        assertNull(runtime.reminder(due.id)?.timeoutAt)
        assertTrue(runtime.events.none { it.type == EventType.ReminderMissed })

        engine.setSurface(surface, true)
        engine.refresh()
        engine.shownOnScreen(surface, due.token)
        val deadline = clock.now.plusSeconds(5)
        assertEquals(deadline, runtime.reminder(due.id)?.timeoutAt)
        assertNotNull(runtime.alarm(AlarmKind.ReminderTimeout, due.id)?.dueAt)
        engine.setSurface(surface, false)
        assertTrue(alerts.stopped > 0)

        clock.now = deadline
        engine().refresh()
        assertEquals(ReminderStatus.Missed, runtime.reminder(due.id)?.status)
        assertEquals(1, runtime.events.count { it.type == EventType.ReminderMissed })
    }

    @Test
    fun backgroundNotificationFallbackStartsTimeoutWithoutForegroundSound() = runTest {
        val due = add(timeout = Duration.ofSeconds(15), fullScreen = true)
        val engine = engine()
        engine.refresh()
        assertEquals(ReminderStatus.Presented, runtime.reminder(due.id)?.status)
        assertEquals(clock.now.plusSeconds(15), runtime.reminder(due.id)?.timeoutAt)
        assertEquals(NoticeIssue.FullScreenUnavailable, engine.board.value.noticeIssue)
        assertEquals(listOf(due.token to false), notices.posted)
        engine.setSurface(surface, true)
        engine.shownOnScreen(surface, due.token)
        assertTrue(alerts.started.isEmpty())
        assertEquals(1, runtime.events.count { it.type == EventType.ReminderTriggered })
    }

    @Test
    fun snoozePreservesIdentityAndRejectsOldAlarmAndActionTokens() = runTest {
        val due = add(due = clock.now.plusSeconds(30))
        val old = requireNotNull(runtime.alarm(AlarmKind.Reminder, due.id))
        val engine = engine()
        engine.setSurface(surface, true)
        engine.refresh()
        engine.alarmDelivered(AlarmDelivery(old.id, old.generation))
        assertTrue(runtime.events.isEmpty())
        clock.now = due.dueAt
        engine.alarmDelivered(AlarmDelivery(old.id, old.generation))
        engine.alarmDelivered(AlarmDelivery(old.id, old.generation))
        engine.shownOnScreen(surface, due.token)
        engine.act(due.token, ReminderAction.Dismiss)
        assertEquals(ReminderStatus.Presented, runtime.reminder(due.id)?.status)
        engine.act(due.token, ReminderAction.Snooze(Duration.ofSeconds(2)))
        assertEquals(ReminderStatus.Presented, runtime.reminder(due.id)?.status)
        engine.act(due.token, ReminderAction.Snooze(Duration.ofMinutes(5)))
        val snoozed = requireNotNull(runtime.reminder(due.id))
        val next = requireNotNull(runtime.alarm(AlarmKind.Reminder, due.id))
        assertEquals(old.id, next.id)
        assertTrue(next.generation > old.generation)
        assertEquals(2, snoozed.attempt)
        assertEquals(due.dueAt, snoozed.originalDueAt)
        assertEquals(clock.now.plusSeconds(300), snoozed.dueAt)

        clock.now = snoozed.dueAt
        engine.alarmDelivered(AlarmDelivery(old.id, old.generation))
        assertEquals(ReminderStatus.Scheduled, runtime.reminder(due.id)?.status)
        engine.alarmDelivered(AlarmDelivery(next.id, next.generation))
        engine.shownOnScreen(surface, snoozed.token)
        engine.act(due.token, ReminderAction.Acknowledge)
        assertEquals(ReminderStatus.Presented, runtime.reminder(due.id)?.status)
        engine.act(snoozed.token, ReminderAction.Acknowledge)
        assertEquals(
            listOf(EventType.ReminderTriggered, EventType.ReminderSnoozed, EventType.ReminderTriggered,
                EventType.ReminderAcknowledged),
            runtime.events.map { it.type },
        )
        assertEquals(snoozed.dueAt, (runtime.events[1].payload as EventPayload.Reminder).snoozedUntil)
        assertEquals(2, (runtime.events[2].payload as EventPayload.Reminder).attempt)
    }

    @Test
    fun startupDeliversLongOverdueAndDismissesOnlyAnOptionalReminder() = runTest {
        val due = add(due = clock.now.minus(Duration.ofDays(400)), acknowledge = false)
        val engine = engine()
        engine.setSurface(surface, true)
        engine.refresh()
        assertEquals(ReminderStatus.Queued, runtime.reminder(due.id)?.status)
        engine.shownOnScreen(surface, due.token)
        assertNull(runtime.reminder(due.id)?.timeoutAt)
        engine.act(due.token, ReminderAction.Dismiss)
        engine.act(due.token, ReminderAction.Dismiss)
        assertEquals(ReminderStatus.Dismissed, runtime.reminder(due.id)?.status)
        assertEquals(1, runtime.events.count { it.type == EventType.ReminderDismissed })
    }

    @Test
    fun alarmSchedulesReapplyAfterRestartAndPermissionChangeAndRetryFailure() = runTest {
        val due = add(due = clock.now.plusSeconds(60))
        val alarm = requireNotNull(runtime.alarm(AlarmKind.Reminder, due.id))
        val engine = engine()
        alarms.fail = true
        engine.refresh()
        assertEquals(AlarmAccuracy.Failed, engine.board.value.accuracy)
        assertNull(runtime.alarm(AlarmKind.Reminder, due.id)?.appliedGeneration)
        alarms.fail = false
        engine.refresh()
        assertEquals(AlarmAccuracy.Inexact, engine.board.value.accuracy)
        assertEquals(alarm.generation, runtime.alarm(AlarmKind.Reminder, due.id)?.appliedGeneration)
        engine.refresh()
        assertEquals(2, alarms.applied.size)
        val restarted = engine()
        restarted.refresh()
        assertEquals(3, alarms.applied.size)
        alarms.exact = true
        restarted.refresh()
        assertEquals(4, alarms.applied.size)
        assertEquals(AlarmAccuracy.Exact, restarted.board.value.accuracy)
        assertTrue(alarms.applied.all { it.id == alarm.id })
    }

    @Test
    fun scriptDesiredScheduleWaitsForConsumerAndSharesGenerationChecks() = runTest {
        val task = Occurrence(UUID.randomUUID(), UUID.randomUUID(), "Script", null, null)
        runtime.occurrences[task.id] = task
        val now = clock.now
        val alarm = DesiredAlarm(UUID.randomUUID(), AlarmKind.Script, task.id, now, 2)
        runtime.alarms[alarm.id] = alarm
        engine().refresh()
        assertTrue(alarms.applied.isEmpty())
        val invoked = mutableListOf<DesiredAlarm>()
        val attached = engine(ScheduledScriptDelivery { invoked += it })
        attached.refresh()
        attached.alarmDelivered(AlarmDelivery(alarm.id, 1))
        attached.alarmDelivered(AlarmDelivery(alarm.id, 2))
        assertEquals(listOf(alarm.id), invoked.map { it.id })
        assertTrue(runtime.events.isEmpty())
    }

    private fun engine(scripts: ScheduledScriptDelivery? = null) =
        ReminderEngine(runtime, { emptyList() }, clock, alarms, notices, alerts, scripts)

    private fun add(
        due: Instant = clock.now,
        timeout: Duration? = null,
        priority: ReminderPriority = ReminderPriority.Normal,
        fullScreen: Boolean = false,
        acknowledge: Boolean = true,
        id: UUID = UUID.randomUUID(),
    ): ReminderInstance {
        val options = ReminderOptions(timeout = timeout, priority = priority, fullscreen = fullScreen, acknowledge = acknowledge)
        val reminder = ReminderInstance(id, null, "Fixture", due, options = options)
        runtime.items[id] = reminder
        val alarm = DesiredAlarm(UUID.randomUUID(), AlarmKind.Reminder, id, due, 1)
        runtime.alarms[alarm.id] = alarm
        return reminder
    }

    private class FakeClock : MillstoneClock {
        var now: Instant = Instant.parse("2026-12-07T20:00:00Z")
        override suspend fun read() = ClockReading(now, ZoneOffset.UTC, 0, 1)
    }

    private class FakeAlarms : ReminderAlarms {
        var exact = false
        var fail = false
        val applied = mutableListOf<DesiredAlarm>()
        override fun exactAllowed() = exact
        override fun apply(alarm: DesiredAlarm): AlarmAccuracy {
            applied += alarm
            return if (fail) AlarmAccuracy.Failed else if (exact) AlarmAccuracy.Exact else AlarmAccuracy.Inexact
        }
    }

    private class FakeNotices(private val clock: FakeClock) : ReminderNotices {
        var enabled = true
        val posted = mutableListOf<Pair<ReminderToken, Boolean>>()
        override fun permissions() = PresentationPermissions(notifications = enabled)
        override suspend fun show(reminder: ReminderInstance, continuation: Boolean): NoticeResult {
            if (!enabled) return NoticeResult(null, NoticeIssue.NotificationsUnavailable)
            posted += reminder.token to continuation
            return NoticeResult(clock.now, NoticeIssue.FullScreenUnavailable.takeIf { reminder.options.fullscreen })
        }
        override fun cancel() = Unit
    }

    private class FakeAlerts : ForegroundAlerts {
        val started = mutableListOf<ReminderToken>()
        var stopped = 0
        override fun play(reminder: ReminderInstance) { started += reminder.token }
        override fun stop() { stopped++ }
    }

    private class MemoryRuntime : RuntimeRepository {
        val items = mutableMapOf<UUID, ReminderInstance>()
        val alarms = mutableMapOf<UUID, DesiredAlarm>()
        val occurrences = mutableMapOf<UUID, Occurrence>()
        val events = mutableListOf<NewEvent>()
        private val deviceId = UUID.randomUUID()
        fun alarm(kind: AlarmKind, target: UUID) = alarms.values.singleOrNull { it.kind == kind && it.targetId == target }
        override suspend fun commit(plan: suspend RuntimeReader.() -> RuntimeUpdate): List<RecordedEvent> {
            val changes = plan(this)
            changes.reminders.update.forEach { items[it.id] = it }
            changes.alarms.forEach { alarms[it.id] = it }
            return changes.events.map {
                events += it
                RecordedEvent(events.size.toLong(), deviceId, EventEnvelope(
                    it.id, it.type, it.timestamp, it.exportDate, it.correlation, EventJson.payload(it), EventJson.SCHEMA_VERSION,
                ))
            }
        }
        override suspend fun occurrence(id: UUID) = occurrences[id]
        override suspend fun occurrences(taskId: UUID) = emptyList<Occurrence>()
        override suspend fun recurrence(taskId: UUID) = null
        override suspend fun reminder(id: UUID) = items[id]
        override suspend fun reminderForOccurrence(occurrenceId: UUID) = items.values.find { it.occurrenceId == occurrenceId }
        override suspend fun reminders(status: ReminderStatus) = items.values.filter { it.status == status }
            .sortedBy { it.dueAt }
        override suspend fun desiredAlarm(id: UUID) = alarms[id]
        override suspend fun desiredAlarms() = alarms.values.toList()
        override suspend fun session(id: UUID) = null
        override suspend fun liveSessions() = emptyList<Nothing>()
        override suspend fun sessions(occurrenceId: UUID) = emptyList<Nothing>()
        override suspend fun intervals(sessionId: UUID) = emptyList<Nothing>()
        override suspend fun invocations(scriptFilename: String) = emptyList<Nothing>()
        override suspend fun scriptInvocation(id: UUID) = null
        override suspend fun latestInvocation(scriptFilename: String) = null
        override suspend fun runningInvocations() = emptyList<Nothing>()
        override suspend fun callbackInvocation(scriptFilename: String, eventId: UUID) = null
        override suspend fun scheduledInvocation(occurrenceId: UUID) = null
        override suspend fun unscheduledInvocation(taskId: UUID, entryFingerprint: String, scriptFingerprint: String) = null
        override suspend fun subscriptions(scriptFilename: String) = emptyList<Nothing>()
    }
}
