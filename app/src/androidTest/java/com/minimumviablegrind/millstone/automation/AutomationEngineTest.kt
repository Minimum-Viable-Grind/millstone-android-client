package com.minimumviablegrind.millstone.automation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.data.MillstoneDatabase
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.domain.InvocationKind
import com.minimumviablegrind.millstone.domain.InvocationStatus
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.domain.TaskEventSource
import com.minimumviablegrind.millstone.reminder.ReminderTransitions
import com.minimumviablegrind.millstone.sync.ImportCoordinator
import com.minimumviablegrind.millstone.sync.SharedDocument
import com.minimumviablegrind.millstone.sync.SharedTree
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutomationEngineTest {
    private val fixture = Fixture()

    @After
    fun close() = runBlocking { fixture.close() }

    @Test
    fun delayedImportEventCannotRunOldTasksUsingNewFolder() = runBlocking {
        fixture.org = entry(UUID.randomUUID(), "Old folder task", "count.lua")
        fixture.scripts["count.lua"] = """
            return {run=function(context) assert(millstone.storage.set("last_title", context.title)) end}
        """.trimIndent()
        fixture.start(deliverEvents = false)

        fixture.org = entry(UUID.randomUUID(), "New folder task", "count.lua")
        val reading = CompletableDeferred<Unit>()
        val continueReading = CompletableDeferred<Unit>()
        fixture.beforeRead = { reading.complete(Unit); continueReading.await() }
        val selecting = async { fixture.selectRoot("content://other") }
        reading.await()
        try {
            fixture.pump()
            assertTrue(fixture.store.invocations("count.lua").isEmpty())
        } finally {
            continueReading.complete(Unit)
        }
        selecting.await()
        fixture.pump()
        assertEquals("\"New folder task\"", fixture.value("count.lua", "last_title"))
        assertEquals(listOf(InvocationKind.Unscheduled, InvocationKind.Registration),
            fixture.store.invocations("count.lua").map { it.kind }.sorted())
    }

    @Test
    fun importAndRestartRebuildCallbacksWithoutRepeatingUnchangedRuns() = runBlocking {
        val task = UUID.randomUUID()
        fixture.org = entry(task, "Initial title", "count.lua")
        val script = """
            local function note(letter)
                assert(millstone.storage.set("order", millstone.storage.get("order", "") .. letter))
            end
            return {
                register = function()
                    millstone.event.on("app.started", function(e)
                        assert(e.device_id and e.event_id and e.schema_version == 1)
                        note("A")
                    end)
                    millstone.event.on("sync.completed", function(e)
                        assert(e.data.import_id)
                        note("S")
                    end)
                end,
                run = function(context)
                    assert(context.kind == "unscheduled" and context.task_id == "$task")
                    assert(millstone.storage.set("runs", millstone.storage.get("runs", 0) + 1))
                    note("R")
                end
            }
        """.trimIndent()
        fixture.scripts["count.lua"] = script
        fixture.start()
        assertEquals("\"ASR\"", fixture.value("count.lua", "order"))
        assertEquals("1", fixture.value("count.lua", "runs"))
        fixture.reimport()
        assertEquals("\"ASRS\"", fixture.value("count.lua", "order"))
        assertEquals("1", fixture.value("count.lua", "runs"))

        fixture.org = entry(task, "Edited title", "count.lua")
        fixture.reimport()
        assertEquals("2", fixture.value("count.lua", "runs"))
        fixture.scripts["count.lua"] = script + "\n-- source revision"
        fixture.reimport()
        assertEquals("3", fixture.value("count.lua", "runs"))
        assertEquals(2, fixture.store.subscriptions("count.lua").size)
        val currentFingerprint = fingerprint(fixture.scripts.getValue("count.lua").encodeToByteArray())
        val lastRun = fixture.store.invocations("count.lua").single {
            it.kind == InvocationKind.Unscheduled && it.scriptFingerprint == currentFingerprint
        }
        fixture.store.commit {
            RuntimeUpdate(invocations = RowEdits(update = listOf(lastRun.copy(status = InvocationStatus.Running, finishedAt = null))))
        }

        fixture.restart()
        assertEquals("3", fixture.value("count.lua", "runs"))
        assertTrue(fixture.value("count.lua", "order")!!.endsWith("AS\""))
        assertEquals(InvocationStatus.Interrupted, fixture.store.scriptInvocation(lastRun.id)?.status)
        assertEquals(2, fixture.store.subscriptions("count.lua").size)
        fixture.engine.setScript("count.lua", false)
        assertTrue(fixture.store.subscriptions("count.lua").isEmpty())
        fixture.reimport()
        assertFalse(fixture.engine.board.value.scripts.single().enabled)
        fixture.engine.setScript("count.lua", true)
        assertEquals("3", fixture.value("count.lua", "runs"))
        fixture.org = ""
        fixture.reimport()
        assertTrue(fixture.store.subscriptions("count.lua").isEmpty())
        assertFalse(fixture.engine.board.value.scripts.single().referenced)
        assertEquals("3", fixture.value("count.lua", "runs"))
    }

    @Test
    fun runsScheduledOccurrencesWithoutTaskReminderAndConsumesAlarmOnce() = runBlocking {
        val due = UUID.randomUUID()
        val future = UUID.randomUUID()
        fixture.org = entry(due, "Overdue", "scheduled.lua", "<2026-12-07 09:00>") +
            entry(future, "Future", "scheduled.lua", "<2026-12-09 09:00>")
        fixture.scripts["scheduled.lua"] = """
            return {run = function(context)
                assert(context.kind == "scheduled" and context.occurrence_id and context.scheduled_at)
                local id = assert(millstone.reminder.create({
                    title = "休憩 " .. context.title, delay = 5, vibrate = false, snooze = {30, 90}
                }))
                millstone.storage.set(context.task_id, id)
            end}
        """.trimIndent()
        fixture.start()
        val overdue = fixture.store.occurrences(due).single()
        val later = fixture.store.occurrences(future).single()
        assertNull(fixture.store.reminderForOccurrence(overdue.id))
        assertEquals(InvocationStatus.Completed, fixture.store.scheduledInvocation(overdue.id)?.status)
        assertNull(fixture.store.scheduledInvocation(later.id))
        val created = fixture.store.reminders(ReminderStatus.Scheduled).single()
        assertEquals("休憩 Overdue", created.title)
        assertEquals("scheduled.lua", created.scriptFilename)
        assertEquals(fixture.now.plusSeconds(5), created.dueAt)
        assertTrue(fixture.store.desiredAlarms().any { it.kind == AlarmKind.Reminder && it.targetId == created.id })

        val alarm = fixture.store.desiredAlarms().single { it.kind == AlarmKind.Script && it.targetId == later.id }
        fixture.engine.due(alarm)
        assertNull(fixture.store.scheduledInvocation(later.id))
        fixture.now = checkNotNull(alarm.dueAt)
        fixture.engine.due(alarm)
        fixture.engine.due(alarm)
        fixture.reimport()
        assertEquals(InvocationStatus.Completed, fixture.store.scheduledInvocation(later.id)?.status)
        assertEquals(2, fixture.store.reminders(ReminderStatus.Scheduled).size)
        assertTrue(fixture.store.desiredAlarms().filter { it.kind == AlarmKind.Script }.all { it.dueAt == null })
    }

    @Test
    fun boundsRecursiveRemindersAndKeepsEveryEventInRoom() = runBlocking {
        fixture.org = entry(UUID.randomUUID(), "Feedback", "feedback.lua")
        fixture.scripts["feedback.lua"] = """
            local function reminder() assert(millstone.reminder.create({title="feedback", vibrate=false})) end
            return {
                register=function() millstone.event.on("reminder.triggered", reminder) end,
                run=reminder
            }
        """.trimIndent()
        fixture.start()
        val transitions = ReminderTransitions(UUID::randomUUID)
        repeat(6) {
            fixture.store.commit { transitions.sweep(this, fixture.clock.read()) }
            fixture.pump()
        }
        val reminders = fixture.store.reminders(ReminderStatus.Queued).sortedBy { it.causalDepth ?: 0 }
        assertEquals(listOf(null, 1, 2, 3), reminders.map { it.causalDepth })
        assertTrue(reminders.drop(1).all { it.originEventId != null })
        val events = fixture.store.eventsAfter(0, 100).filter { it.event.type == EventType.ReminderTriggered }
        assertEquals(listOf(0, 1, 2, 3), events.map { it.event.correlation.causalDepth })
        assertEquals(3, fixture.store.invocations("feedback.lua").count { it.kind == InvocationKind.Callback })
        assertTrue(fixture.reports.any { it.contains("causal depth") })
    }

    @Test
    fun isolatesMalformedScriptsAndFailedCallbacks() = runBlocking {
        fixture.org = entry(UUID.randomUUID(), "Malformed", "broken.lua") +
            entry(UUID.randomUUID(), "Fails", "fail.lua") + entry(UUID.randomUUID(), "Succeeds", "ok.lua")
        fixture.scripts["broken.lua"] = "return {"
        fixture.scripts["fail.lua"] = """
            return {register=function() millstone.event.on("task.started", function() error("fixture error") end) end}
        """.trimIndent()
        fixture.scripts["ok.lua"] = """
            return {register=function() millstone.event.on("task.started", function(event)
                assert(millstone.storage.set("last", {event.data.title, true, millstone.storage.null}))
            end) end}
        """.trimIndent()
        fixture.start()
        assertEquals("syntax_error", fixture.store.latestInvocation("broken.lua")?.failure)
        val event = NewEvent.capture(
            UUID.randomUUID(), EventPayload.Task(EventType.TaskStarted, "Café 🪵", TaskEventSource.User),
            fixture.clock.read(), EventCorrelation(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()),
        )
        fixture.store.append(event)
        fixture.pump()
        assertEquals(InvocationStatus.Failed, fixture.store.latestInvocation("fail.lua")?.status)
        assertEquals(InvocationStatus.Completed, fixture.store.latestInvocation("ok.lua")?.status)
        assertEquals("[\"Café 🪵\",true,null]", fixture.value("ok.lua", "last"))
        val failure = fixture.store.eventsAfter(0, 100).last {
            it.event.type == EventType.ScriptFailed && it.event.correlation.scriptFilename == "fail.lua"
        }
        assertEquals(event.id, failure.event.correlation.originEventId)
        assertEquals(1, failure.event.correlation.causalDepth)
        assertNotNull(fixture.store.callbackInvocation("ok.lua", event.id))
    }

    @Test
    fun platformOutcomesReachLuaAndInvalidAssetNamesNeverReachTheAdapter() = runBlocking {
        fixture.org = entry(UUID.randomUUID(), "Platform", "platform.lua") +
            entry(UUID.randomUUID(), "Invalid", "invalid.lua")
        fixture.scripts["platform.lua"] = """
            return {run=function()
                assert(millstone.device.set_wallpaper("album/海.png") == true)
                local ok, reason = millstone.audio.play("clip.wav")
                assert(ok == nil and reason == "audio_focus_denied")
                assert(millstone.storage.set("result", reason))
            end}
        """.trimIndent()
        fixture.scripts["invalid.lua"] = """
            return {run=function() millstone.device.set_wallpaper("../photo.png") end}
        """.trimIndent()
        fixture.start()
        assertEquals(listOf("content://fixture:album/海.png", "content://fixture:clip.wav"), fixture.platformCalls)
        assertEquals("\"audio_focus_denied\"", fixture.value("platform.lua", "result"))
        assertEquals("lua_error", fixture.store.latestInvocation("invalid.lua")?.failure)
    }

    private fun entry(task: UUID, title: String, script: String, scheduled: String? = null) = buildString {
        appendLine("* TODO $title")
        scheduled?.let { appendLine("SCHEDULED: $it") }
        appendLine(":PROPERTIES:")
        appendLine(":ID: $task")
        appendLine(":MILLSTONE_SCRIPT: $script")
        appendLine(":MILLSTONE_REMINDER: false")
        appendLine(":END:")
    }

    private class Fixture : SharedTree {
        private val context: Context = ApplicationProvider.getApplicationContext()
        private val filename = "millstone-stage08-${UUID.randomUUID()}.db"
        private var database = open()
        var store = RoomPersistence(database)
            private set
        var now = Instant.parse("2026-12-08T15:00:00Z")
        val clock = MillstoneClock { ClockReading(now, ZoneOffset.UTC, 100, 1) }
        var org = ""
        val scripts = mutableMapOf<String, String>()
        val reports = mutableListOf<String>()
        val platformCalls = mutableListOf<String>()
        private var cursor = 0L
        var engine = createEngine()
            private set
        private var coordinator = coordinator()

        private fun open() = Room.databaseBuilder(context, MillstoneDatabase::class.java, filename).build()

        private fun createEngine() = AutomationEngine(
            store, store, store, store, SharedScriptSource(this), clock, LuaRuntime(bootstrap()),
            {}, { reports += it },
            HomeWallpaperAction { tree, file ->
                platformCalls += "$tree:$file"
                PlatformActionResult.Applied
            },
            AudioPlaybackAction { tree, file ->
                platformCalls += "$tree:$file"
                PlatformActionResult.Unavailable("audio_focus_denied")
            },
            { _, _, _ -> },
        )

        private fun coordinator() = ImportCoordinator(this, store, store, store, clock)

        suspend fun start(deliverEvents: Boolean = true) {
            appendStartup()
            selectRoot("content://fixture")
            if (deliverEvents) pump()
        }

        suspend fun selectRoot(uri: String) = coordinator.selectRoot(uri)

        suspend fun restart() {
            engine.shutdown()
            database.close()
            database = open()
            store = RoomPersistence(database)
            engine = createEngine()
            coordinator = coordinator()
            appendStartup()
            assertEquals(ImportStatus.Completed, coordinator.startup()?.status)
            pump()
        }

        suspend fun reimport() {
            assertEquals(ImportStatus.Completed, coordinator.requestAdb(UUID.randomUUID()).status)
            pump()
        }

        suspend fun pump() {
            while (true) {
                val events = store.eventsAfter(cursor, 64)
                if (events.isEmpty()) return
                for (record in events) {
                    engine.consume(record)
                    cursor = record.sequence
                }
            }
        }

        private suspend fun appendStartup() {
            store.append(NewEvent.capture(UUID.randomUUID(), EventPayload.AppStarted, clock.read()))
        }

        suspend fun value(script: String, key: String) = store.scriptValue(script, key)

        suspend fun close() {
            engine.shutdown()
            database.close()
            context.deleteDatabase(filename)
        }

        override suspend fun retain(treeUri: String) = Unit
        override suspend fun release(treeUri: String) = Unit
        override suspend fun root(treeUri: String) = SharedDocument("root", "fixture", true)
        override suspend fun children(parent: SharedDocument): List<SharedDocument> = when (parent.uri) {
            "root" -> listOf("inbox", "outbox", "sounds", "wallpapers").map { SharedDocument(it, it, true) }
            "inbox" -> (mapOf("tasks.org" to org) + scripts).map { (name, content) ->
                SharedDocument(name, name, false, content.encodeToByteArray().size.toLong())
            }
            else -> emptyList()
        }

        override suspend fun createDirectory(parent: SharedDocument, name: String) =
            error("Fixture directories already exist")

        var beforeRead: suspend () -> Unit = {}

        override suspend fun read(document: SharedDocument, maxBytes: Int): ByteArray {
            beforeRead()
            return (if (document.name == "tasks.org") org else scripts.getValue(document.name)).encodeToByteArray()
                .also { check(it.size <= maxBytes) }
        }
    }
}
