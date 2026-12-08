package com.minimumviablegrind.millstone.events

import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.DndMode
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.NetworkKind
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.ScriptFailure
import com.minimumviablegrind.millstone.domain.TaskEventSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object EventJson {
    const val SCHEMA_VERSION = 1

    fun payload(event: NewEvent): JsonObject = buildJsonObject {
        when (val payload = event.payload) {
            is EventPayload.Task -> {
                put("title", payload.title)
                put("source", when (payload.source) {
                    TaskEventSource.User -> "user"
                    TaskEventSource.Reminder -> "reminder"
                    TaskEventSource.TaskSwitch -> "task_switch"
                })
                put("recorded_at", event.timestamp.toString())
            }
            is EventPayload.Reminder -> {
                put("original_scheduled_at", payload.originalScheduledAt.toString())
                put("effective_due_at", payload.effectiveDueAt.toString())
                put("recorded_at", event.timestamp.toString())
                put("attempt", payload.attempt)
                payload.snoozedUntil?.let { put("snoozed_until", it.toString()) }
            }
            is EventPayload.Sync -> {
                put("trigger", payload.run.trigger.name.lowercase())
                put("status", payload.run.status.name.lowercase())
                put("source_count", payload.run.sourceCount)
                put("entry_count", payload.run.entryCount)
                put("script_count", payload.run.scriptCount)
                put("error_count", payload.run.errorCount)
                payload.failureCode?.let { put("failure_code", it) }
            }
            is EventPayload.Script -> payload.failure?.let {
                val code = when (it) {
                    ScriptFailure.ResourceLimit -> "resource_limit"
                    ScriptFailure.InvalidReturn -> "invalid_return"
                    else -> it.name.lowercase()
                }
                put("failure_code", code)
            }
            is EventPayload.DndChanged -> {
                put("mode", if (payload.mode == DndMode.TotalSilence) "total_silence" else payload.mode.name.lowercase())
                if (payload.mode != DndMode.Unknown) put("enabled", payload.mode != DndMode.Off)
            }
            is EventPayload.ChargingChanged -> {
                put("charging", payload.charging)
                put("plugged", payload.plugged)
            }
            is EventPayload.NetworkChanged -> {
                put("network", payload.network.name.lowercase())
                put("available", payload.network != NetworkKind.Offline)
            }
            EventPayload.AppStarted, EventPayload.ScreenUnlocked -> Unit
        }
    }

    fun line(record: RecordedEvent): String = envelope(record).toString() + "\n"

    fun envelope(record: RecordedEvent): JsonObject = buildJsonObject {
        val event = record.event
        val correlation = event.correlation
        put("schema_version", event.schemaVersion)
        put("event_id", event.id.toString())
        put("event", event.type.wireName)
        put("timestamp", event.timestamp.toString())
        put("device_id", record.deviceId.toString())
        correlation.taskId?.let { put("task_id", it.toString()) }
        correlation.occurrenceId?.let { put("occurrence_id", it.toString()) }
        correlation.sessionId?.let { put("session_id", it.toString()) }
        put("data", buildJsonObject {
            event.data.forEach { (key, value) -> put(key, value) }
            correlation.reminderId?.let { put("reminder_id", it.toString()) }
            correlation.importId?.let { put("import_id", it.toString()) }
            correlation.invocationId?.let { put("invocation_id", it.toString()) }
            correlation.scriptFilename?.let { put("script_filename", it) }
            correlation.originEventId?.let { put("origin_event_id", it.toString()) }
            if (correlation.causalDepth != 0) put("causal_depth", correlation.causalDepth)
        })
    }
}
