package com.minimumviablegrind.millstone

import android.app.Application
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.minimumviablegrind.millstone.nativebridge.JniNativeSmokeCheck
import com.minimumviablegrind.millstone.ui.LauncherViewModel
import kotlinx.coroutines.Dispatchers

class MillstoneApplication : Application() {
    private val nativeSmokeCheck = JniNativeSmokeCheck(Dispatchers.IO.limitedParallelism(1))

    internal val launcherViewModelFactory = viewModelFactory {
        initializer { LauncherViewModel(nativeSmokeCheck) }
    }
}
