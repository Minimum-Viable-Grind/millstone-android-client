package com.minimumviablegrind.millstone.reminder

import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeReader
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import java.time.Instant
import java.util.UUID

internal class ReminderTransitions(private val newId: () -> UUID) {
    suspend fun sweep(reader: RuntimeReader, clock: ClockReading): RuntimeUpdate = with(reader) {
        val edits = Edits(desiredAlarms(), newId)
        val due = reminders(ReminderStatus.Scheduled).filter { it.dueAt <= clock.instant }
        for (reminder in due) {
            if (!isLive(reader, reminder)) {
                edits.cancel(reminder, clock.instant)
                continue
            }
            edits.reminders += reminder.copy(status = ReminderStatus.Queued, triggeredAt = clock.instant)
            edits.alarm(AlarmKind.Reminder, reminder.id, null)
            edits.events += event(reader, EventType.ReminderTriggered, reminder, clock)
        }
        for (reminder in reminders(ReminderStatus.Presented)) {
            if (!isLive(reader, reminder)) {
                edits.cancel(reminder, clock.instant)
            } else if (reminder.timeoutAt?.let { it <= clock.instant } == true) {
                edits.reminders += reminder.copy(status = ReminderStatus.Missed, resolvedAt = clock.instant)
                edits.alarm(AlarmKind.ReminderTimeout, reminder.id, null)
                edits.events += event(reader, EventType.ReminderMissed, reminder, clock)
            }
        }
        for (reminder in reminders(ReminderStatus.Queued)) {
            if (!isLive(reader, reminder)) edits.cancel(reminder, clock.instant)
        }
        edits.result()
    }

    suspend fun visible(
        reader: RuntimeReader,
        expected: ReminderToken,
        shownAt: Instant,
    ): RuntimeUpdate = with(reader) {
        if (reminders(ReminderStatus.Presented).isNotEmpty()) return RuntimeUpdate()
        val next = reminders(ReminderStatus.Queued).minWithOrNull(QUEUE_ORDER)
        if (next == null || next.token != expected || !isLive(reader, next)) return RuntimeUpdate()
        val deadline = next.options.timeout?.let(shownAt::plus)
        val edits = Edits(desiredAlarms(), newId)
        edits.reminders += next.copy(
            status = ReminderStatus.Presented, presentedAt = shownAt, timeoutAt = deadline,
        )
        edits.alarm(AlarmKind.ReminderTimeout, next.id, deadline)
        edits.result()
    }

    suspend fun action(
        reader: RuntimeReader,
        token: ReminderToken,
        request: ReminderAction,
        clock: ClockReading,
    ): RuntimeUpdate = with(reader) {
        val current = reminder(token.id)
        if (current == null || current.token != token || current.status != ReminderStatus.Presented ||
            !isLive(reader, current) || current.timeoutAt?.let { it <= clock.instant } == true
        ) return RuntimeUpdate()
        val edits = Edits(desiredAlarms(), newId)
        val type = when (request) {
            ReminderAction.Acknowledge -> {
                edits.reminders += current.copy(status = ReminderStatus.Acknowledged, resolvedAt = clock.instant)
                EventType.ReminderAcknowledged
            }
            ReminderAction.Dismiss -> {
                if (current.options.acknowledge) return RuntimeUpdate()
                edits.reminders += current.copy(status = ReminderStatus.Dismissed, resolvedAt = clock.instant)
                EventType.ReminderDismissed
            }
            is ReminderAction.Snooze -> {
                if (request.delay !in current.options.snooze) return RuntimeUpdate()
                val due = clock.instant.plus(request.delay)
                edits.reminders += current.copy(
                    status = ReminderStatus.Scheduled, attempt = Math.incrementExact(current.attempt), dueAt = due,
                    triggeredAt = null, presentedAt = null, timeoutAt = null, resolvedAt = null,
                )
                edits.alarm(AlarmKind.Reminder, current.id, due)
                EventType.ReminderSnoozed
            }
        }
        edits.alarm(AlarmKind.ReminderTimeout, current.id, null)
        val snoozedUntil = if (request is ReminderAction.Snooze) clock.instant.plus(request.delay) else null
        edits.events += event(reader, type, current, clock, snoozedUntil)
        edits.result()
    }

    suspend fun validates(reader: RuntimeReader, delivery: AlarmDelivery, now: Instant): DesiredAlarm? {
        val alarm = reader.desiredAlarm(delivery.id) ?: return null
        val due = alarm.dueAt ?: return null
        if (delivery.generation != alarm.generation || due > now) return null
        return when (alarm.kind) {
            AlarmKind.Reminder -> alarm.takeIf {
                reader.reminder(it.targetId)?.let { reminder ->
                    reminder.status == ReminderStatus.Scheduled && reminder.dueAt == due && isLive(reader, reminder)
                } == true
            }
            AlarmKind.ReminderTimeout -> alarm.takeIf {
                reader.reminder(it.targetId)?.let { reminder ->
                    reminder.status == ReminderStatus.Presented && reminder.timeoutAt == due && isLive(reader, reminder)
                } == true
            }
            AlarmKind.Script -> alarm.takeIf { reader.occurrence(it.targetId)?.status == OccurrenceStatus.Open }
        }
    }

    private suspend fun isLive(reader: RuntimeReader, reminder: ReminderInstance): Boolean =
        reminder.occurrenceId == null || reader.occurrence(reminder.occurrenceId)?.status == OccurrenceStatus.Open

    private suspend fun event(
        reader: RuntimeReader,
        type: EventType,
        reminder: ReminderInstance,
        clock: ClockReading,
        snoozedUntil: Instant? = null,
    ): NewEvent {
        val original = reminder.originalDueAt
        val due = reminder.dueAt
        val attempt = reminder.attempt
        val recordedAt = clock.instant
        val nextDelivery = if (snoozedUntil == null) "" else ""","snoozed_until":"$snoozedUntil""""
        val payload = """{"original_scheduled_at":"$original","effective_due_at":"$due","recorded_at":"$recordedAt","attempt":$attempt$nextDelivery}"""
        val task = reminder.occurrenceId?.let { reader.occurrence(it)?.taskId }
        return NewEvent.capture(
            newId(), type, clock,
            EventCorrelation(taskId = task, occurrenceId = reminder.occurrenceId, reminderId = reminder.id),
            payload,
        )
    }

    private class Edits(alarms: List<DesiredAlarm>, private val newId: () -> UUID) {
        private val existing = alarms.associateBy { it.kind to it.targetId }
        private val schedule = mutableListOf<DesiredAlarm>()
        val reminders = mutableListOf<ReminderInstance>()
        val events = mutableListOf<NewEvent>()

        fun cancel(reminder: ReminderInstance, at: Instant) {
            reminders += reminder.copy(status = ReminderStatus.Cancelled, resolvedAt = at)
            alarm(AlarmKind.Reminder, reminder.id, null)
            alarm(AlarmKind.ReminderTimeout, reminder.id, null)
        }

        fun alarm(kind: AlarmKind, target: UUID, due: Instant?) {
            val prior = existing[kind to target]
            if (prior == null && due != null) schedule += DesiredAlarm(newId(), kind, target, due, 1)
            else if (prior != null && prior.dueAt != due) {
                schedule += prior.copy(dueAt = due, generation = Math.incrementExact(prior.generation))
            }
        }

        fun result() = RuntimeUpdate(reminders = RowEdits(update = reminders), alarms = schedule, events = events)
    }

    companion object {
        val QUEUE_ORDER = compareByDescending<ReminderInstance> { it.options.priority }
            .thenBy { it.dueAt }.thenBy { it.id.toString() }
    }
}
