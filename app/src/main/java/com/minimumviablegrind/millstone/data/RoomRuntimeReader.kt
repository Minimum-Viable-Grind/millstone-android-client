package com.minimumviablegrind.millstone.data

import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RuntimeReader
import java.util.UUID

internal class RoomRuntimeReader(private val dao: RuntimeDao) : RuntimeReader {
    override suspend fun occurrence(id: UUID) = dao.occurrence(id)?.value
    override suspend fun occurrences(taskId: UUID) = dao.occurrences(taskId).map(OccurrenceRow::value)
    override suspend fun recurrence(taskId: UUID) = dao.recurrence(taskId)?.value
    override suspend fun reminder(id: UUID) = dao.reminder(id)?.value
    override suspend fun reminderForOccurrence(occurrenceId: UUID) = dao.reminderForOccurrence(occurrenceId)?.value
    override suspend fun reminders(status: ReminderStatus) = dao.reminders(status).map(ReminderRow::value)
    override suspend fun desiredAlarm(id: UUID) = dao.alarm(id)?.value
    override suspend fun desiredAlarms() = dao.alarms().map(DesiredAlarmRow::value)
    override suspend fun session(id: UUID) = dao.session(id)?.value
    override suspend fun liveSessions() = dao.liveSessions().map(SessionRow::value)
    override suspend fun sessions(occurrenceId: UUID) = dao.sessions(occurrenceId).map(SessionRow::value)
    override suspend fun intervals(sessionId: UUID) = dao.intervals(sessionId).map(IntervalRow::value)
    override suspend fun invocations(scriptFilename: String) =
        dao.invocations(scriptFilename).map(InvocationRow::value)
    override suspend fun scriptInvocation(id: UUID) = dao.scriptInvocation(id)?.value
    override suspend fun latestInvocation(scriptFilename: String) = dao.latestInvocation(scriptFilename)?.value
    override suspend fun runningInvocations() = dao.runningInvocations().map(InvocationRow::value)
    override suspend fun callbackInvocation(scriptFilename: String, eventId: UUID) =
        dao.callbackInvocation(scriptFilename, eventId)?.value
    override suspend fun scheduledInvocation(occurrenceId: UUID) = dao.scheduledInvocation(occurrenceId)?.value
    override suspend fun unscheduledInvocation(taskId: UUID, entryFingerprint: String, scriptFingerprint: String) =
        dao.unscheduledInvocation(taskId, entryFingerprint, scriptFingerprint)?.value

    override suspend fun subscriptions(scriptFilename: String) =
        dao.subscriptions(scriptFilename).map(SubscriptionRow::value)
}
