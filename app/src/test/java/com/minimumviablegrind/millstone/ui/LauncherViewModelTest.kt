package com.minimumviablegrind.millstone.ui

import com.minimumviablegrind.millstone.nativebridge.NativeSmokeCheck
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LauncherViewModelTest {
    @Test
    fun staysCheckingUntilSmokeCheckCompletes() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val outcome = CompletableDeferred<Boolean>()
            val viewModel = LauncherViewModel(NativeSmokeCheck { outcome.await() })
            runCurrent()
            assertEquals(NativeCheckState.Checking, viewModel.nativeState.value)

            outcome.complete(true)
            runCurrent()
            assertEquals(NativeCheckState.Ready, viewModel.nativeState.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun reportsUnavailableWhenSmokeCheckFails() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val viewModel = LauncherViewModel(NativeSmokeCheck { false })
            runCurrent()
            assertEquals(NativeCheckState.Unavailable, viewModel.nativeState.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
