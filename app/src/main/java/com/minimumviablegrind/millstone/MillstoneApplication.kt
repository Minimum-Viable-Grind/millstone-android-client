package com.minimumviablegrind.millstone

import android.app.Application
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.minimumviablegrind.millstone.clock.AndroidMillstoneClock
import com.minimumviablegrind.millstone.data.MillstoneDatabase
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.nativebridge.JniNativeSmokeCheck
import com.minimumviablegrind.millstone.ui.LauncherViewModel
import kotlinx.coroutines.Dispatchers

class MillstoneApplication : Application() {
    private val nativeSmokeCheck = JniNativeSmokeCheck(Dispatchers.IO.limitedParallelism(1))

    internal val persistence by lazy { RoomPersistence(MillstoneDatabase.open(this)) }
    internal val clock: MillstoneClock by lazy { AndroidMillstoneClock(contentResolver, Dispatchers.IO) }

    internal val launcherViewModelFactory = viewModelFactory {
        initializer { LauncherViewModel(nativeSmokeCheck) }
    }
}
