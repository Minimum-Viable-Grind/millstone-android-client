package com.minimumviablegrind.millstone.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.reminder.ReminderToken
import com.minimumviablegrind.millstone.reminder.token
import com.minimumviablegrind.millstone.task.TaskAction
import java.util.UUID

class ReminderActivity : ComponentActivity() {
    private val viewModel by viewModels<ReminderViewModel> {
        (application as MillstoneApplication).reminderViewModelFactory
    }
    private val tasks by viewModels<TaskViewModel> {
        (application as MillstoneApplication).taskViewModelFactory
    }
    private var target by mutableStateOf<ReminderToken?>(null)
    private var fullScreen by mutableStateOf(false)
    private var resumed by mutableStateOf(false)
    private var locked by mutableStateOf(true)
    private var verifiedTarget by mutableStateOf<ReminderToken?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readTarget(intent)
        enableEdgeToEdge()
        setContent {
            val board by viewModel.board.collectAsStateWithLifecycle()
            val taskBoard by tasks.board.collectAsStateWithLifecycle()
            val live = taskBoard?.getOrNull()?.live.orEmpty()
            val busy by tasks.busy.collectAsStateWithLifecycle()
            val failed by tasks.failed.collectAsStateWithLifecycle()
            RefreshRemindersWhenDue(board, resumed, viewModel::refresh)
            val current = board.active?.takeIf { it.token == target }
            val session = live.firstOrNull { it.session.occurrenceId == current?.occurrenceId }
            val now = rememberSessionClock(
                tasks, resumed && !locked, session?.takeIf { it.session.status == SessionStatus.Running },
            )
            LaunchedEffect(resumed, target) {
                val request = target
                if (request != null && resumed && viewModel.confirmLaunch() && target == request) {
                    verifiedTarget = request
                }
            }
            LaunchedEffect(board.loaded, current?.token, target, verifiedTarget) {
                if (target == null || (board.loaded && verifiedTarget == target && current == null)) finish()
            }
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) {
                if (current == null) Text(stringResource(R.string.reminder_generic))
                else ReminderPanel(
                    current, board.activeEntry, resumed, locked, window, viewModel::shown, viewModel::act,
                    ReminderTaskControls(
                        session, now, busy, failed,
                        { tasks.act(TaskAction.StartFromReminder(it), ::openActiveTask) },
                        { tasks.act(it) },
                    ),
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readTarget(intent)
        viewModel.refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refreshKeyguard()
        viewModel.setVisible(true)
    }

    override fun onPause() {
        resumed = false
        viewModel.setVisible(false)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        refreshKeyguard()
    }

    private fun refreshKeyguard() {
        locked = shouldRedactReminder()
    }

    private fun openActiveTask() {
        if (isFinishing || isDestroyed || !resumed) return
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.OPEN_ACTIVE, true))
        finish()
    }

    private fun readTarget(intent: Intent) {
        verifiedTarget = null
        val segments = intent.data?.pathSegments.orEmpty()
        target = if (segments.size == 3) {
            val id = try { UUID.fromString(segments[0]) } catch (_: IllegalArgumentException) { null }
            val attempt = segments[1].toIntOrNull()?.takeIf { it > 0 }
            if (id != null && attempt != null) ReminderToken(id, attempt) else null
        } else null
        fullScreen = target != null && segments.lastOrNull() == "full"
        setShowWhenLocked(fullScreen)
        setTurnScreenOn(fullScreen)
    }

    internal companion object {
        fun openIntent(context: Context, token: ReminderToken, fullScreen: Boolean): Intent =
            Intent(context, ReminderActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(
                    Uri.Builder().scheme("millstone").authority("reminder")
                        .appendPath(token.id.toString()).appendPath(token.attempt.toString())
                        .appendPath(if (fullScreen) "full" else "normal").build(),
                )
    }
}

internal fun Context.shouldRedactReminder(): Boolean {
    val keyguard = getSystemService(KeyguardManager::class.java) ?: return true
    return keyguard.isKeyguardLocked || keyguard.isDeviceLocked
}
