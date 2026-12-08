package com.minimumviablegrind.millstone.domain

import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

internal interface SettingsRepository {
    suspend fun settings(): AppSettings
    fun observeSettings(): Flow<AppSettings>
    suspend fun updateSettings(transform: (SettingsPreferences) -> SettingsPreferences): AppSettings
}

internal interface ImportRepository {
    suspend fun snapshot(): ImportedSnapshot
    suspend fun latestImport(): ImportRun?
    suspend fun committedSnapshot(): CommittedSnapshot
    fun observeLatestImport(): Flow<ImportRun?>
    suspend fun runningImports(): List<ImportRun>
    suspend fun importRun(id: UUID): ImportRun?
    suspend fun diagnostics(id: UUID): List<ImportDiagnostic>
    suspend fun beginImport(run: ImportRun, event: NewEvent): RecordedEvent
    suspend fun replaceSnapshot(
        run: ImportRun,
        snapshot: ImportedSnapshot,
        diagnostics: List<ImportDiagnostic>,
        event: NewEvent,
        reconcile: suspend RuntimeReader.(previous: ImportedSnapshot) -> RuntimeUpdate = { RuntimeUpdate() },
    ): List<RecordedEvent>

    suspend fun failImport(run: ImportRun, diagnostics: List<ImportDiagnostic>, event: NewEvent): RecordedEvent
}

internal data class CommittedSnapshot(val run: ImportRun?, val definitions: ImportedSnapshot)

internal interface RuntimeReader {
    suspend fun occurrence(id: UUID): Occurrence?
    suspend fun occurrences(taskId: UUID): List<Occurrence>
    suspend fun recurrence(taskId: UUID): RecurrenceCursor?
    suspend fun reminder(id: UUID): ReminderInstance?
    suspend fun reminderForOccurrence(occurrenceId: UUID): ReminderInstance?
    suspend fun reminders(status: ReminderStatus): List<ReminderInstance>
    suspend fun desiredAlarm(id: UUID): DesiredAlarm?
    suspend fun desiredAlarms(): List<DesiredAlarm>
    suspend fun session(id: UUID): TaskSession?
    suspend fun liveSessions(): List<TaskSession>
    suspend fun sessions(occurrenceId: UUID): List<TaskSession>
    suspend fun intervals(sessionId: UUID): List<SessionInterval>
    suspend fun invocations(scriptFilename: String): List<ScriptInvocation>
    suspend fun scriptInvocation(id: UUID): ScriptInvocation?
    suspend fun latestInvocation(scriptFilename: String): ScriptInvocation?
    suspend fun runningInvocations(): List<ScriptInvocation>
    suspend fun callbackInvocation(scriptFilename: String, eventId: UUID): ScriptInvocation?
    suspend fun scheduledInvocation(occurrenceId: UUID): ScriptInvocation?
    suspend fun unscheduledInvocation(taskId: UUID, entryFingerprint: String, scriptFingerprint: String): ScriptInvocation?
    suspend fun subscriptions(scriptFilename: String): List<ScriptSubscription>
}

internal data class RowEdits<Record>(
    val create: List<Record> = emptyList(),
    val update: List<Record> = emptyList(),
)

internal data class SubscriptionReplacement(
    val scriptFilename: String,
    val subscriptions: List<ScriptSubscription>,
) {
    init {
        require(subscriptions.all { it.scriptFilename == scriptFilename })
    }
}

internal data class RuntimeUpdate(
    val occurrences: RowEdits<Occurrence> = RowEdits(),
    val cursors: List<RecurrenceCursor> = emptyList(),
    val clearCursors: Set<UUID> = emptySet(),
    val reminders: RowEdits<ReminderInstance> = RowEdits(),
    val alarms: List<DesiredAlarm> = emptyList(),
    val sessions: RowEdits<TaskSession> = RowEdits(),
    val intervals: RowEdits<SessionInterval> = RowEdits(),
    val invocations: RowEdits<ScriptInvocation> = RowEdits(),
    val subscriptions: List<SubscriptionReplacement> = emptyList(),
    val events: List<NewEvent> = emptyList(),
)

internal interface RuntimeRepository : RuntimeReader {
    suspend fun commit(plan: suspend RuntimeReader.() -> RuntimeUpdate): List<RecordedEvent>
}

internal interface EventRepository {
    suspend fun append(event: NewEvent): RecordedEvent
    suspend fun eventsAfter(sequence: Long, limit: Int, date: LocalDate? = null): List<RecordedEvent>
    fun observeCommittedSequence(): Flow<Long>
}

internal interface ExportLedger {
    suspend fun pendingExportDates(): List<LocalDate>
    suspend fun exportBatch(date: LocalDate, after: Long, limit: Int): List<RecordedEvent>
    suspend fun exportCheckpoint(date: LocalDate): ExportCheckpoint?
    suspend fun saveExportCheckpoint(checkpoint: ExportCheckpoint)
    suspend fun latestSuccessfulExport(): ExportCheckpoint?
}

internal interface ScriptStorageRepository {
    suspend fun isScriptEnabled(filename: String): Boolean
    suspend fun setScriptEnabled(filename: String, enabled: Boolean)
    suspend fun scriptValue(filename: String, key: String): String?
    suspend fun setScriptValue(filename: String, key: String, json: String?)
}
