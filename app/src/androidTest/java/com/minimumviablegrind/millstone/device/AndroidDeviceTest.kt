package com.minimumviablegrind.millstone.device

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.automation.PlatformActionResult
import com.minimumviablegrind.millstone.sync.AssetDirectory
import com.minimumviablegrind.millstone.sync.AssetReader
import com.minimumviablegrind.millstone.sync.AssetUnavailable
import com.minimumviablegrind.millstone.ui.MainActivity
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun realObserverRegistersAndUnregistersDefaultNetworkOnCancellation() = runBlocking {
        val source = AndroidDeviceSignals(context) {}
        val baseline = CompletableDeferred<PowerState>()
        val observer = launch {
            source.observe().collect { (signal, _) ->
                if (signal is DeviceSignal.Power && signal.baseline) baseline.complete(signal.state)
            }
        }
        try {
            assertEquals(true, withTimeout(5_000) { source.observesNetwork.first { it != null } })
            assertNotNull(withTimeout(5_000) { baseline.await() })
        } finally {
            observer.cancelAndJoin()
        }
        assertEquals(false, source.observesNetwork.value)
    }

    @Test
    fun validatesImagesBeforeApplyingOnlyTheHomeScreenFlag() = runBlocking {
        val png = ByteArrayOutputStream().use { stream ->
            val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        var capability = WallpaperAccess.Allowed
        var whichApplied: Int? = null
        var reads = 0
        val adapter = AndroidHomeWallpaper(
            AssetReader { _, folder, filename, _ ->
                assertEquals(AssetDirectory.Wallpapers, folder)
                reads++
                when (filename) {
                    "broken.png" -> byteArrayOf(1)
                    "missing.png" -> throw AssetUnavailable("asset_not_found")
                    else -> png
                }
            },
            object : WallpaperBackend {
                override fun access() = capability
                override fun set(bitmap: Bitmap, which: Int): Int {
                    assertEquals(12, bitmap.width)
                    whichApplied = which
                    return 1
                }
            },
            Dispatchers.IO,
        )
        assertEquals(PlatformActionResult.Unavailable("invalid_wallpaper_image"), adapter.set("fixture", "broken.png"))
        assertEquals(PlatformActionResult.Unavailable("asset_not_found"), adapter.set("fixture", "missing.png"))
        assertEquals(null, whichApplied)
        assertEquals(PlatformActionResult.Applied, adapter.set("fixture", "home.png"))
        assertEquals(WallpaperManager.FLAG_SYSTEM, whichApplied)
        capability = WallpaperAccess.Denied
        assertEquals(PlatformActionResult.Unavailable("wallpaper_not_allowed"), adapter.set("fixture", "home.png"))
        assertEquals(3, reads)
    }

    @Test
    fun realWallpaperBackendReadsAccessAndLeavesBothWallpaperIdsIntactForInvalidAsset() = runBlocking {
        val manager = context.getSystemService(WallpaperManager::class.java)
        val backend = AndroidWallpaperBackend(context)
        val beforeSystem = manager?.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
        val beforeLock = manager?.getWallpaperId(WallpaperManager.FLAG_LOCK)
        val adapter = AndroidHomeWallpaper(AssetReader { _, _, _, _ -> byteArrayOf(1, 2, 3) }, backend, Dispatchers.IO)
        val expected = when (backend.access()) {
            WallpaperAccess.Allowed -> "invalid_wallpaper_image"
            WallpaperAccess.Unsupported -> "wallpaper_unsupported"
            WallpaperAccess.Denied -> "wallpaper_not_allowed"
        }
        assertEquals(PlatformActionResult.Unavailable(expected), adapter.set("fixture", "broken.png"))
        assertEquals(beforeSystem, manager?.getWallpaperId(WallpaperManager.FLAG_SYSTEM))
        assertEquals(beforeLock, manager?.getWallpaperId(WallpaperManager.FLAG_LOCK))
    }

    @Test
    fun scriptAudioRespectsVisibilityAndUsesRealMediaPlayerWhenAllowed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val visible = MutableStateFlow(false)
        val reportedStart = CompletableDeferred<Unit>()
        val reportedStop = CompletableDeferred<Unit>()
        val sound = waveform()
        var read = false
        val adapter = AndroidScriptAudio(
            context, AssetReader { _, kind, _, maximum ->
                assertEquals(AssetDirectory.Sounds, kind)
                assertTrue(sound.size < maximum)
                read = true
                sound
            }, visible, scope, Dispatchers.IO,
        ) { status ->
            if (status == "Script audio playback started") reportedStart.complete(Unit)
            if (status == "Script audio playback stopped") reportedStop.complete(Unit)
        }
        try {
            val denied = PlatformActionResult.Unavailable("audio_requires_visible_activity")
            assertEquals(denied, adapter.play("fixture", "test.wav"))
            assertFalse(read)
            ActivityScenario.launch(MainActivity::class.java).use {
                visible.value = true
                when (val result = adapter.play("fixture", "test.wav")) {
                    PlatformActionResult.Applied -> {
                        withTimeout(2_000) { reportedStart.await() }
                        visible.value = false
                        withTimeout(2_000) { reportedStop.await() }
                    }
                    is PlatformActionResult.Unavailable -> {
                        assertTrue(result.code, result.code in setOf("audio_muted", "audio_blocked_by_dnd", "audio_focus_denied"))
                        assertFalse(reportedStart.isCompleted)
                    }
                }
                visible.value = false
                assertEquals(denied, adapter.play("fixture", "test.wav"))
            }
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun waveform(): ByteArray {
        val rate = 16_000
        val samples = rate
        return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + samples * 2)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(rate)
            putInt(rate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(samples * 2)
            repeat(samples) { sample -> putShort((sin(2 * PI * 440 * sample / rate) * 800).toInt().toShort()) }
        }.array()
    }
}
