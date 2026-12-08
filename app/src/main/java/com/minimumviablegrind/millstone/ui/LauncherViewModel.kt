package com.minimumviablegrind.millstone.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.minimumviablegrind.millstone.nativebridge.NativeSmokeCheck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class NativeCheckState {
    Checking,
    Ready,
    Unavailable,
}

internal class LauncherViewModel(nativeSmokeCheck: NativeSmokeCheck) : ViewModel() {
    private val mutableNativeState = MutableStateFlow(NativeCheckState.Checking)
    val nativeState = mutableNativeState.asStateFlow()

    init {
        viewModelScope.launch {
            mutableNativeState.value = if (nativeSmokeCheck.isReady()) {
                NativeCheckState.Ready
            } else {
                NativeCheckState.Unavailable
            }
        }
    }
}
