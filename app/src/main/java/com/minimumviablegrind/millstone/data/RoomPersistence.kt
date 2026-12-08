package com.minimumviablegrind.millstone.data

import androidx.room.withTransaction
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.AppSettings
import com.minimumviablegrind.millstone.domain.CommittedSnapshot
import com.minimumviablegrind.millstone.domain.EventCategory
import com.minimumviablegrind.millstone.domain.EventRepository
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ExportCheckpoint
import com.minimumviablegrind.millstone.domain.ExportLedger
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportRepository
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.domain.ImportedSnapshot
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeReader
import com.minimumviablegrind.millstone.domain.RuntimeRepository
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.ScriptStorageRepository
import com.minimumviablegrind.millstone.domain.SettingsPreferences
import com.minimumviablegrind.millstone.domain.SettingsRepository
import com.minimumviablegrind.millstone.domain.TaskSession
import com.minimumviablegrind.millstone.task.AgendaEntry
import com.minimumviablegrind.millstone.task.SessionDetails
import com.minimumviablegrind.millstone.task.TaskBoard
import com.minimumviablegrind.millstone.task.TaskHistory
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

internal class RoomPersistence(
    private val database: MillstoneDatabase,
    private val newDeviceId: () -> UUID = UUID::randomUUID,
    private val reader: RuntimeReader = RoomRuntimeReader(database.runtime()),
) : SettingsRepository, ImportRepository, RuntimeRepository, EventRepository, ExportLedger, ScriptStorageRepository,
    RuntimeReader by reader {
    private val imports = database.imports()
    private val runtime = database.runtime()
    private val ledger = database.ledger()

    override suspend fun settings(): AppSettings = database.withTransaction { getOrCreateSettings() }

    override fun observeSettings() = ledger.observeSettings()
        .filterNotNull()
        .map(SettingsRow::toDomain)
        .onStart { settings() }

    override suspend fun updateSettings(transform: (SettingsPreferences) -> SettingsPreferences): AppSettings =
        database.withTransaction {
            val current = getOrCreateSettings()
            current.copy(preferences = transform(current.preferences)).also {
                ledger.putSettings(SettingsRow.from(it))
            }
        }

    private suspend fun getOrCreateSettings(): AppSettings =
        ledger.settings()?.toDomain() ?: AppSettings(newDeviceId()).also {
            ledger.putSettings(SettingsRow.from(it))
        }

    override suspend fun snapshot(): ImportedSnapshot = database.withTransaction { readSnapshot() }

    suspend fun taskDefinition(id: UUID) = imports.entry(id)?.value

    suspend fun canScheduleScript(filename: String): Boolean =
        settings().preferences.canRunAutomation && imports.hasScriptAsset(filename) && isScriptEnabled(filename)

    fun observeTasks() = database.invalidationTracker.createFlow(
        "imported_entries", "occurrences", "recurrence_cursors", "task_sessions", "session_intervals",
    ).map {
        database.withTransaction {
            val occurrences = runtime.agendaOccurrences().map(OccurrenceRow::value).groupBy { it.taskId }
            val agenda = imports.entries().map(ImportedEntryRow::value).mapNotNull { entry ->
                val current = occurrences[entry.taskId]?.firstOrNull {
                    (it.originalScheduledLocal == null) == (entry.schedule == null)
                }?.takeUnless { it.status == OccurrenceStatus.Archived }
                if (entry.schedule == null && current == null) null else AgendaEntry(entry, current)
            }.sortedWith(compareBy(nullsLast()) { it.occurrence?.originalScheduledLocal ?: it.definition.schedule?.localTime })
            TaskBoard(agenda, reader.liveSessions().map { sessionDetails(it) })
        }
    }

    fun observeTaskHistory(limit: Int, category: EventCategory? = null) = database.invalidationTracker.createFlow(
        "task_sessions", "session_intervals", "occurrences", "event_ledger",
    ).map {
        database.withTransaction {
            val sessions = runtime.recentFinishedSessions(limit + 1)
            val events = if (category == null) ledger.recentEvents(limit + 1) else {
                ledger.recentEventsOfTypes(EventType.entries.filter { it.category == category }, limit + 1)
            }
            TaskHistory(
                sessions.take(limit).map { sessionDetails(it.value) },
                events.take(limit).map(EventRow::toDomain),
                sessions.size > limit || events.size > limit,
            )
        }
    }

    private suspend fun sessionDetails(session: TaskSession) = SessionDetails(
        session, reader.intervals(session.id), checkNotNull(reader.occurrence(session.occurrenceId)),
    )

    private suspend fun readSnapshot() = ImportedSnapshot(
        imports.sources().map(ImportedSourceRow::value),
        imports.entries().map(ImportedEntryRow::value),
        imports.scripts().map(ImportedScriptRow::value),
    )

    override suspend fun latestImport() = imports.latestRun()?.value
    override suspend fun committedSnapshot() = database.withTransaction {
        CommittedSnapshot(imports.latestSuccessfulRun()?.value, readSnapshot())
    }
    override fun observeLatestImport() = imports.observeLatestRun().map { it?.value }
    override suspend fun runningImports() = imports.runningRuns().map(ImportRunRow::value)
    override suspend fun importRun(id: UUID) = imports.run(id)?.value
    override suspend fun diagnostics(id: UUID) = imports.diagnostics(id).map(ImportDiagnosticRow::value)

    override suspend fun beginImport(run: ImportRun, event: NewEvent): RecordedEvent =
        database.withTransaction {
            require(run.status == ImportStatus.Running)
            requireImportEvent(event, run.id, EventType.SyncStarted)
            imports.insertRun(ImportRunRow(run))
            writeEvent(event)
        }

    override suspend fun replaceSnapshot(
        run: ImportRun,
        snapshot: ImportedSnapshot,
        diagnostics: List<ImportDiagnostic>,
        event: NewEvent,
        reconcile: suspend RuntimeReader.(ImportedSnapshot) -> RuntimeUpdate,
    ): List<RecordedEvent> = database.withTransaction {
        require(run.status == ImportStatus.Completed || run.status == ImportStatus.Partial)
        requireImportEvent(event, run.id, EventType.SyncCompleted)
        requireRunningImport(run)
        val changes = reader.reconcile(readSnapshot())
        imports.deleteSources()
        imports.deleteScripts()
        imports.insertSources(snapshot.sources.map(::ImportedSourceRow))
        imports.insertEntries(snapshot.entries.map(::ImportedEntryRow))
        imports.insertScripts(snapshot.scripts.map(::ImportedScriptRow))
        val recorded = applyUpdate(changes)
        finishImport(run, diagnostics)
        recorded + writeEvent(event)
    }

    override suspend fun failImport(
        run: ImportRun,
        diagnostics: List<ImportDiagnostic>,
        event: NewEvent,
    ): RecordedEvent = database.withTransaction {
        require(run.status == ImportStatus.Failed)
        requireImportEvent(event, run.id, EventType.SyncFailed)
        requireRunningImport(run)
        finishImport(run, diagnostics)
        writeEvent(event)
    }

    private fun requireImportEvent(event: NewEvent, id: UUID, type: EventType) {
        require(event.type == type && event.correlation.importId == id)
    }

    private suspend fun requireRunningImport(run: ImportRun) {
        val existing = imports.run(run.id)?.value
        check(existing?.status == ImportStatus.Running && existing.trigger == run.trigger &&
            existing.startedAt.toEpochMilli() == run.startedAt.toEpochMilli() &&
            existing.sourceTreeUri == run.sourceTreeUri) {
            "Import must be running with matching identity before it can finish"
        }
    }

    private suspend fun finishImport(run: ImportRun, diagnostics: List<ImportDiagnostic>) {
        check(imports.updateRun(ImportRunRow(run)) == 1)
        imports.insertDiagnostics(diagnostics.mapIndexed { position, value ->
            ImportDiagnosticRow(run.id, position, value)
        })
    }

    override suspend fun commit(plan: suspend RuntimeReader.() -> RuntimeUpdate): List<RecordedEvent> =
        database.withTransaction { applyUpdate(reader.plan()) }

    private suspend fun applyUpdate(changes: RuntimeUpdate): List<RecordedEvent> {
        changes.occurrences.update.forEach { occurrence ->
            val previous = runtime.occurrence(occurrence.id)?.value
            check(previous?.taskId == occurrence.taskId && previous.identityStamp == occurrence.identityStamp) {
                "Occurrence task and original schedule are immutable"
            }
            check(previous.status != OccurrenceStatus.Completed || previous == occurrence) {
                "Completed occurrences are immutable"
            }
        }
        applyEdits(changes.occurrences, { OccurrenceRow(it) }, runtime::updateOccurrences, runtime::insertOccurrences)
        if (changes.clearCursors.isNotEmpty()) runtime.deleteCursors(changes.clearCursors)
        changes.cursors.forEach { cursor ->
            check(runtime.occurrence(cursor.currentOccurrenceId)?.value?.taskId == cursor.taskId)
        }
        runtime.upsertCursors(changes.cursors.map(::RecurrenceCursorRow))
        applyEdits(changes.reminders, ::ReminderRow, runtime::updateReminders, runtime::insertReminders)
        changes.alarms.forEach { alarm ->
            val hasTarget = when (alarm.kind) {
                AlarmKind.Script -> runtime.occurrence(alarm.targetId) != null
                AlarmKind.Reminder, AlarmKind.ReminderTimeout -> runtime.reminder(alarm.targetId) != null
            }
            check(hasTarget) { "Desired alarm target does not exist" }
            runtime.alarm(alarm.id)?.value?.let { previous ->
                check(alarm.kind == previous.kind && alarm.targetId == previous.targetId) {
                    "Desired alarm target is immutable"
                }
                check(alarm.generation > previous.generation ||
                    (alarm.generation == previous.generation && alarm.dueAt == previous.dueAt)) {
                    "Desired alarm generation must advance when changing the schedule"
                }
            }
            runtime.upsertAlarm(DesiredAlarmRow(alarm))
        }
        (changes.sessions.create + changes.sessions.update).forEach { session ->
            check(runtime.occurrence(session.occurrenceId)?.value?.taskId == session.taskId)
        }
        applyEdits(changes.sessions, { SessionRow(it) }, runtime::updateSessions, runtime::insertSessions)
        applyEdits(changes.intervals, { IntervalRow(it) }, runtime::updateIntervals, runtime::insertIntervals)
        applyEdits(changes.invocations, { InvocationRow(it) }, runtime::updateInvocations, runtime::insertInvocations)
        changes.subscriptions.forEach { replacement ->
            runtime.deleteSubscriptions(replacement.scriptFilename)
            runtime.insertSubscriptions(replacement.subscriptions.map(::SubscriptionRow))
        }
        return changes.events.map { writeEvent(it) }
    }

    private suspend fun <Model, Row> applyEdits(
        edits: RowEdits<Model>,
        toRow: (Model) -> Row,
        update: suspend (List<Row>) -> Int,
        insert: suspend (List<Row>) -> Unit,
    ) {
        if (edits.update.isNotEmpty()) {
            check(update(edits.update.map(toRow)) == edits.update.size) { "Cannot update a missing row" }
        }
        if (edits.create.isNotEmpty()) insert(edits.create.map(toRow))
    }

    override suspend fun append(event: NewEvent): RecordedEvent =
        database.withTransaction { writeEvent(event) }

    private suspend fun writeEvent(event: NewEvent): RecordedEvent {
        val settings = getOrCreateSettings()
        val row = EventRow.from(event, settings.deviceId, settings.preferences.export.isEnabled(event.type.category))
        return row.copy(sequence = ledger.insertEvent(row)).toDomain()
    }

    override suspend fun eventsAfter(sequence: Long, limit: Int, date: LocalDate?): List<RecordedEvent> {
        require(sequence >= 0 && limit > 0)
        val rows = if (date == null) ledger.eventsAfter(sequence, limit) else {
            ledger.eventsForDateAfter(date, sequence, limit)
        }
        return rows.map(EventRow::toDomain)
    }

    override fun observeCommittedSequence() = ledger.observeCommittedSequence()

    override suspend fun pendingExportDates() = ledger.pendingExportDates()

    override suspend fun exportBatch(date: LocalDate, after: Long, limit: Int) =
        ledger.exportBatch(date, after, limit).map(EventRow::toDomain)

    override suspend fun exportCheckpoint(date: LocalDate) = ledger.exportCheckpoint(date)?.value

    override suspend fun latestSuccessfulExport() = ledger.latestSuccessfulExport()?.value

    override suspend fun saveExportCheckpoint(checkpoint: ExportCheckpoint) {
        database.withTransaction {
            val previous = exportCheckpoint(checkpoint.date)?.scannedThroughSequence ?: 0
            require(checkpoint.scannedThroughSequence >= previous) { "Export checkpoint cannot move backwards" }
            require(checkpoint.scannedThroughSequence == previous ||
                ledger.hasEvent(checkpoint.date, checkpoint.scannedThroughSequence)) {
                "Export progress must refer to a recorded event for the same date"
            }
            ledger.upsertCheckpoint(ExportCheckpointRow(checkpoint))
        }
    }

    override suspend fun isScriptEnabled(filename: String) = ledger.scriptEnabled(filename) ?: true
    override suspend fun setScriptEnabled(filename: String, enabled: Boolean) =
        ledger.putScriptPreference(ScriptPreferenceRow(filename, enabled))

    override suspend fun scriptValue(filename: String, key: String) = ledger.scriptValue(filename, key)
    override suspend fun setScriptValue(filename: String, key: String, json: String?) {
        if (json == null) ledger.deleteScriptValue(filename, key)
        else ledger.putScriptValue(ScriptValueRow(filename, key, json))
    }
}
