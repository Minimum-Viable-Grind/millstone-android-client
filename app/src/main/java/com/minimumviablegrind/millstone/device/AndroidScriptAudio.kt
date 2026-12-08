package com.minimumviablegrind.millstone.device

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import com.minimumviablegrind.millstone.automation.AudioPlaybackAction
import com.minimumviablegrind.millstone.automation.PlatformActionResult
import com.minimumviablegrind.millstone.sync.AssetDirectory
import com.minimumviablegrind.millstone.sync.AssetReader
import com.minimumviablegrind.millstone.sync.AssetUnavailable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

internal class AndroidScriptAudio(
    private val context: Context,
    private val assets: AssetReader,
    private val visible: StateFlow<Boolean>,
    private val processScope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val report: (String) -> Unit,
) : AudioPlaybackAction {
    private val slot = Mutex()

    override suspend fun play(treeUri: String, filename: String): PlatformActionResult {
        if (!visible.value) return denied("audio_requires_visible_activity")
        val started = CompletableDeferred<PlatformActionResult>()
        val work = processScope.launch(io) {
            if (!slot.tryLock()) {
                started.complete(denied("audio_busy"))
                return@launch
            }
            try {
                playVisible(treeUri, filename, started)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: AssetUnavailable) {
                started.complete(denied(problem.code))
            } catch (_: SecurityException) {
                started.complete(denied("audio_not_allowed"))
            } catch (_: IOException) {
                started.complete(denied("audio_unreadable"))
            } catch (_: RuntimeException) {
                started.complete(denied("audio_playback_failed"))
            } finally {
                slot.unlock()
            }
        }
        work.invokeOnCompletion { started.complete(denied("audio_interrupted")) }
        try {
            return withTimeoutOrNull(1_250) { started.await() } ?: run {
                work.cancel()
                denied("audio_start_timeout")
            }
        } catch (cancelled: CancellationException) {
            work.cancel()
            throw cancelled
        }
    }

    private suspend fun playVisible(
        treeUri: String,
        filename: String,
        started: CompletableDeferred<PlatformActionResult>,
    ) = coroutineScope {
        val owner = this
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            visible.first { !it }
            owner.cancel()
        }
        try {
            ensureActive()
            val audio = context.getSystemService(AudioManager::class.java)
            val error = audio?.let { policyFailure(it) }
            if (audio == null || error != null) {
                started.complete(denied(error ?: "audio_unsupported"))
                return@coroutineScope
            }
            val bytes = assets.read(treeUri, AssetDirectory.Sounds, filename, MAX_BYTES)
            val player = MediaPlayer()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(ATTRIBUTES)
                .setOnAudioFocusChangeListener { if (it < 0) owner.cancel() }
                .build()
            var focusGranted = false
            var playbackStarted = false
            val prepared = CompletableDeferred<Boolean>()
            val finished = CompletableDeferred<Boolean>()
            try {
                player.setAudioAttributes(ATTRIBUTES)
                setSource(player, bytes)
                player.setOnPreparedListener { prepared.complete(true) }
                player.setOnCompletionListener { finished.complete(true) }
                player.setOnErrorListener { _, _, _ ->
                    prepared.complete(false)
                    finished.complete(false)
                    true
                }
                player.prepareAsync()
                if (!prepared.await()) {
                    started.complete(denied("invalid_audio"))
                    return@coroutineScope
                }
                val tracks = player.trackInfo
                if (tracks.none { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } ||
                    tracks.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO }
                ) {
                    started.complete(denied("invalid_audio"))
                    return@coroutineScope
                }
                val duration = player.duration
                if (duration !in 1..MAX_DURATION) {
                    started.complete(denied("audio_duration_exceeded"))
                    return@coroutineScope
                }
                ensureActive()
                val afterPrepare = policyFailure(audio)
                if (afterPrepare != null) {
                    started.complete(denied(afterPrepare))
                    return@coroutineScope
                }
                focusGranted = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!focusGranted) {
                    started.complete(denied("audio_focus_denied"))
                    return@coroutineScope
                }
                ensureActive()
                if (!visible.value) {
                    started.complete(denied("audio_requires_visible_activity"))
                    return@coroutineScope
                }
                player.start()
                if (!player.isPlaying) {
                    started.complete(denied("audio_start_rejected"))
                    return@coroutineScope
                }
                playbackStarted = true
                started.complete(PlatformActionResult.Applied)
                report("Script audio playback started")
                when (withTimeoutOrNull(duration + 1_000L) { finished.await() }) {
                    true -> Unit
                    false -> report("Script audio playback failed after start")
                    null -> report("Script audio reached its playback limit")
                }
            } finally {
                try {
                    player.release()
                } finally {
                    if (focusGranted) audio.abandonAudioFocusRequest(focus)
                    if (playbackStarted) report("Script audio playback stopped")
                }
            }
        } finally {
            watch.cancel()
        }
    }

    private fun setSource(player: MediaPlayer, bytes: ByteArray) {
        val file = File.createTempFile("millstone-audio-", ".tmp", context.cacheDir)
        try {
            file.writeBytes(bytes)
            file.inputStream().use { player.setDataSource(it.fd) }
        } finally {
            file.delete()
        }
    }

    private fun policyFailure(audio: AudioManager): String? {
        if (!visible.value) return "audio_requires_visible_activity"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return "audio_policy_unavailable"
        val mediaAllowed = when (manager.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY ->
                manager.consolidatedNotificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA != 0
            else -> false
        }
        if (!mediaAllowed) return "audio_blocked_by_dnd"
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
            return "audio_muted"
        }
        return null
    }

    private fun denied(code: String) = PlatformActionResult.Unavailable(code)

    private companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        const val MAX_DURATION = 30_000
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}
