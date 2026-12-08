package com.minimumviablegrind.millstone.task

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.data.MillstoneDatabase
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedScript
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.reminder.ReminderTransitions
import com.minimumviablegrind.millstone.reminder.token
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskEngineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database = Room.inMemoryDatabaseBuilder(context, MillstoneDatabase::class.java).build()
    private var store = RoomPersistence(database)
    private val start = Instant.parse("2026-12-10T10:00:00Z")
    private var clock = ClockReading(start, ZoneOffset.UTC, 100_000, 3)
    private val engine get() = TaskEngine(store, MillstoneClock { clock }, store::taskDefinition, store::canScheduleScript)
    private val reminders = ReminderTransitions(UUID::randomUUID)

    @After
    fun close() = database.close()

    @Test
    fun concurrentStartsAndResumeMaintainOneRunningTask() = runBlocking {
        val entries = (1..3).map { entry(it) }
        importTaskFixture(store, clock, entries)
        val occurrences = entries.map { occurrence(it) }
        val taskEngine = engine

        val starts = occurrences.map { occurrence ->
            async { taskEngine.act(TaskAction.Start(occurrence.id)) }
        }.awaitAll()
        assertEquals(listOf(true, true, true), starts)
        val live = store.liveSessions()
        val running = live.single { it.status == SessionStatus.Running }
        assertEquals(2, live.count { it.status == SessionStatus.Paused })
        assertFalse(taskEngine.act(TaskAction.Start(running.occurrenceId)))
        assertEquals(
            listOf(EventType.TaskStarted, EventType.TaskPaused, EventType.TaskStarted, EventType.TaskPaused, EventType.TaskStarted),
            taskEvents(),
        )
        val paused = live.first { it.status == SessionStatus.Paused }
        assertTrue(taskEngine.act(TaskAction.Resume(paused.id)))
        assertFalse(taskEngine.act(TaskAction.Resume(paused.id)))
        assertEquals(paused.id, store.liveSessions().single { it.status == SessionStatus.Running }.id)
        assertEquals(2, store.intervals(paused.id).size)
        assertTrue(taskEngine.act(TaskAction.Stop(paused.id)))
        assertTrue(store.liveSessions().all { it.status == SessionStatus.Paused })
        assertEquals(listOf(EventType.TaskPaused, EventType.TaskResumed, EventType.TaskStopped), taskEvents().takeLast(3))
    }

    @Test
    fun pauseResumeStopAndRestartKeepSeparateSessionsAndExcludePausedTime() = runBlocking {
        val entry = entry(1).copy(expectedDuration = Duration.ofSeconds(1))
        importTaskFixture(store, clock, listOf(entry))
        val occurrence = occurrence(entry)
        val taskEngine = engine
        assertTrue(taskEngine.act(TaskAction.Start(occurrence.id)))
        val session = store.liveSessions().single()
        clock = clock.copy(instant = start.minusSeconds(3600), elapsedRealtimeMillis = 112_000)
        assertEquals(SessionStatus.Running, store.session(session.id)?.status)
        assertTrue(taskEngine.act(TaskAction.Pause(session.id)))
        assertFalse(taskEngine.act(TaskAction.Pause(session.id)))
        clock = clock.copy(instant = start.plusSeconds(300), elapsedRealtimeMillis = 400_000)
        assertTrue(taskEngine.act(TaskAction.Resume(session.id)))
        clock = clock.copy(instant = start.plusSeconds(305), elapsedRealtimeMillis = 405_000)
        assertTrue(taskEngine.act(TaskAction.Stop(session.id)))
        assertFalse(taskEngine.act(TaskAction.Stop(session.id)))
        assertEquals(TrackedTime(17_000, false), store.intervals(session.id).trackedTime())
        assertEquals(OccurrenceStatus.Open, store.occurrence(occurrence.id)?.status)
        assertTrue(taskEngine.act(TaskAction.Start(occurrence.id)))
        assertNotEquals(session.id, store.liveSessions().single().id)
        assertTrue(taskEngine.act(TaskAction.Complete(occurrence.id)))
        assertFalse(taskEngine.act(TaskAction.Complete(occurrence.id)))
        importTaskFixture(store, clock, listOf(entry.copy(title = "Edited outside Android")))
        assertEquals(OccurrenceStatus.Completed, store.observeTasks().first().agenda.single().occurrence?.status)
        val history = store.observeTaskHistory(30).first()
        assertEquals(setOf(SessionStatus.Stopped, SessionStatus.Completed), history.sessions.map { it.session.status }.toSet())
        assertTrue(history.sessions.all { it.session.title == entry.title })
        assertEquals(1, history.events.count { it.event.type == EventType.TaskCompleted })
    }

    @Test
    fun completeAdvancesPastRepeaterOnceAndReconcilesReminderAndScriptAlarms() = runBlocking {
        val schedule = OrgSchedule(LocalDateTime.parse("2026-12-07T09:00"), Repeater(RepeaterMode.Add, 1, RepeaterUnit.Day))
        val entry = entry(1).copy(schedule = schedule, reminderEnabled = true, scriptFilename = "routine.lua")
        val script = ImportedScript("routine.lua", "hash", 1)
        store.updateSettings { it.copy(storageTreeUri = "content://fixture") }
        importTaskFixture(store, clock, listOf(entry), listOf(script))
        val old = occurrence(entry)
        val oldReminder = requireNotNull(store.reminderForOccurrence(old.id))
        val taskEngine = engine
        assertTrue(taskEngine.act(TaskAction.Start(old.id)))
        assertTrue(taskEngine.act(TaskAction.Stop(store.liveSessions().single().id)))
        assertEquals(old.id, store.recurrence(old.taskId)?.currentOccurrenceId)
        assertEquals(ReminderStatus.Scheduled, store.reminder(oldReminder.id)?.status)
        val completion = List(2) { async { taskEngine.act(TaskAction.Complete(old.id)) } }.awaitAll()
        assertEquals(1, completion.count { it })
        assertEquals(SessionStatus.Stopped, store.sessions(old.id).single().status)
        assertNull(store.eventsAfter(0, 30).single { it.event.type == EventType.TaskCompleted }.event.correlation.sessionId)
        val cursor = requireNotNull(store.recurrence(old.taskId))
        assertEquals(schedule, cursor.importedSchedule)
        val next = requireNotNull(store.occurrence(cursor.currentOccurrenceId))
        assertEquals(schedule.localTime.plusDays(1), next.originalScheduledLocal)
        assertEquals(ReminderStatus.Cancelled, store.reminder(oldReminder.id)?.status)
        assertEquals(2, store.desiredAlarms().count { it.dueAt == null })
        val nextReminder = requireNotNull(store.reminderForOccurrence(next.id))
        assertTrue(store.desiredAlarms().any { it.kind == AlarmKind.Script && it.targetId == next.id && it.dueAt != null })
        store.commit { reminders.sweep(this, clock) }
        assertEquals(ReminderStatus.Queued, store.reminder(nextReminder.id)?.status)
        assertEquals(1, store.reminders(ReminderStatus.Queued).size)
        importTaskFixture(store, clock, listOf(entry.copy(title = "New title")), listOf(script))
        assertEquals(next.id, store.recurrence(old.taskId)?.currentOccurrenceId)
        assertEquals(nextReminder.id, store.reminderForOccurrence(next.id)?.id)
        assertEquals(2, store.occurrences(old.taskId).size)

        val explicit = entry.copy(schedule = schedule.copy(repeater = Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Day)))
        importTaskFixture(store, clock, listOf(explicit), listOf(script))
        assertEquals(old.id, store.recurrence(old.taskId)?.currentOccurrenceId)
        assertEquals(OccurrenceStatus.Completed, store.observeTasks().first().agenda.single().occurrence?.status)
        assertTrue(store.desiredAlarms().none { it.dueAt != null })
    }

    @Test
    fun earlyCompletionFromCompletionRepeaterSkipsItsCompletedIdentity() = runBlocking {
        val scheduled = LocalDateTime.ofInstant(start, ZoneOffset.UTC).plusDays(1)
        val entry = entry(1).copy(schedule = OrgSchedule(scheduled, Repeater(RepeaterMode.FromCompletion, 1, RepeaterUnit.Day)))
        importTaskFixture(store, clock, listOf(entry))
        val old = occurrence(entry)
        assertTrue(engine.act(TaskAction.Complete(old.id)))
        val cursor = requireNotNull(store.recurrence(old.taskId))
        assertEquals(scheduled.plusDays(1), store.occurrence(cursor.currentOccurrenceId)?.originalScheduledLocal)
        assertTrue(store.sessions(old.id).isEmpty())
    }

    @Test
    fun removedRunningOrPausedTaskFinishesFromSnapshotWithoutRevivingSchedule() = runBlocking {
        val old = entry(1).copy(schedule = OrgSchedule(LocalDateTime.ofInstant(start, ZoneOffset.UTC),
            Repeater(RepeaterMode.Add, 1, RepeaterUnit.Day)), reminderEnabled = true)
        val other = entry(2)
        importTaskFixture(store, clock, listOf(old, other))
        val occurrence = occurrence(old)
        val taskEngine = engine
        assertTrue(taskEngine.act(TaskAction.Start(occurrence.id)))
        val session = store.liveSessions().single()
        importTaskFixture(store, clock, listOf(other))
        assertEquals(SessionStatus.Running, store.session(session.id)?.status)
        assertTrue(store.observeTasks().first().live.single().archived)
        assertTrue(taskEngine.act(TaskAction.Start(occurrence(other).id)))
        assertFalse(taskEngine.act(TaskAction.Resume(session.id)))
        assertFalse(taskEngine.act(TaskAction.Start(occurrence.id)))
        assertTrue(taskEngine.act(TaskAction.Complete(occurrence.id)))
        assertEquals(SessionStatus.Completed, store.session(session.id)?.status)
        assertEquals(old.title, store.session(session.id)?.title)
        assertEquals(OccurrenceStatus.Completed, store.occurrences(occurrence.taskId).single().status)
        assertEquals(occurrence.id, store.recurrence(occurrence.taskId)?.currentOccurrenceId)
        assertTrue(store.desiredAlarms().all { it.dueAt == null })
    }

    @Test
    fun reminderStartResumesAndAcknowledgesOnceAndRejectsStaleAndExpiredAttempts() = runBlocking {
        val reminderEntry = entry(1).copy(reminderEnabled = true, reminder = ReminderOptions(timeout = Duration.ofSeconds(10)))
        val other = entry(2)
        importTaskFixture(store, clock, listOf(reminderEntry, other))
        val occurrence = occurrence(reminderEntry)
        val reminder = requireNotNull(store.reminderForOccurrence(occurrence.id))
        val taskEngine = engine
        assertTrue(taskEngine.act(TaskAction.Start(occurrence.id)))
        val session = store.liveSessions().single()
        assertTrue(taskEngine.act(TaskAction.Start(occurrence(other).id)))
        clock = clock.copy(instant = start.plusSeconds(3600))
        store.commit { reminders.sweep(this, clock) }
        assertFalse(taskEngine.act(TaskAction.StartFromReminder(reminder.token)))
        store.commit { reminders.visible(this, reminder.token, clock.instant) }
        assertFalse(taskEngine.act(TaskAction.StartFromReminder(reminder.token.copy(attempt = reminder.attempt + 1))))
        val shown = clock
        clock = clock.copy(instant = clock.instant.plusSeconds(10))
        assertFalse(taskEngine.act(TaskAction.StartFromReminder(reminder.token)))
        assertEquals(SessionStatus.Paused, store.session(session.id)?.status)
        clock = shown
        val accepted = List(2) { async { taskEngine.act(TaskAction.StartFromReminder(reminder.token)) } }.awaitAll()
        assertEquals(1, accepted.count { it })
        assertEquals(ReminderStatus.Acknowledged, store.reminder(reminder.id)?.status)
        assertEquals(session.id, store.liveSessions().single { it.status == SessionStatus.Running }.id)
        val events = store.eventsAfter(0, 30).filter { it.event.correlation.reminderId == reminder.id }
        assertEquals(listOf(EventType.ReminderTriggered, EventType.ReminderAcknowledged, EventType.TaskPaused,
            EventType.TaskResumed), events.map { it.event.type })
        assertTrue(store.desiredAlarms().none { it.targetId == reminder.id && it.dueAt != null })
    }

    @Test
    fun runningIntervalSurvivesRoomReopenAndClosesWithRebootEstimate() = runBlocking {
        val name = "task-stage06-${UUID.randomUUID()}.db"
        fun reopen() {
            database.close()
            database = Room.databaseBuilder(context, MillstoneDatabase::class.java, name).build()
            store = RoomPersistence(database)
        }
        try {
            reopen()
            val entry = entry(1)
            importTaskFixture(store, clock, listOf(entry))
            assertTrue(engine.act(TaskAction.Start(occurrence(entry).id)))
            val session = store.liveSessions().single()
            reopen()
            clock = clock.copy(instant = start.plusSeconds(6), elapsedRealtimeMillis = 106_000)
            assertEquals(TrackedTime(6_000, false), store.observeTasks().first().live.single().intervals.trackedTime(clock))
            clock = clock.copy(instant = start.plusSeconds(90), elapsedRealtimeMillis = 5_000, bootCount = 4)
            assertTrue(engine.act(TaskAction.Complete(session.occurrenceId)))
            assertEquals(TrackedTime(90_000, true), store.observeTaskHistory(30).first().sessions.single().intervals.trackedTime())
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    private fun entry(line: Int) = ImportedEntry(
        "tasks.org", line, 1, title = "Task $line", taskId = UUID.randomUUID(),
        schedule = OrgSchedule(LocalDateTime.ofInstant(start, ZoneOffset.UTC).plusHours(1)),
    )

    private suspend fun occurrence(entry: ImportedEntry) = store.occurrences(requireNotNull(entry.taskId)).single()

    private suspend fun taskEvents() = store.eventsAfter(0, 50).map { it.event.type }.filter {
        it.wireName.startsWith("task.")
    }
}
