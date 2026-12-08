package com.minimumviablegrind.millstone.sync

import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedSnapshot
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.RecurrenceCursor
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeReader
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.SubscriptionReplacement
import com.minimumviablegrind.millstone.domain.TodoState
import com.minimumviablegrind.millstone.org.RecurrenceCalculator
import java.time.DateTimeException
import java.time.Instant
import java.util.UUID

internal class ImportReconciler(private val newId: () -> UUID = UUID::randomUUID) {
    suspend fun completeOccurrence(
        state: RuntimeReader,
        occurrence: Occurrence,
        entry: ImportedEntry?,
        clock: ClockReading,
        isScriptEnabled: suspend (String) -> Boolean,
    ): RuntimeUpdate {
        val edits = Plan(state, clock, state.desiredAlarms(), newId)
        edits.complete(occurrence, entry, isScriptEnabled)
        return edits.finish(emptyList())
    }

    suspend fun plan(
        state: RuntimeReader,
        previous: ImportedSnapshot,
        snapshot: ImportedSnapshot,
        clock: ClockReading,
        automationEnabled: Boolean,
        isScriptEnabled: suspend (String) -> Boolean,
    ): RuntimeUpdate {
        val priorEntries = previous.entries.mapNotNull { entry -> entry.taskId?.let { it to entry } }.toMap()
        val nextEntries = snapshot.entries.mapNotNull { entry -> entry.taskId?.let { it to entry } }.toMap()
        val scripts = snapshot.scripts.associate { it.filename to it.fingerprint }
        val enabledScripts = if (!automationEnabled) emptySet() else snapshot.entries
            .filter(ImportedEntry::requestsScript)
            .mapNotNull(ImportedEntry::scriptFilename)
            .distinct()
            .filter { scripts[it] != null && isScriptEnabled(it) }
            .toSet()
        val edits = Plan(state, clock, state.desiredAlarms(), newId)
        for (id in priorEntries.keys + nextEntries.keys) {
            edits.task(id, priorEntries[id], nextEntries[id], enabledScripts)
        }
        val staleSubscriptions = previous.scripts.filter {
            it.filename !in enabledScripts || it.fingerprint != scripts[it.filename]
        }.mapNotNull {
            if (state.subscriptions(it.filename).isEmpty()) null
            else SubscriptionReplacement(it.filename, emptyList())
        }
        return edits.finish(staleSubscriptions)
    }

