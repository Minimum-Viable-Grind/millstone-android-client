package com.minimumviablegrind.millstone.reminder

import android.app.NotificationManager
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import androidx.core.net.toUri
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.SettingsRepository
import com.minimumviablegrind.millstone.sync.SharedTree
import com.minimumviablegrind.millstone.sync.named
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

internal class AndroidForegroundAlerts(
    private val context: Context,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val storage: SharedTree,
    private val settings: SettingsRepository,
) : ForegroundAlerts {
    private var playback: Job? = null

    @Synchronized
    override fun play(reminder: ReminderInstance) {
        val previous = playback
        previous?.cancel()
        playback = scope.launch(dispatcher) {
            previous?.join()
            try {
                alert(reminder)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneAlert", "Could not play the active reminder alert")
            }
        }
    }

    @Synchronized
    override fun stop() {
        playback?.cancel()
    }

    private suspend fun alert(reminder: ReminderInstance) {
        val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val filter = notifications.currentInterruptionFilter
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_ALARMS
        ) {
            Log.i("MillstoneAlert", "Foreground alert audio and vibration deferred to DND policy")
            return
        }
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        val owner = currentCoroutineContext().job
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(reminderAudioAttributes())
            .setOnAudioFocusChangeListener { if (it < 0) owner.cancel() }
            .build()
        var acquired = false
        var vibrating = false
        try {
            owner.ensureActive()
            if (reminder.options.vibrate && vibrator?.hasVibrator() == true) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(350, VibrationEffect.DEFAULT_AMPLITUDE),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
                )
                vibrating = true
            }
            acquired = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!acquired) {
                Log.i("MillstoneAlert", "Audio focus denied for foreground reminder")
                if (vibrating) kotlinx.coroutines.delay(350)
                return
            }
            val selected = soundUri(reminder.options.sound)
            val default = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            if (selected == null || !playFile(selected, reminder.options.soundRepeat)) {
                if (reminder.options.sound != "default") Log.i("MillstoneAlert", "Using default reminder sound")
                playFile(default, reminder.options.soundRepeat)
            }
        } finally {
            if (vibrating) vibrator?.cancel()
            if (acquired) audio.abandonAudioFocusRequest(focus)
        }
    }

    private suspend fun soundUri(sound: String): Uri? {
        if (sound == "default") return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val parts = sound.split('/')
        if (parts.any { it.isBlank() || it == "." || it == ".." } ||
            sound.any { it == '\\' || it == ':' || it.isISOControl() }
        ) return null
        return try {
            val tree = settings.settings().preferences.storageTreeUri ?: return null
            val root = storage.root(tree)
            var document = storage.children(root).named("sounds") ?: return null
            for (part in parts) {
                if (!document.directory) return null
                document = storage.children(document).named(part) ?: return null
            }
            document.takeUnless { it.directory }?.uri?.toUri()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun playFile(uri: Uri, loop: Boolean): Boolean {
        val player = MediaPlayer()
        val finished = CompletableDeferred<Boolean>()
        return try {
            player.setAudioAttributes(reminderAudioAttributes())
            player.setDataSource(context, uri)
            player.isLooping = loop
            player.setOnCompletionListener { finished.complete(true) }
            player.setOnErrorListener { _, _, _ -> finished.complete(false); true }
            player.prepare()
            currentCoroutineContext().ensureActive()
            player.start()
            Log.i("MillstoneAlert", "Foreground reminder playback started")
            finished.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            player.release()
        }
    }
}
