package com.minimumviablegrind.millstone

import android.app.Application
import android.util.Log
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.minimumviablegrind.millstone.clock.AndroidMillstoneClock
import com.minimumviablegrind.millstone.data.MillstoneDatabase
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.nativebridge.JniNativeSmokeCheck
import com.minimumviablegrind.millstone.reminder.AndroidForegroundAlerts
import com.minimumviablegrind.millstone.reminder.AndroidReminderAlarms
import com.minimumviablegrind.millstone.reminder.AndroidReminderNotices
import com.minimumviablegrind.millstone.reminder.ReminderEngine
import com.minimumviablegrind.millstone.sync.AndroidSharedTree
import com.minimumviablegrind.millstone.sync.ImportCoordinator
import com.minimumviablegrind.millstone.task.TaskEngine
import com.minimumviablegrind.millstone.ui.LauncherViewModel
import com.minimumviablegrind.millstone.ui.ReminderViewModel
import com.minimumviablegrind.millstone.ui.SyncViewModel
import com.minimumviablegrind.millstone.ui.TaskViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class MillstoneApplication : Application() {
    private val nativeSmokeCheck = JniNativeSmokeCheck(Dispatchers.IO.limitedParallelism(1))

    internal val persistence by lazy { RoomPersistence(MillstoneDatabase.open(this)) }
    internal val clock: MillstoneClock by lazy { AndroidMillstoneClock(contentResolver, Dispatchers.IO) }
    internal val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val taskEngine by lazy {
        TaskEngine(persistence, clock, persistence::taskDefinition, persistence::canScheduleScript)
    }
    private val sharedTree by lazy { AndroidSharedTree(contentResolver, Dispatchers.IO) }
    internal val reminderEngine by lazy {
        ReminderEngine(
            persistence, { persistence.snapshot().entries }, clock,
            AndroidReminderAlarms(this), AndroidReminderNotices(this),
            AndroidForegroundAlerts(this, processScope, Dispatchers.IO, sharedTree, persistence),
        )
    }
    internal val importCoordinator by lazy {
        ImportCoordinator(
            sharedTree, persistence, persistence, persistence, clock,
            reportError = { Log.w("MillstoneImport", it) },
            onCommitted = {
                try {
                    reminderEngine.refresh()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w("MillstoneAlarm", "Desired schedules will be reconciled on the next launch")
                }
            },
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
        initializer { SyncViewModel(importCoordinator, persistence, persistence, processScope) }
    }

    internal val reminderViewModelFactory = viewModelFactory {
        initializer { ReminderViewModel(reminderEngine, processScope) }
    }

    internal val taskViewModelFactory = viewModelFactory {
        initializer { TaskViewModel(persistence, taskEngine, clock, reminderEngine, processScope) }
    }
}