    private class Plan(
        private val state: RuntimeReader,
        private val clock: ClockReading,
        existingAlarms: List<DesiredAlarm>,
        private val newId: () -> UUID,
    ) {
        private val alarmsByTarget = existingAlarms.associateBy { it.kind to it.targetId }
        private val newOccurrences = mutableListOf<Occurrence>()
        private val changedOccurrences = mutableListOf<Occurrence>()
        private val cursors = mutableListOf<RecurrenceCursor>()
        private val clearedCursors = mutableSetOf<UUID>()
        private val newReminders = mutableListOf<ReminderInstance>()
        private val changedReminders = mutableListOf<ReminderInstance>()
        private val changedAlarms = mutableListOf<DesiredAlarm>()

        suspend fun task(
            taskId: UUID,
            previous: ImportedEntry?,
            entry: ImportedEntry?,
            enabledScripts: Set<String>,
        ) {
            val history = state.occurrences(taskId)
            val cursor = state.recurrence(taskId)
            val active = entry?.takeIf { it.canHaveOccurrence() }
            val schedule = active?.schedule
            val selected = when {
                active == null -> null
                schedule != null && cursor?.importedSchedule == schedule &&
                    (previous == null || previous.schedule == schedule) ->
                    history.find { it.id == cursor.currentOccurrenceId }
                else -> history.find { it.originalScheduledLocal == schedule?.localTime }
            }
            val desired = if (active == null) null else when (selected?.status) {
                OccurrenceStatus.Completed -> selected
                else -> (selected ?: Occurrence(
                    newId(), taskId, active.title, schedule?.localTime, null,
                )).let { occurrence ->
                    occurrence.copy(
                        title = active.title,
                        scheduledAt = occurrence.scheduledAt ?: occurrence.originalScheduledLocal?.let {
                            RecurrenceCalculator.resolve(it, clock.zoneId).scheduledAt
                        },
                        status = OccurrenceStatus.Open,
                    )
                }
            }
            for (old in history) {
                if (old.id != desired?.id) {
                    if (old.status == OccurrenceStatus.Open) changedOccurrences += old.copy(status = OccurrenceStatus.Archived)
                    stopActions(old.id)
                }
            }
            if (desired == null) {
                if (entry != null && entry.schedule == null && cursor != null) clearedCursors += taskId
                return
            }
            if (selected == null) newOccurrences += desired
            else if (selected != desired) changedOccurrences += desired

            if (schedule != null) {
                val nextCursor = RecurrenceCursor(taskId, schedule, desired.id)
                if (nextCursor != cursor) cursors += nextCursor
            } else if (cursor != null) {
                clearedCursors += taskId
            }

            if (desired.status != OccurrenceStatus.Open || active == null) {
                stopActions(desired.id)
                return
            }
            scheduleActions(active, desired) { it in enabledScripts }
        }

        suspend fun complete(
            occurrence: Occurrence,
            entry: ImportedEntry?,
            isScriptEnabled: suspend (String) -> Boolean,
        ) {
            changedOccurrences += occurrence.copy(status = OccurrenceStatus.Completed, completedAt = clock.instant)
            stopActions(occurrence.id)
            if (occurrence.status != OccurrenceStatus.Open || entry?.canHaveOccurrence() != true) return
            val cursor = state.recurrence(occurrence.taskId) ?: return
            val schedule = cursor.importedSchedule
            if (cursor.currentOccurrenceId != occurrence.id || schedule != entry.schedule || schedule.repeater == null) {
                return
            }
            val history = state.occurrences(occurrence.taskId).associateBy { it.originalScheduledLocal }
            var previous = checkNotNull(occurrence.originalScheduledLocal)
            var anchor = clock.instant
            // Each collision consumes one distinct completed key. Bound the search by the ledger.
            repeat(history.size + 1) {
                val next = try {
                    RecurrenceCalculator.next(schedule, previous, anchor, clock.zoneId)
                } catch (_: DateTimeException) {
                    null // The next date exceeds the supported calendar.
                } ?: return
                if (next.scheduledAt > Instant.ofEpochMilli(Long.MAX_VALUE)) return
                val existing = history[next.localTime]
                if (existing?.status != OccurrenceStatus.Completed && next.localTime != occurrence.originalScheduledLocal) {
                    val successor = Occurrence(
                        existing?.id ?: newId(), occurrence.taskId, entry.title, next.localTime,
                        existing?.scheduledAt ?: next.scheduledAt,
                    )
                    if (existing == null) newOccurrences += successor else changedOccurrences += successor
                    cursors += cursor.copy(currentOccurrenceId = successor.id)
                    scheduleActions(entry, successor, isScriptEnabled)
                    return
                }
                previous = next.localTime
                anchor = maxOf(anchor, next.scheduledAt)
            }
        }

        private suspend fun scheduleActions(
            entry: ImportedEntry,
            desired: Occurrence,
            isScriptEnabled: suspend (String) -> Boolean,
        ) {
            if (entry.requestsReminder && desired.scheduledAt != null) {
                reconcileReminder(entry, desired, desired.scheduledAt)
            } else {
                cancelReminder(desired.id)
            }
            val runScript = desired.scheduledAt != null && entry.requestsScript &&
                state.scheduledInvocation(desired.id) == null &&
                isScriptEnabled(checkNotNull(entry.scriptFilename))
            alarm(AlarmKind.Script, desired.id, desired.scheduledAt.takeIf { runScript })
        }

        private fun ImportedEntry.canHaveOccurrence(): Boolean =
            enabled && todo != TodoState.Done && (schedule != null || scriptFilename != null ||
                (todo == TodoState.Todo && rawProperties.keys.any { it.startsWith("MILLSTONE_", ignoreCase = true) }))

        private suspend fun reconcileReminder(entry: ImportedEntry, occurrence: Occurrence, dueAt: Instant) {
            val existing = state.reminderForOccurrence(occurrence.id)
            val desired = when (existing?.status) {
                null -> ReminderInstance(newId(), occurrence.id, entry.title, dueAt, options = entry.reminder)
                ReminderStatus.Cancelled -> existing.copy(
                    title = entry.title, originalDueAt = dueAt, dueAt = dueAt, options = entry.reminder,
                    status = ReminderStatus.Scheduled, attempt = Math.incrementExact(existing.attempt),
                    triggeredAt = null, presentedAt = null, timeoutAt = null, resolvedAt = null,
                )
                ReminderStatus.Scheduled, ReminderStatus.Queued ->
                    existing.copy(title = entry.title, options = entry.reminder)
                else -> existing
            }
            if (existing == null) newReminders += desired
            else if (desired != existing) changedReminders += desired
            alarm(AlarmKind.Reminder, desired.id, desired.dueAt.takeIf { desired.status == ReminderStatus.Scheduled })
            alarm(AlarmKind.ReminderTimeout, desired.id, desired.timeoutAt.takeIf {
                desired.status == ReminderStatus.Presented
            })
        }

        private suspend fun stopActions(occurrenceId: UUID) {
            cancelReminder(occurrenceId)
            alarm(AlarmKind.Script, occurrenceId, null)
        }

        private suspend fun cancelReminder(occurrenceId: UUID) {
            val reminder = state.reminderForOccurrence(occurrenceId) ?: return
            if (reminder.status in PENDING_REMINDERS) {
                changedReminders += reminder.copy(status = ReminderStatus.Cancelled, resolvedAt = clock.instant)
            }
            alarm(AlarmKind.Reminder, reminder.id, null)
            alarm(AlarmKind.ReminderTimeout, reminder.id, null)
        }

        private fun alarm(kind: AlarmKind, target: UUID, dueAt: Instant?) {
            val current = alarmsByTarget[kind to target]
            if (current == null && dueAt != null) {
                changedAlarms += DesiredAlarm(newId(), kind, target, dueAt, 1)
            } else if (current != null && current.dueAt != dueAt) {
                changedAlarms += current.copy(dueAt = dueAt, generation = Math.incrementExact(current.generation))
            }
        }

        fun finish(subscriptions: List<SubscriptionReplacement>) = RuntimeUpdate(
            occurrences = RowEdits(newOccurrences, changedOccurrences),
            cursors = cursors,
            clearCursors = clearedCursors,
            reminders = RowEdits(newReminders, changedReminders),
            alarms = changedAlarms,
            subscriptions = subscriptions,
        )
    }

    private companion object {
        val PENDING_REMINDERS = setOf(ReminderStatus.Scheduled, ReminderStatus.Queued, ReminderStatus.Presented)
    }
}
