package com.minimumviablegrind.millstone.task

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeReader
import com.minimumviablegrind.millstone.domain.RuntimeRepository
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.SessionInterval
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.domain.TaskSession
import com.minimumviablegrind.millstone.domain.TaskEventSource
import com.minimumviablegrind.millstone.reminder.ReminderAction
import com.minimumviablegrind.millstone.reminder.ReminderToken
import com.minimumviablegrind.millstone.reminder.ReminderTransitions
import com.minimumviablegrind.millstone.sync.ImportReconciler
import java.util.UUID

internal sealed interface TaskAction {
    data class Start(val occurrenceId: UUID) : TaskAction
    data class Pause(val sessionId: UUID) : TaskAction
    data class Resume(val sessionId: UUID) : TaskAction
    data class Stop(val sessionId: UUID) : TaskAction
    data class Complete(val occurrenceId: UUID) : TaskAction
    data class StartFromReminder(val token: ReminderToken) : TaskAction
}

internal class TaskEngine(
    private val runtime: RuntimeRepository,
    private val clock: MillstoneClock,
    private val definition: suspend (UUID) -> ImportedEntry?,
    private val isScriptEnabled: suspend (String) -> Boolean,
    private val newId: () -> UUID = UUID::randomUUID,
) {
    private val reminders = ReminderTransitions(newId)
    private val reconciliation = ImportReconciler(newId)

    suspend fun act(action: TaskAction): Boolean = runtime.commit {
        val now = clock.read()
        val plan = Transition(this, now)
        when (action) {
            is TaskAction.Start -> plan.start(action.occurrenceId)
            is TaskAction.Pause -> plan.pause(action.sessionId)
            is TaskAction.Resume -> plan.resume(action.sessionId)
            is TaskAction.Stop -> plan.stop(action.sessionId)
            is TaskAction.Complete -> plan.complete(action.occurrenceId)
            is TaskAction.StartFromReminder -> plan.startFromReminder(action.token)
        }
        plan.result()
    }.isNotEmpty()

    private inner class Transition(private val state: RuntimeReader, private val now: ClockReading) {
        private val createdSessions = mutableListOf<TaskSession>()
        private val changedSessions = mutableListOf<TaskSession>()
        private val createdIntervals = mutableListOf<SessionInterval>()
        private val closedIntervals = mutableListOf<SessionInterval>()
        private val events = mutableListOf<NewEvent>()
        private var scheduling = RuntimeUpdate()
        private var reminderId: UUID? = null

        suspend fun start(occurrenceId: UUID) {
            val occurrence = state.occurrence(occurrenceId)?.takeIf { it.status == OccurrenceStatus.Open } ?: return
            val live = state.liveSessions()
            if (live.any { it.occurrenceId == occurrence.id }) return
            val entry = definition(occurrence.taskId) ?: return
            start(occurrence, entry, live)
        }

        private suspend fun start(occurrence: Occurrence, entry: ImportedEntry, live: List<TaskSession>) {
            pauseRunning(live)
            val session = TaskSession(
                newId(), occurrence.id, occurrence.taskId, occurrence.title, entry.expectedDuration, now.instant,
            )
            createdSessions += session
            openInterval(session)
            event(EventType.TaskStarted, session)
        }

        suspend fun startFromReminder(token: ReminderToken) {
            val occurrenceId = state.reminder(token.id)?.occurrenceId ?: return
            val occurrence = state.occurrence(occurrenceId)?.takeIf { it.status == OccurrenceStatus.Open } ?: return
            val entry = definition(occurrence.taskId) ?: return
            val acknowledge = reminders.action(state, token, ReminderAction.Acknowledge, now)
            if (acknowledge.events.isEmpty()) return
            scheduling = acknowledge
            reminderId = token.id
            val live = state.liveSessions()
            val session = live.firstOrNull { it.occurrenceId == occurrence.id }
            when (session?.status) {
                null -> start(occurrence, entry, live)
                SessionStatus.Paused -> resume(session, live)
                else -> Unit
            }
        }

        suspend fun pause(sessionId: UUID) {
            val session = state.session(sessionId)?.takeIf { it.status == SessionStatus.Running } ?: return
            pause(session, switched = false)
        }

        suspend fun resume(sessionId: UUID) {
            val session = state.session(sessionId)?.takeIf { it.status == SessionStatus.Paused } ?: return
            if (state.occurrence(session.occurrenceId)?.status != OccurrenceStatus.Open) return
            resume(session, state.liveSessions())
        }

        suspend fun stop(sessionId: UUID) {
            val session = state.liveSessions().firstOrNull { it.id == sessionId } ?: return
            end(session, SessionStatus.Stopped)
            event(EventType.TaskStopped, session)
        }

        suspend fun complete(occurrenceId: UUID) {
            val occurrence = state.occurrence(occurrenceId) ?: return
            val session = state.liveSessions().firstOrNull { it.occurrenceId == occurrenceId }
            if (occurrence.status == OccurrenceStatus.Completed ||
                (occurrence.status == OccurrenceStatus.Archived && session == null)
            ) return
            if (session != null) end(session, SessionStatus.Completed)
            scheduling = reconciliation.completeOccurrence(
                state, occurrence, definition(occurrence.taskId), now, isScriptEnabled,
            )
            events += NewEvent.capture(
                newId(), EventPayload.Task(EventType.TaskCompleted, session?.title ?: occurrence.title, TaskEventSource.User),
                now, EventCorrelation(taskId = occurrence.taskId, occurrenceId = occurrenceId, sessionId = session?.id),
            )
        }

        private suspend fun pauseRunning(live: List<TaskSession>) {
            live.firstOrNull { it.status == SessionStatus.Running }?.let { pause(it, switched = true) }
        }

        private suspend fun pause(session: TaskSession, switched: Boolean) {
            closeInterval(session)
            changedSessions += session.copy(status = SessionStatus.Paused)
            event(EventType.TaskPaused, session, switched)
        }

        private suspend fun resume(session: TaskSession, live: List<TaskSession>) {
            pauseRunning(live)
            changedSessions += session.copy(status = SessionStatus.Running)
            openInterval(session)
            event(EventType.TaskResumed, session)
        }

        private suspend fun end(session: TaskSession, status: SessionStatus) {
            if (session.status == SessionStatus.Running) closeInterval(session)
            changedSessions += session.copy(status = status, endedAt = now.instant)
        }

        private fun openInterval(session: TaskSession) {
            createdIntervals += SessionInterval(
                newId(), session.id, now.instant, now.elapsedRealtimeMillis, now.bootCount,
            )
        }

        private suspend fun closeInterval(session: TaskSession) {
            val open = state.intervals(session.id).single { it.endedAt == null }
            val tracked = open.trackedTime(now)
            closedIntervals += open.copy(endedAt = now.instant, elapsedMillis = tracked.millis, estimated = tracked.estimated)
        }

        private fun event(type: EventType, session: TaskSession, switched: Boolean = false) {
            val source = when {
                switched -> TaskEventSource.TaskSwitch
                reminderId != null -> TaskEventSource.Reminder
                else -> TaskEventSource.User
            }
            events += NewEvent.capture(
                newId(), EventPayload.Task(type, session.title, source), now,
                EventCorrelation(
                    taskId = session.taskId, occurrenceId = session.occurrenceId,
                    sessionId = session.id, reminderId = reminderId,
                ),
            )
        }

        fun result() = scheduling.copy(
            sessions = RowEdits(createdSessions, changedSessions),
            intervals = RowEdits(createdIntervals, closedIntervals),
            events = scheduling.events + events,
        )
    }
}
