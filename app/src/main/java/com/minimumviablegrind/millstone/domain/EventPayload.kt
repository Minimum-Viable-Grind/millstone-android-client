package com.minimumviablegrind.millstone.domain

import java.time.Instant

internal enum class TaskEventSource { User, Reminder, TaskSwitch }
internal enum class ScriptFailure { Runtime, Interrupted, ResourceLimit, InvalidReturn, Unavailable }
internal enum class DndMode { Off, Priority, Alarms, TotalSilence, Unknown }
internal enum class NetworkKind { Offline, Wifi, Cellular, Ethernet, Other }

internal sealed interface EventPayload {
    val type: EventType

    data class Task(override val type: EventType, val title: String, val source: TaskEventSource) : EventPayload {
        init {
            require(type.category == EventCategory.Task)
        }
    }

    data class Reminder(
        override val type: EventType,
        val originalScheduledAt: Instant,
        val effectiveDueAt: Instant,
        val attempt: Int,
        val snoozedUntil: Instant? = null,
    ) : EventPayload {
        init {
            require(type.category == EventCategory.Reminder && attempt > 0)
            require((type == EventType.ReminderSnoozed) == (snoozedUntil != null))
        }
    }

    data class Sync(val run: ImportRun, val failureCode: String? = null) : EventPayload {
        override val type: EventType get() = when (run.status) {
            ImportStatus.Running -> EventType.SyncStarted
            ImportStatus.Completed, ImportStatus.Partial -> EventType.SyncCompleted
            ImportStatus.Failed -> EventType.SyncFailed
        }
    }

    data object AppStarted : EventPayload {
        override val type = EventType.AppStarted
    }

    data class Script(override val type: EventType, val failure: ScriptFailure? = null) : EventPayload {
        init {
            require(type.category == EventCategory.Script)
            require((type == EventType.ScriptFailed) == (failure != null))
        }
    }

    data class DndChanged(val mode: DndMode) : EventPayload {
        override val type = EventType.DeviceDndChanged
    }

    data class ChargingChanged(val charging: Boolean, val plugged: Boolean) : EventPayload {
        override val type = EventType.DeviceChargingChanged
    }

    data object ScreenUnlocked : EventPayload {
        override val type = EventType.DeviceScreenUnlocked
    }

    data class NetworkChanged(val network: NetworkKind) : EventPayload {
        override val type = EventType.DeviceNetworkChanged
    }
}
