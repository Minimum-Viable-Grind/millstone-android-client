package com.minimumviablegrind.millstone.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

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
    val type: EventType,
    val timestamp: Instant,
    val exportDate: LocalDate,
    val correlation: EventCorrelation = EventCorrelation(),
    val payloadJson: String = "{}",
    val schemaVersion: Int = 1,
) {
    init {
        require(schemaVersion > 0)
    }

    companion object {
        fun capture(
            id: UUID,
            type: EventType,
            clock: ClockReading,
            correlation: EventCorrelation = EventCorrelation(),
            payloadJson: String = "{}",
        ): NewEvent = NewEvent(id, type, clock.instant, clock.localDate, correlation, payloadJson)
    }
}

internal data class RecordedEvent(val sequence: Long, val deviceId: UUID, val event: NewEvent)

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
}

internal data class SettingsPreferences(
    val storageTreeUri: String? = null,
    val automationEnabled: Boolean = true,
    val export: ExportPreferences = ExportPreferences(),
) {
    val canRunAutomation: Boolean get() = automationEnabled && storageTreeUri != null
}

internal data class AppSettings(val deviceId: UUID, val preferences: SettingsPreferences = SettingsPreferences())
