package com.minimumviablegrind.millstone.nativebridge

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal fun interface NativeSmokeCheck {
    suspend fun isReady(): Boolean
}

internal class JniNativeSmokeCheck(
    private val dispatcher: CoroutineDispatcher,
) : NativeSmokeCheck {
    override suspend fun isReady(): Boolean = withContext(dispatcher) {
        try {
            val version = NativeSmokeBridge.protocolVersion()
            if (version != EXPECTED_PROTOCOL_VERSION) {
                Log.e(TAG, "Unexpected native smoke protocol version: $version")
            }
            version == EXPECTED_PROTOCOL_VERSION
        } catch (error: LinkageError) {
            Log.e(TAG, "Unable to load or call the native smoke library", error)
            false
        }
    }

    private companion object {
        const val EXPECTED_PROTOCOL_VERSION = 1
        const val TAG = "MillstoneNative"
    }
}

private object NativeSmokeBridge {
    init {
        System.loadLibrary("millstone_smoke")
    }

    external fun protocolVersion(): Int
}
