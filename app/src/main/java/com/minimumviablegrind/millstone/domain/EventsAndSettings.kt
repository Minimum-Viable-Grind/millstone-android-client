package com.minimumviablegrind.millstone.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.json.JsonObject

internal enum class EventCategory { Task, Reminder, Script, Sync, App, Device }

internal enum class EventType(val wireName: String, val category: EventCategory) {
    TaskStarted("task.started", EventCategory.Task),
    TaskPaused("task.paused", EventCategory.Task),
    TaskResumed("task.resumed", EventCategory.Task),
    TaskStopped("task.stopped", EventCategory.Task),
    TaskCompleted("task.completed", EventCategory.Task),
    ReminderTriggered("reminder.triggered", EventCategory.Reminder),
    ReminderAcknowledged("reminder.acknowledged", EventCategory.Reminder),
    ReminderDismissed("reminder.dismissed", EventCategory.Reminder),
    ReminderSnoozed("reminder.snoozed", EventCategory.Reminder),
    ReminderMissed("reminder.missed", EventCategory.Reminder),
    ScriptStarted("script.started", EventCategory.Script),
    ScriptCompleted("script.completed", EventCategory.Script),
    ScriptFailed("script.failed", EventCategory.Script),
    SyncStarted("sync.started", EventCategory.Sync),
    SyncCompleted("sync.completed", EventCategory.Sync),
    SyncFailed("sync.failed", EventCategory.Sync),
    AppStarted("app.started", EventCategory.App),
    DeviceDndChanged("device.dnd.changed", EventCategory.Device),
    DeviceChargingChanged("device.charging.changed", EventCategory.Device),
    DeviceScreenUnlocked("device.screen.unlocked", EventCategory.Device),
    DeviceNetworkChanged("device.network.changed", EventCategory.Device),
}

internal data class EventCorrelation(
    val taskId: UUID? = null,
    val occurrenceId: UUID? = null,
    val sessionId: UUID? = null,
    val reminderId: UUID? = null,
    val importId: UUID? = null,
    val invocationId: UUID? = null,
    val scriptFilename: String? = null,
    val originEventId: UUID? = null,
    val causalDepth: Int = 0,
) {
    init {
        require(causalDepth >= 0)
    }
}

internal data class NewEvent(
    val id: UUID,
    val timestamp: Instant,
    val exportDate: LocalDate,
    val correlation: EventCorrelation,
    val payload: EventPayload,
) {
    val type: EventType get() = payload.type

    init {
        when (type.category) {
            EventCategory.Task -> {
                require(correlation.taskId != null && correlation.occurrenceId != null)
                require(type == EventType.TaskCompleted || correlation.sessionId != null)
            }
            EventCategory.Reminder -> require(correlation.reminderId != null)
            EventCategory.Sync -> require(correlation.importId != null)
            EventCategory.Script -> require(correlation.invocationId != null && !correlation.scriptFilename.isNullOrBlank())
            EventCategory.App, EventCategory.Device -> Unit
        }
    }

    companion object {
        fun capture(
            id: UUID,
            payload: EventPayload,
            clock: ClockReading,
            correlation: EventCorrelation = EventCorrelation(),
        ): NewEvent = NewEvent(id, clock.instant, clock.localDate, correlation, payload)
    }
}

internal data class EventEnvelope(
    val id: UUID,
    val type: EventType,
    val timestamp: Instant,
    val exportDate: LocalDate,
    val correlation: EventCorrelation,
    val data: JsonObject,
    val schemaVersion: Int,
)

internal data class RecordedEvent(val sequence: Long, val deviceId: UUID, val event: EventEnvelope)

internal data class ExportCheckpoint(
    val date: LocalDate,
    val scannedThroughSequence: Long,
    val updatedAt: Instant,
    val lastFailure: String? = null,
) {
    init {
        require(scannedThroughSequence >= 0)
    }
}

internal data class ExportPreferences(
    val task: Boolean = true,
    val reminder: Boolean = true,
    val script: Boolean = true,
    val sync: Boolean = true,
    val app: Boolean = true,
    val device: Boolean = true,
) {
    fun isEnabled(category: EventCategory): Boolean = when (category) {
        EventCategory.Task -> task
        EventCategory.Reminder -> reminder
        EventCategory.Script -> script
        EventCategory.Sync -> sync
        EventCategory.App -> app
        EventCategory.Device -> device
    }

    fun withEnabled(category: EventCategory, enabled: Boolean): ExportPreferences = when (category) {
        EventCategory.Task -> copy(task = enabled)
        EventCategory.Reminder -> copy(reminder = enabled)
        EventCategory.Script -> copy(script = enabled)
        EventCategory.Sync -> copy(sync = enabled)
        EventCategory.App -> copy(app = enabled)
        EventCategory.Device -> copy(device = enabled)
    }
}

internal data class SettingsPreferences(
    val storageTreeUri: String? = null,
    val automationEnabled: Boolean = true,
    val export: ExportPreferences = ExportPreferences(),
) {
    val canRunAutomation: Boolean get() = automationEnabled && storageTreeUri != null
}

internal data class AppSettings(val deviceId: UUID, val preferences: SettingsPreferences = SettingsPreferences())
