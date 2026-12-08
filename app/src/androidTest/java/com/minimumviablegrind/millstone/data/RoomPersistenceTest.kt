package com.minimumviablegrind.millstone.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.domain.EventCategory
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ExportCheckpoint
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.domain.ImportTrigger
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedScript
import com.minimumviablegrind.millstone.domain.ImportedSnapshot
import com.minimumviablegrind.millstone.domain.ImportedSource
import com.minimumviablegrind.millstone.domain.InvocationKind
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.RecurrenceCursor
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.Repeater
import com.minimumviablegrind.millstone.domain.RepeaterMode
import com.minimumviablegrind.millstone.domain.RepeaterUnit
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.ScriptInvocation
import com.minimumviablegrind.millstone.domain.ScriptSubscription
import com.minimumviablegrind.millstone.domain.SessionInterval
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.domain.SubscriptionReplacement
import com.minimumviablegrind.millstone.domain.TaskSession
import com.minimumviablegrind.millstone.domain.TaskEventSource
import com.minimumviablegrind.millstone.events.EventDispatcher
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomPersistenceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val now = Instant.parse("2026-12-07T17:00:00Z")
    private val day = LocalDate.parse("2026-12-07")
    private val deviceId = UUID.randomUUID()
    private lateinit var database: MillstoneDatabase
    private lateinit var store: RoomPersistence

    @get:Rule
    val schemaHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MillstoneDatabase::class.java)

    @Before
    fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, MillstoneDatabase::class.java).build()
        store = RoomPersistence(database, newDeviceId = { deviceId })
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun snapshotRoundTripAndReplacementPreserveLocalStateAndHistory() = runBlocking {
        val task = occurrence()
        val seed = snapshot(task.taskId)
        val firstRun = beginImport()
        val diagnostic = ImportDiagnostic(DiagnosticSeverity.Warning, "fixture", "Fixture warning", "tasks.org", 2)
        completeImport(firstRun, seed, listOf(diagnostic))
        assertEquals(seed, store.snapshot())

        val session = session(task).copy(status = SessionStatus.Paused)
        val interval = SessionInterval(UUID.randomUUID(), session.id, now, 100, 2, now.plusSeconds(1), 1000)
        val reminder = ReminderInstance(UUID.randomUUID(), task.id, task.title, now)
        val alarm = DesiredAlarm(UUID.randomUUID(), AlarmKind.Reminder, reminder.id, now, 1)
        val cursor = RecurrenceCursor(task.taskId, checkNotNull(seed.entries.last().schedule), task.id)
        val invocation = ScriptInvocation(
            UUID.randomUUID(), "morning.lua", "script-hash", InvocationKind.Scheduled,
            task.taskId, task.id, null, null, now,
        )
        val subscription = ScriptSubscription("morning.lua", "script-hash", EventType.AppStarted)
        store.commit {
            RuntimeUpdate(
                occurrences = RowEdits(create = listOf(task)),
                cursors = listOf(cursor),
                reminders = RowEdits(create = listOf(reminder)),
                alarms = listOf(alarm),
                sessions = RowEdits(create = listOf(session)),
                intervals = RowEdits(create = listOf(interval)),
                invocations = RowEdits(create = listOf(invocation)),
                subscriptions = listOf(SubscriptionReplacement("morning.lua", listOf(subscription))),
                events = listOf(event(EventType.TaskPaused)),
            )
        }
        store.updateSettings { it.copy(storageTreeUri = "content://fixture/tree/Millstone") }
        store.setScriptEnabled("morning.lua", false)
        store.setScriptValue("morning.lua", "counter", "10")
        assertNull(store.scriptValue("other.lua", "counter"))
        val before = store.eventsAfter(0, 20)
        val checkpoint = ExportCheckpoint(day, before.last().sequence, now)
        store.saveExportCheckpoint(checkpoint)
        assertTrue(store.pendingExportDates().isEmpty())

        val secondRun = beginImport(now.plusSeconds(2))
        val completed = secondRun.copy(status = ImportStatus.Completed, finishedAt = now.plusSeconds(3))
        val archived = task.copy(status = OccurrenceStatus.Archived)
        store.replaceSnapshot(
            completed, ImportedSnapshot(), emptyList(), importEvent(completed),
        ) { previous ->
            assertEquals(seed, previous)
            assertEquals(listOf(task), occurrences(task.taskId))
            RuntimeUpdate(
                occurrences = RowEdits(update = listOf(archived)),
                subscriptions = listOf(SubscriptionReplacement("morning.lua", emptyList())),
            )
        }

        assertEquals(ImportedSnapshot(), store.snapshot())
        assertEquals(listOf(archived), store.occurrences(task.taskId))
        assertEquals(cursor, store.recurrence(task.taskId))
        assertEquals(reminder, store.reminder(reminder.id))
        assertEquals(listOf(alarm), store.desiredAlarms())
        assertEquals(listOf(session), store.sessions(task.id))
        assertEquals(listOf(interval), store.intervals(session.id))
        assertEquals(listOf(invocation), store.invocations("morning.lua"))
        assertTrue(store.subscriptions("morning.lua").isEmpty())
        assertEquals(listOf(diagnostic), store.diagnostics(firstRun.id))
        assertEquals(completed, store.latestImport())
        assertEquals(checkpoint, store.exportCheckpoint(day))
        assertEquals(listOf(day), store.pendingExportDates())
        assertEquals(before, store.eventsAfter(0, before.size, day))
        assertEquals(deviceId, store.settings().deviceId)
        assertTrue(store.settings().preferences.canRunAutomation)
        assertFalse(store.isScriptEnabled("morning.lua"))
        assertEquals("10", store.scriptValue("morning.lua", "counter"))
        store.setScriptValue("morning.lua", "counter", null)
        assertNull(store.scriptValue("morning.lua", "counter"))
    }

    @Test
    fun duplicateImportedIdRollsBackDefinitionReplacement() = runBlocking {
        val original = snapshot(UUID.randomUUID())
        completeImport(beginImport(), original)
        val second = beginImport(now.plusSeconds(1))
        val duplicate = original.entries.last().copy(line = 3, title = "Duplicate")
        val invalid = original.copy(entries = original.entries.map { it.copy(title = "Changed") } + duplicate)
        expectConstraint { completeImport(second, invalid) }

        assertEquals(original, store.snapshot())
        assertEquals(ImportStatus.Running, store.importRun(second.id)?.status)
        val failure = second.copy(status = ImportStatus.Failed, finishedAt = now.plusSeconds(2), errorCount = 1)
        val diagnostic = ImportDiagnostic(DiagnosticSeverity.Error, "duplicate", "Duplicate task ID", "tasks.org", 3)
        store.failImport(failure, listOf(diagnostic), importEvent(failure))
        assertEquals(original, store.snapshot())
        assertEquals(listOf(diagnostic), store.diagnostics(second.id))
        assertEquals(EventType.SyncFailed, store.eventsAfter(0, 20).last().event.type)
    }

    @Test
    fun duplicateEventRollsBackRuntimeEditsAndOtherEventsInSameTransaction() = runBlocking {
        val duplicate = event(EventType.AppStarted)
        val existing = store.append(duplicate)
        val task = occurrence()
        expectConstraint {
            store.commit {
                RuntimeUpdate(
                    occurrences = RowEdits(create = listOf(task)),
                    events = listOf(event(EventType.TaskStarted), duplicate),
                )
            }
        }
        assertTrue(store.occurrences(task.taskId).isEmpty())
        assertEquals(listOf(existing), store.eventsAfter(0, 20))
        val next = store.append(event(EventType.AppStarted))
        assertTrue(next.sequence > existing.sequence)
    }

    @Test
    fun concurrentWritesCannotCreateTwoRunningSessions() = runBlocking {
        val first = occurrence()
        val second = occurrence()
        store.commit { RuntimeUpdate(occurrences = RowEdits(create = listOf(first, second))) }

        val results = coroutineScope {
            listOf(first, second).map { task ->
                async {
                    runCatching {
                        store.commit {
                            RuntimeUpdate(
                                sessions = RowEdits(create = listOf(session(task))),
                                events = listOf(event(EventType.TaskStarted)),
                            )
                        }
                    }
                }
            }.map { it.await() }
        }
        assertEquals(1, results.count { it.isSuccess })
        assertTrue(results.single { it.isFailure }.exceptionOrNull() is SQLiteConstraintException)
        assertEquals(SessionStatus.Running, store.liveSessions().single().status)
        assertEquals(1, store.eventsAfter(0, 20).size)
    }

    @Test
    fun occurrenceAndScriptInvocationKeysRejectDuplicateWork() = runBlocking {
        val task = occurrence().copy(status = OccurrenceStatus.Completed, completedAt = now)
        val invocation = ScriptInvocation(
            UUID.randomUUID(), "morning.lua", "script-hash", InvocationKind.Scheduled,
            task.taskId, task.id, null, null, now,
        )
        val unscheduled = invocation.copy(
            id = UUID.randomUUID(), kind = InvocationKind.Unscheduled, occurrenceId = null, entryFingerprint = "entry",
        )
        store.commit {
            RuntimeUpdate(
                occurrences = RowEdits(create = listOf(task)),
                invocations = RowEdits(create = listOf(invocation, unscheduled)),
            )
        }
        expectConstraint {
            store.commit { RuntimeUpdate(occurrences = RowEdits(create = listOf(task.copy(id = UUID.randomUUID())))) }
        }
        expectConstraint {
            store.commit {
                RuntimeUpdate(invocations = RowEdits(create = listOf(invocation.copy(id = UUID.randomUUID()))))
            }
        }
        expectConstraint {
            store.commit {
                RuntimeUpdate(invocations = RowEdits(create = listOf(unscheduled.copy(id = UUID.randomUUID()))))
            }
        }
        assertEquals(setOf(invocation, unscheduled), store.invocations("morning.lua").toSet())
        assertEquals(invocation, store.scheduledInvocation(task.id))
        assertEquals(unscheduled, store.unscheduledInvocation(task.taskId, "entry", "script-hash"))
    }

    @Test
    fun settingsAndInstallationIdentitySurviveDatabaseReopen() = runBlocking {
        val filename = "stage02-settings-${UUID.randomUUID()}.db"
        try {
            val expected = withFile(filename) { file ->
                val settings = RoomPersistence(file, newDeviceId = { deviceId })
                assertEquals(deviceId, settings.observeSettings().first().deviceId)
                settings.updateSettings {
                    it.copy(
                        storageTreeUri = "content://fixture/tree/Millstone",
                        automationEnabled = false,
                        export = it.export.copy(device = false),
                    )
                }
            }
            withFile(filename) { file ->
                val reopened = RoomPersistence(file, newDeviceId = { error("Device ID should already exist") })
                assertEquals(expected, reopened.settings())
                assertEquals(expected, reopened.observeSettings().first())
                assertFalse(reopened.settings().preferences.canRunAutomation)
            }
        } finally {
            context.deleteDatabase(filename)
        }
    }

    @Test
    fun migrationPreservesLegacyEventsCheckpointsAndScriptStorage() = runBlocking {
        val filename = "stage02-schema-${UUID.randomUUID()}.db"
        val oldId = UUID.randomUUID()
        val pendingId = UUID.randomUUID()
        val importId = UUID.randomUUID()
        try {
            schemaHelper.createDatabase(filename, 1).use { exported ->
                exported.execSQL(
                    "INSERT INTO import_runs (id, trigger, startedAt, status, finishedAt, " +
                        "sourceCount, entryCount, scriptCount, errorCount) VALUES (?, 'Startup', ?, 'Completed', ?, 0, 0, 0, 0)",
                    arrayOf<Any>(importId.toString(), now.toEpochMilli(), now.toEpochMilli()),
                )
                exported.execSQL(
                    "INSERT INTO script_storage (filename, `key`, valueJson) VALUES (?, ?, ?)",
                    arrayOf("morning.lua", "counter", "7"),
                )
                for (id in listOf(oldId, pendingId)) {
                    exported.execSQL(
                        "INSERT INTO event_ledger (eventId, deviceId, type, timestamp, exportDate, payloadJson, " +
                            "schemaVersion, correlation_causalDepth) VALUES (?, ?, ?, ?, ?, ?, 1, 0)",
                        arrayOf<Any>(
                            id.toString(), deviceId.toString(), EventType.AppStarted.name,
                            now.toEpochMilli(), day.toString(), "{}",
                        ),
                    )
                }
                exported.execSQL(
                    "INSERT INTO export_checkpoints (date, scannedThroughSequence, updatedAt) VALUES (?, 1, ?)",
                    arrayOf<Any>(day.toString(), now.toEpochMilli()),
                )
            }
            withFile(filename) { file ->
                val upgraded = RoomPersistence(file)
                val legacyRun = requireNotNull(upgraded.committedSnapshot().run)
                assertEquals(importId, legacyRun.id)
                assertNull(legacyRun.sourceTreeUri)
                assertEquals("7", upgraded.scriptValue("morning.lua", "counter"))
                assertEquals(listOf(oldId, pendingId), upgraded.eventsAfter(0, 10).map { it.event.id })
                assertEquals(deviceId, upgraded.eventsAfter(0, 10).last().deviceId)
                assertEquals(1L, upgraded.exportCheckpoint(day)?.scannedThroughSequence)
                assertEquals(pendingId, upgraded.exportBatch(day, 1, 10).single().event.id)
            }
        } finally {
            context.deleteDatabase(filename)
        }
    }

    @Test
    fun disabledCategoryKeepsHistoryAndIsStillExcludedAfterReenabling() = runBlocking {
        store.updateSettings { it.copy(export = it.export.copy(task = false)) }
        val disabled = store.append(event(EventType.TaskStarted))
        val enabledApp = store.append(event(EventType.AppStarted))
        store.updateSettings { it.copy(export = it.export.copy(task = true)) }
        val enabledTask = store.append(event(EventType.TaskPaused))
        assertEquals(listOf(disabled, enabledApp, enabledTask), store.eventsAfter(0, 10))
        val history = store.observeTaskHistory(1, EventCategory.Task).first()
        assertEquals(listOf(enabledTask), history.events)
        assertTrue(history.hasMore)
        assertEquals(listOf(enabledApp), store.observeTaskHistory(1, EventCategory.App).first().events)
        assertEquals(listOf(enabledApp, enabledTask), store.exportBatch(day, 0, 10))
        assertEquals(listOf(day), store.pendingExportDates())
        store.saveExportCheckpoint(ExportCheckpoint(day, enabledTask.sequence, now))
        assertTrue(store.pendingExportDates().isEmpty())
    }

    @Test
    fun dispatcherReadsCommittedBatchesAfterCoalescedWrites() = runBlocking {
        val duplicate = event(EventType.AppStarted)
        val baseline = store.append(duplicate)
        expectConstraint {
            store.commit { RuntimeUpdate(events = listOf(event(EventType.TaskStarted), duplicate)) }
        }
        val committed = store.commit { RuntimeUpdate(events = List(65) { event(EventType.AppStarted) }) }
        val delivered = EventDispatcher(store).commitsAfter(baseline.sequence).take(2).toList()
        assertEquals(listOf(64, 1), delivered.map { it.size })
        assertEquals(committed, delivered.flatten())
    }

    private suspend fun <Result> withFile(
        filename: String,
        block: suspend (MillstoneDatabase) -> Result,
    ): Result {
        val file = Room.databaseBuilder(context, MillstoneDatabase::class.java, filename)
            .addMigrations(
                MillstoneDatabase.MIGRATION_1_2, MillstoneDatabase.MIGRATION_2_3, MillstoneDatabase.MIGRATION_3_4,
            ).build()
        return try {
            block(file)
        } finally {
            file.close()
        }
    }

    private fun event(type: EventType): NewEvent = if (type == EventType.AppStarted) {
        NewEvent(UUID.randomUUID(), now, day, EventCorrelation(), EventPayload.AppStarted)
    } else {
        val correlation = EventCorrelation(taskId = UUID.randomUUID(), occurrenceId = UUID.randomUUID(), sessionId = UUID.randomUUID())
        NewEvent(UUID.randomUUID(), now, day, correlation, EventPayload.Task(type, "Fixture", TaskEventSource.User))
    }

    private fun importEvent(run: ImportRun) =
        NewEvent(UUID.randomUUID(), run.finishedAt ?: run.startedAt, day, EventCorrelation(importId = run.id), EventPayload.Sync(run))

    private suspend fun beginImport(startedAt: Instant = now): ImportRun =
        ImportRun(UUID.randomUUID(), ImportTrigger.Startup, startedAt).also {
            store.beginImport(it, importEvent(it))
        }

    private suspend fun completeImport(
        run: ImportRun,
        snapshot: ImportedSnapshot,
        diagnostics: List<ImportDiagnostic> = emptyList(),
    ) {
        val completed = run.copy(
            status = ImportStatus.Completed,
            finishedAt = run.startedAt.plusSeconds(1),
            sourceCount = snapshot.sources.size,
            entryCount = snapshot.entries.size,
            scriptCount = snapshot.scripts.size,
        )
        store.replaceSnapshot(completed, snapshot, diagnostics, importEvent(completed))
    }

    private fun snapshot(taskId: UUID): ImportedSnapshot = ImportedSnapshot(
        sources = listOf(ImportedSource("tasks.org", "org-hash", 80)),
        entries = listOf(
            ImportedEntry("tasks.org", 1, 1, title = "Parent"),
            ImportedEntry(
                "tasks.org", 2, 2, 1, listOf("Parent"), "Fixture",
                taskId = taskId,
                schedule = OrgSchedule(
                    LocalDateTime.parse("2026-12-07T09:00"), Repeater(RepeaterMode.CatchUp, 1, RepeaterUnit.Day),
                ),
                reminderEnabled = true,
                reminder = ReminderOptions(snooze = emptyList(), timeout = Duration.ofSeconds(30)),
                scriptFilename = "morning.lua",
                expectedDuration = Duration.ofMinutes(20),
                rawProperties = mapOf("UNKNOWN" to "保留", "MILLSTONE_REMINDER" to "true"),
            ),
        ),
        scripts = listOf(ImportedScript("morning.lua", "script-hash", 30)),
    )

    private fun occurrence() = Occurrence(
        UUID.randomUUID(), UUID.randomUUID(), "Fixture", LocalDateTime.parse("2026-12-07T09:00"), now,
    )

    private fun session(task: Occurrence) = TaskSession(
        UUID.randomUUID(), task.id, task.taskId, task.title, Duration.ofMinutes(20), now,
    )

    private suspend fun expectConstraint(block: suspend () -> Unit) {
        val failure = runCatching { block() }.exceptionOrNull()
        assertTrue("Expected SQLite constraint failure, got $failure", failure is SQLiteConstraintException)
    }
}
