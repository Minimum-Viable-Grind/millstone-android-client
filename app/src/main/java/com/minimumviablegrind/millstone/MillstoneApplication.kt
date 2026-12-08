package com.minimumviablegrind.millstone

import android.app.Application
import android.util.Log
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.minimumviablegrind.millstone.automation.AutomationEngine
import com.minimumviablegrind.millstone.automation.LuaRuntime
import com.minimumviablegrind.millstone.automation.ScriptLogLevel
import com.minimumviablegrind.millstone.automation.SharedScriptSource
import com.minimumviablegrind.millstone.clock.AndroidMillstoneClock
import com.minimumviablegrind.millstone.data.MillstoneDatabase
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.events.EventDispatcher
import com.minimumviablegrind.millstone.events.OutboxExporter
import com.minimumviablegrind.millstone.nativebridge.JniNativeSmokeCheck
import com.minimumviablegrind.millstone.reminder.AndroidForegroundAlerts
import com.minimumviablegrind.millstone.reminder.AndroidReminderAlarms
import com.minimumviablegrind.millstone.reminder.AndroidReminderNotices
import com.minimumviablegrind.millstone.reminder.ReminderEngine
import com.minimumviablegrind.millstone.reminder.ScheduledScriptDelivery
import com.minimumviablegrind.millstone.sync.AndroidSharedTree
import com.minimumviablegrind.millstone.sync.ImportCoordinator
import com.minimumviablegrind.millstone.task.TaskEngine
import com.minimumviablegrind.millstone.ui.LauncherViewModel
import com.minimumviablegrind.millstone.ui.AutomationViewModel
import com.minimumviablegrind.millstone.ui.ReminderViewModel
import com.minimumviablegrind.millstone.ui.SyncViewModel
import com.minimumviablegrind.millstone.ui.TaskViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

class MillstoneApplication : Application() {
    private val nativeSmokeCheck = JniNativeSmokeCheck(Dispatchers.IO.limitedParallelism(1))

    internal val persistence by lazy { RoomPersistence(MillstoneDatabase.open(this)) }
    internal val clock: MillstoneClock by lazy { AndroidMillstoneClock(contentResolver, Dispatchers.IO) }
    internal val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val taskEngine by lazy {
        TaskEngine(persistence, clock, persistence::taskDefinition, persistence::canScheduleScript)
    }
    private val sharedTree by lazy { AndroidSharedTree(contentResolver, Dispatchers.IO) }
    private val outbox by lazy {
        OutboxExporter(
            processScope, persistence, sharedTree, { persistence.settings().preferences.storageTreeUri },
            clock, { Log.w("MillstoneExport", "Outbox export deferred ($it)") },
        )
    }

    private val scheduleChanges by lazy {
        Channel<Unit>(Channel.CONFLATED).also { requests ->
            processScope.launch {
                for (request in requests) refreshAlarmState()
            }
        }
    }
    internal val automation by lazy {
        AutomationEngine(
            persistence, persistence, persistence, persistence, SharedScriptSource(sharedTree), clock,
            LuaRuntime(resources.openRawResource(R.raw.millstone_lua_api).use { it.readBytes() }),
            { scheduleChanges.trySend(Unit) }, { Log.w("MillstoneLua", it) },
        ) { level, filename, message ->
            val priority = when (level) {
                ScriptLogLevel.Debug -> Log.DEBUG
                ScriptLogLevel.Info -> Log.INFO
                ScriptLogLevel.Warn -> Log.WARN
                ScriptLogLevel.Error -> Log.ERROR
            }
            Log.println(priority, "MillstoneLua", "[$filename] $message")
        }
    }

    private val startupEvent by lazy {
        processScope.async {
            try {
                val reading = clock.read()
                val previous = persistence.observeCommittedSequence().first()
                outbox.request()
                processScope.launch {
                    EventDispatcher(persistence).commitsAfter(previous)
                        .catch { Log.w("MillstoneExport", "Could not observe committed events") }
                        .collect { outbox.request() }
                }
                processScope.launch {
                    try {
                        EventDispatcher(persistence).commitsAfter(previous).collect { batch ->
                            val callbackFloor = persistence.observeCommittedSequence().first() - 128
                            for (record in batch) {
                                try {
                                    automation.consume(record, callbackFloor)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    Log.w("MillstoneLua", "Could not process a committed automation event")
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Log.w("MillstoneLua", "Could not observe committed automation events")
                    } finally {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { automation.shutdown() }
                    }
                }
                persistence.append(NewEvent.capture(UUID.randomUUID(), EventPayload.AppStarted, reading))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneEvent", "Could not initialize startup event recording")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startupEvent.start()
    }

    private suspend fun refreshAlarmState() {
        try {
            reminderEngine.refresh()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w("MillstoneAlarm", "Desired schedules will be reconciled on the next refresh")
        }
    }
    internal val reminderEngine by lazy {
        ReminderEngine(
            persistence, { persistence.snapshot().entries }, clock,
            AndroidReminderAlarms(this), AndroidReminderNotices(this),
            AndroidForegroundAlerts(this, processScope, Dispatchers.IO, sharedTree, persistence),
            scripts = ScheduledScriptDelivery { alarm ->
                awaitStartupImport()
                automation.due(alarm)
            },
        )
    }
    internal val importCoordinator by lazy {
        ImportCoordinator(
            sharedTree, persistence, persistence, persistence, clock,
            reportError = { Log.w("MillstoneImport", it) },
            onCommitted = ::refreshAlarmState,
            beforeImport = { startupEvent.await() },
        )
    }
    private val startupImport by lazy {
        processScope.async {
            try {
                importCoordinator.startup()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneImport", "Could not initialize startup import")
            }
        }
    }

    internal suspend fun awaitStartupImport() {
        startupImport.await()
    }

    internal val launcherViewModelFactory = viewModelFactory {
        initializer { LauncherViewModel(nativeSmokeCheck) }
    }

    internal val syncViewModelFactory = viewModelFactory {
        initializer { SyncViewModel(importCoordinator, persistence, persistence, outbox, processScope) }
    }

    internal val reminderViewModelFactory = viewModelFactory {
        initializer { ReminderViewModel(reminderEngine, processScope) }
    }

    internal val taskViewModelFactory = viewModelFactory {
        initializer { TaskViewModel(persistence, taskEngine, clock, reminderEngine, processScope) }
    }

    internal val automationViewModelFactory = viewModelFactory {
        initializer { AutomationViewModel(automation, processScope) }
    }
}
