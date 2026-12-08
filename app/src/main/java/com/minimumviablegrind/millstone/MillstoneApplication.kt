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
import com.minimumviablegrind.millstone.sync.AndroidSharedTree
import com.minimumviablegrind.millstone.sync.ImportCoordinator
import com.minimumviablegrind.millstone.ui.LauncherViewModel
import com.minimumviablegrind.millstone.ui.SyncViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MillstoneApplication : Application() {
    private val nativeSmokeCheck = JniNativeSmokeCheck(Dispatchers.IO.limitedParallelism(1))

    internal val persistence by lazy { RoomPersistence(MillstoneDatabase.open(this)) }
    internal val clock: MillstoneClock by lazy { AndroidMillstoneClock(contentResolver, Dispatchers.IO) }
    internal val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val importCoordinator by lazy {
        ImportCoordinator(
            AndroidSharedTree(contentResolver, Dispatchers.IO), persistence, persistence, persistence, clock,
            reportError = { Log.w("MillstoneImport", it) },
        )
    }

    internal val launcherViewModelFactory = viewModelFactory {
        initializer { LauncherViewModel(nativeSmokeCheck) }
    }

    internal val syncViewModelFactory = viewModelFactory {
        initializer { SyncViewModel(importCoordinator, persistence, persistence, processScope) }
    }
}
