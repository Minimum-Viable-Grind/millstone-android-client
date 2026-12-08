package com.minimumviablegrind.millstone.sync

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.minimumviablegrind.millstone.data.MillstoneDatabase
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.domain.ImportTrigger
import com.minimumviablegrind.millstone.domain.InvocationKind
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.ScriptInvocation
import com.minimumviablegrind.millstone.domain.ScriptSubscription
import com.minimumviablegrind.millstone.domain.SubscriptionReplacement
import com.minimumviablegrind.millstone.domain.TaskSession
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportCoordinatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val instant = Instant.parse("2026-12-07T12:00:00Z")
    private val reading = ClockReading(instant, ZoneOffset.UTC, 100, 4)
    private val taskId = UUID.fromString("41fac95f-bce8-426a-8da6-068d51e44b20")
    private val fixture = FixtureStorage()
    private lateinit var database: MillstoneDatabase
    private lateinit var store: RoomPersistence
    private lateinit var coordinator: ImportCoordinator

    @Before
    fun open() {
        database = Room.inMemoryDatabaseBuilder(context, MillstoneDatabase::class.java).build()
        store = RoomPersistence(database)
        coordinator = ImportCoordinator(fixture, store, store, store, MillstoneClock { reading })
    }

    @After
    fun close() = database.close()

    @Test
    fun firstGrantImportsAndUnchangedReimportRetainsCursorSnoozeAndScriptLedger() = runBlocking {
        fixture.org = definition()
        coordinator.selectRoot(TREE)
        assertEquals(TREE, store.settings().preferences.storageTreeUri)
        assertEquals(ImportTrigger.Startup, store.latestImport()?.trigger)
        assertEquals(ImportStatus.Completed, store.latestImport()?.status)
        assertNull(coordinator.startup())
        val initial = store.occurrences(taskId).single()
        val cursor = requireNotNull(store.recurrence(taskId))
        val reminder = requireNotNull(store.reminderForOccurrence(initial.id))
        val advancedLocal = LocalDateTime.parse("2026-12-11T09:00")
        val advanced = initial.copy(
            id = UUID.randomUUID(), originalScheduledLocal = advancedLocal,
            scheduledAt = advancedLocal.toInstant(ZoneOffset.UTC),
        )
        val advancedReminder = reminder.copy(
            id = UUID.randomUUID(), occurrenceId = advanced.id, originalDueAt = requireNotNull(advanced.scheduledAt),
            dueAt = requireNotNull(advanced.scheduledAt).plusSeconds(300), attempt = 2,
        )
        val invoked = ScriptInvocation(
            UUID.randomUUID(), "routine.lua", requireNotNull(store.snapshot().scripts.single().fingerprint),
            InvocationKind.Scheduled, taskId, advanced.id, null, null, instant,
        )
        store.commit {
            RuntimeUpdate(
                occurrences = RowEdits(
                    create = listOf(advanced),
                    update = listOf(initial.copy(status = OccurrenceStatus.Completed, completedAt = instant)),
                ),
                cursors = listOf(cursor.copy(currentOccurrenceId = advanced.id)),
                reminders = RowEdits(create = listOf(advancedReminder)),
                invocations = RowEdits(create = listOf(invoked)),
            )
        }
        fixture.org = definition(title = "Edited title")
        assertEquals(ImportStatus.Completed, coordinator.requestAdb(UUID.randomUUID()).status)
        assertEquals(advanced.id, store.recurrence(taskId)?.currentOccurrenceId)
        assertEquals("Edited title", store.occurrence(advanced.id)?.title)
        assertEquals(advancedReminder.dueAt, store.reminder(advancedReminder.id)?.dueAt)
        assertEquals(2, store.reminder(advancedReminder.id)?.attempt)
        assertEquals(invoked, store.scheduledInvocation(advanced.id))
        assertTrue(store.desiredAlarms().none { it.kind == AlarmKind.Script && it.dueAt != null })
        val alarms = store.desiredAlarms()
        val importId = UUID.randomUUID()
        assertEquals(ImportStatus.Completed, coordinator.requestAdb(importId).status)
        assertEquals(alarms, store.desiredAlarms())
        assertEquals("duplicate_request", coordinator.requestAdb(importId).code)
        assertEquals(importId, store.latestImport()?.id)
    }

    @Test
    fun failedReadPreservesLastGoodThenEmptyInboxArchivesAndCancelsPendingActions() = runBlocking {
        fixture.org = definition()
        coordinator.selectRoot(TREE)
        val original = store.snapshot()
        val occurrence = store.occurrences(taskId).single()
        val session = TaskSession(UUID.randomUUID(), occurrence.id, taskId, occurrence.title, null, instant)
        val script = ScriptSubscription("routine.lua", requireNotNull(original.scripts.single().fingerprint), EventType.AppStarted)
        store.commit {
            RuntimeUpdate(
                sessions = RowEdits(create = listOf(session)),
                subscriptions = listOf(SubscriptionReplacement("routine.lua", listOf(script))),
            )
        }
        store.setScriptValue("routine.lua", "count", "5")
        fixture.failRead = true
        val failed = coordinator.requestAdb(UUID.randomUUID())
        assertEquals("storage_io", failed.code)
        assertEquals(ImportStatus.Failed, store.importRun(failed.id)?.status)
        assertEquals(original, store.snapshot())
        assertTrue(store.desiredAlarms().all { it.dueAt != null })

        fixture.failRead = false
        fixture.org = null
        fixture.script = null
        assertEquals(ImportStatus.Completed, coordinator.requestAdb(UUID.randomUUID()).status)
        assertTrue(store.snapshot().entries.isEmpty())
        assertEquals(OccurrenceStatus.Archived, store.occurrence(occurrence.id)?.status)
        assertEquals(ReminderStatus.Cancelled, store.reminderForOccurrence(occurrence.id)?.status)
        assertTrue(store.desiredAlarms().all { it.dueAt == null && it.generation == 2L })
        assertEquals(listOf(session), store.liveSessions())
        assertTrue(store.subscriptions("routine.lua").isEmpty())
        assertEquals("5", store.scriptValue("routine.lua", "count"))
        assertEquals(TREE, store.settings().preferences.storageTreeUri)
        assertTrue(store.eventsAfter(0, 20).any { it.event.type == EventType.SyncFailed })
    }

    @Test
    fun changedScheduleHonorsNewTimeAndNeverReopensPreviouslyCompletedIdentity() = runBlocking {
        fixture.org = definition()
        coordinator.selectRoot(TREE)
        val first = store.occurrences(taskId).single()
        store.commit { RuntimeUpdate(occurrences = RowEdits(update = listOf(
            first.copy(status = OccurrenceStatus.Completed, completedAt = instant),
        ))) }
        fixture.org = definition(time = "10:00")
        coordinator.requestAdb(UUID.randomUUID())
        val later = requireNotNull(store.recurrence(taskId)?.currentOccurrenceId)
        assertNotEquals(first.id, later)
        assertEquals(OccurrenceStatus.Open, store.occurrence(later)?.status)
        fixture.org = definition()
        coordinator.requestAdb(UUID.randomUUID())
        assertEquals(first.id, store.recurrence(taskId)?.currentOccurrenceId)
        assertEquals(OccurrenceStatus.Completed, store.occurrence(first.id)?.status)
        assertEquals(OccurrenceStatus.Archived, store.occurrence(later)?.status)
        assertTrue(store.desiredAlarms().all { it.dueAt == null })
    }

    @Test
    fun recoversInterruptedRunAndRejectsConcurrentRequest() = runBlocking {
        fixture.org = definition()
        fixture.retain(TREE)
        store.updateSettings { it.copy(storageTreeUri = TREE) }
        val interrupted = ImportRun(UUID.randomUUID(), ImportTrigger.Startup, instant.minusSeconds(10))
        store.beginImport(interrupted, NewEvent.capture(
            UUID.randomUUID(), EventPayload.Sync(interrupted), reading, EventCorrelation(importId = interrupted.id),
        ))
        val reached = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        fixture.beforeRead = { reached.complete(Unit); proceed.await() }
        val active = async { coordinator.startup() }
        reached.await()
        val busy = coordinator.requestAdb(UUID.randomUUID())
        assertEquals("busy", busy.code)
        assertNull(store.importRun(busy.id))
        proceed.complete(Unit)
        assertEquals(ImportStatus.Completed, active.await()?.status)
        assertEquals(ImportStatus.Failed, store.importRun(interrupted.id)?.status)
        assertEquals("interrupted", store.diagnostics(interrupted.id).single().code)
    }

    @Test
    fun cancelledImportSettlesTheRunAndPreservesTheSnapshot() = runBlocking {
        fixture.org = definition()
        coordinator.selectRoot(TREE)
        val original = store.committedSnapshot()
        val reached = CompletableDeferred<Unit>()
        fixture.beforeRead = { reached.complete(Unit); awaitCancellation() }
        val id = UUID.randomUUID()
        val active = async { coordinator.requestAdb(id) }
        reached.await()
        active.cancelAndJoin()
        assertEquals(ImportStatus.Failed, store.importRun(id)?.status)
        assertEquals("interrupted", store.diagnostics(id).single().code)
        assertEquals(original, store.committedSnapshot())
        assertTrue(store.runningImports().isEmpty())

        fixture.beforeRead = {}
        assertEquals(ImportStatus.Completed, coordinator.requestAdb(UUID.randomUUID()).status)
    }

    @Test
    fun cancelledFolderPreparationReleasesUnusedGrant() = runBlocking {
        val reached = CompletableDeferred<Unit>()
        fixture.beforeRoot = { reached.complete(Unit); awaitCancellation() }
        val selection = async { coordinator.selectRoot(TREE) }
        reached.await()
        selection.cancelAndJoin()
        assertNull(store.settings().preferences.storageTreeUri)
        fixture.beforeRoot = {}
        assertEquals("grant_required", coordinator.rootProblem(TREE)?.code)
    }

    @Test
    fun aRevokedGrantPreservesStateAndRestoringItImportsValidEntriesWithDiagnostics() = runBlocking {
        fixture.org = definition()
        coordinator.selectRoot(TREE)
        val original = store.snapshot()
        fixture.release(TREE)
        val blocked = coordinator.requestAdb(UUID.randomUUID())
        assertEquals("grant_required", blocked.code)
        assertEquals(original, store.snapshot())
        assertEquals("grant_required", coordinator.rootProblem(TREE)?.code)

        fixture.org = definition() + "\n" + definition(title = "Duplicate") + "\n* Kept\n"
        coordinator.selectRoot(TREE)
        val result = requireNotNull(store.latestImport())
        assertEquals(ImportStatus.Partial, result.status)
        assertEquals(2, result.errorCount)
        assertEquals(listOf("Kept"), store.snapshot().entries.map { it.title })
        assertTrue(store.diagnostics(result.id).all { it.code == "duplicate_id" && it.filename == "tasks.org" })
        assertEquals(OccurrenceStatus.Archived, store.occurrences(taskId).single().status)
    }

    @Test
    fun debugReceiverRequiresPermissionTheAppDoesNotHold() {
        val manager = context.packageManager
        val component = ComponentName(context.packageName, context.packageName + ".debug.ImportReceiver")
        val receiver = manager.getReceiverInfo(component, PackageManager.ComponentInfoFlags.of(0))
        assertTrue(receiver.exported)
        assertEquals("android.permission.DUMP", receiver.permission)
        assertEquals(PackageManager.PERMISSION_DENIED, manager.checkPermission(receiver.permission, context.packageName))
    }

    private fun definition(title: String = "Task", time: String = "09:00") = """
        * TODO $title
        SCHEDULED: <2026-12-08 $time ++1d>
        :PROPERTIES:
        :ID: $taskId
        :MILLSTONE_REMINDER: true
        :MILLSTONE_SCRIPT: routine.lua
        :END:
    """.trimIndent()

    private class FixtureStorage : SharedTree {
        private var granted = false
        private val folders = mutableSetOf<String>()
        var org: String? = null
        var script: String? = "return {}"
        var failRead = false
        var beforeRead: suspend () -> Unit = {}
        var beforeRoot: suspend () -> Unit = {}

        override suspend fun retain(treeUri: String) { granted = true }
        override suspend fun release(treeUri: String) { granted = false }
        override suspend fun root(treeUri: String): SharedDocument {
            if (!granted) throw StorageProblem("grant_required", "Fixture has no grant")
            beforeRoot()
            return SharedDocument(TREE, "Millstone", true)
        }

        override suspend fun children(parent: SharedDocument): List<SharedDocument> = when (parent.uri) {
            TREE -> folders.map { SharedDocument(it, it, true) }
            "inbox" -> listOfNotNull(
                org?.let { SharedDocument("org", "tasks.org", false, it.encodeToByteArray().size.toLong()) },
                script?.let { SharedDocument("script", "routine.lua", false, it.encodeToByteArray().size.toLong()) },
            )
            else -> emptyList()
        }

        override suspend fun createDirectory(parent: SharedDocument, name: String): SharedDocument {
            folders += name
            return SharedDocument(name, name, true)
        }

        override suspend fun read(document: SharedDocument, maxBytes: Int): ByteArray {
            beforeRead()
            if (failRead) throw StorageProblem("storage_io", "Fixture read failed")
            return requireNotNull(if (document.uri == "org") org else script).encodeToByteArray()
        }
    }

    private companion object {
        const val TREE = "content://fixture/tree/Millstone"
    }
}
