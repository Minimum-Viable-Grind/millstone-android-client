package com.minimumviablegrind.millstone.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID

internal enum class OccurrenceStatus { Open, Completed, Archived }

internal data class Occurrence(
    val id: UUID,
    val taskId: UUID,
    val title: String,
    val originalScheduledLocal: LocalDateTime?,
    val scheduledAt: Instant?,
    val status: OccurrenceStatus = OccurrenceStatus.Open,
    val completedAt: Instant? = null,
) {
    val identityStamp: String get() = originalScheduledLocal?.toString().orEmpty()

    init {
        require((status == OccurrenceStatus.Completed) == (completedAt != null))
        require(originalScheduledLocal != null || scheduledAt == null)
    }
}

internal data class RecurrenceCursor(
    val taskId: UUID,
    val importedSchedule: OrgSchedule,
    val currentOccurrenceId: UUID,
)

internal enum class ReminderStatus { Scheduled, Queued, Presented, Acknowledged, Dismissed, Missed, Cancelled }

internal data class ReminderInstance(
    val id: UUID,
    val occurrenceId: UUID?,
    val title: String,
    val originalDueAt: Instant,
    val dueAt: Instant = originalDueAt,
    val options: ReminderOptions = ReminderOptions(),
    val status: ReminderStatus = ReminderStatus.Scheduled,
    val attempt: Int = 1,
    val triggeredAt: Instant? = null,
    val presentedAt: Instant? = null,
    val timeoutAt: Instant? = null,
    val resolvedAt: Instant? = null,
    val scriptFilename: String? = null,
    val originEventId: UUID? = null,
    val causalDepth: Int? = null,
) {
    init {
        require(attempt > 0)
        require((originEventId == null) == (causalDepth == null))
        require(causalDepth == null || causalDepth > 0)
        require(timeoutAt == null || presentedAt != null)
        require(status != ReminderStatus.Presented || presentedAt != null)
        val terminal = when (status) {
            ReminderStatus.Acknowledged, ReminderStatus.Dismissed,
            ReminderStatus.Missed, ReminderStatus.Cancelled -> true
            else -> false
        }
        require(terminal == (resolvedAt != null))
    }
}

internal enum class AlarmKind { Reminder, ReminderTimeout, Script }

internal data class DesiredAlarm(
    val id: UUID,
    val kind: AlarmKind,
    val targetId: UUID,
    val dueAt: Instant?,
    val generation: Long,
    val appliedGeneration: Long? = null,
) {
    init {
        require(generation > 0)
        require(appliedGeneration == null || appliedGeneration in 1..generation)
    }
}

internal enum class SessionStatus { Running, Paused, Stopped, Completed }

internal data class TaskSession(
    val id: UUID,
    val occurrenceId: UUID,
    val taskId: UUID,
    val title: String,
    val expectedDuration: Duration?,
    val startedAt: Instant,
    val status: SessionStatus = SessionStatus.Running,
    val endedAt: Instant? = null,
) {
    init {
        require((status == SessionStatus.Stopped || status == SessionStatus.Completed) == (endedAt != null))
    }
}

internal data class SessionInterval(
    val id: UUID,
    val sessionId: UUID,
    val startedAt: Instant,
    val startElapsedRealtimeMillis: Long,
    val startBootCount: Int?,
    val endedAt: Instant? = null,
    val elapsedMillis: Long? = null,
    val estimated: Boolean = false,
) {
    init {
        require(startElapsedRealtimeMillis >= 0)
        require(startBootCount == null || startBootCount >= 0)
        require((endedAt == null) == (elapsedMillis == null))
        require(elapsedMillis == null || elapsedMillis >= 0)
        require(!estimated || elapsedMillis != null)
    }
}

internal enum class InvocationKind { Scheduled, Unscheduled, Callback, Registration }
internal enum class InvocationStatus { Running, Completed, Failed, Interrupted }

internal data class ScriptInvocation(
    val id: UUID,
    val scriptFilename: String,
    val scriptFingerprint: String,
    val kind: InvocationKind,
    val taskId: UUID?,
    val occurrenceId: UUID?,
    val entryFingerprint: String?,
    val triggeringEventId: UUID?,
    val startedAt: Instant,
    val status: InvocationStatus = InvocationStatus.Running,
    val finishedAt: Instant? = null,
    val failure: String? = null,
    val causalDepth: Int? = null,
) {
    init {
        require((status == InvocationStatus.Running) == (finishedAt == null))
        require(causalDepth == null || (causalDepth > 0 && triggeringEventId != null))
        when (kind) {
            InvocationKind.Scheduled -> require(taskId != null && occurrenceId != null)
            InvocationKind.Unscheduled -> require(taskId != null && entryFingerprint != null)
            InvocationKind.Callback -> require(triggeringEventId != null)
            InvocationKind.Registration -> Unit
        }
    }
}

internal data class ScriptSubscription(
    val scriptFilename: String,
    val scriptFingerprint: String,
    val eventType: EventType,
)
