package com.minimumviablegrind.millstone.ui

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.reminder.AlarmAccuracy
import com.minimumviablegrind.millstone.reminder.NoticeIssue
import com.minimumviablegrind.millstone.reminder.ReminderAction
import com.minimumviablegrind.millstone.reminder.ReminderBoard
import com.minimumviablegrind.millstone.reminder.ReminderToken
import com.minimumviablegrind.millstone.reminder.token
import com.minimumviablegrind.millstone.task.SessionDetails
import com.minimumviablegrind.millstone.task.TaskAction
import com.minimumviablegrind.millstone.task.trackedTime
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

@Composable
internal fun RefreshRemindersWhenDue(board: ReminderBoard, resumed: Boolean, refresh: () -> Unit) {
    val wake = listOfNotNull(board.upcoming.firstOrNull()?.dueAt, board.active?.timeoutAt).minOrNull()
    LaunchedEffect(resumed, wake) {
        if (resumed && wake != null) {
            delay((wake.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(1))
            refresh()
        }
    }
}

@Composable
internal fun ReminderPanel(
    reminder: ReminderInstance,
    entry: ImportedEntry?,
    resumed: Boolean,
    redact: Boolean,
    window: Window,
    onShown: (ReminderToken) -> Unit,
    onAction: (ReminderToken, ReminderAction) -> Unit,
    task: ReminderTaskControls? = null,
) {
    val token = reminder.token
    LaunchedEffect(token, resumed) { if (resumed) onShown(token) }
    BackHandler(enabled = reminder.options.acknowledge) {}
    DisposableEffect(window, reminder.options.fullscreen, resumed, token) {
        if (reminder.options.fullscreen && resumed) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val actionsEnabled = reminder.status == ReminderStatus.Presented
    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    if (redact) stringResource(R.string.reminder_generic) else reminder.title,
                    style = MaterialTheme.typography.headlineLarge,
                )
                if (!redact && entry != null && entry.headingPath.isNotEmpty()) {
                    Text(entry.headingPath.joinToString(" › "))
                }
                Text(stringResource(R.string.reminder_scheduled, localDateTime(reminder.originalDueAt)))
                if (reminder.dueAt != reminder.originalDueAt) {
                    Text(stringResource(R.string.reminder_effective, localDateTime(reminder.dueAt)))
                }
                if (!redact && entry != null) {
                    ExpectedTime(task?.session?.session?.expectedDuration ?: entry.expectedDuration)
                    task?.session?.let { ElapsedTime(it.intervals.trackedTime(task.now)) }
                    DefinitionDescription(entry)
                }
            }
            if (task != null && entry != null && reminder.occurrenceId != null) item {
                val label = when {
                    redact -> R.string.task_start
                    task.session?.session?.status == SessionStatus.Running -> R.string.task_open_active
                    task.session?.session?.status == SessionStatus.Paused -> R.string.task_resume
                    else -> R.string.task_start
                }
                Button(
                    onClick = { task.start(token) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = actionsEnabled && !task.busy,
                ) { Text(stringResource(label)) }
                if (!redact) task.session?.let {
                    SessionButtons(it, task.busy || !actionsEnabled, task.act, resumeInPrimaryAction = true)
                }
                if (task.failed) Text(stringResource(R.string.task_action_failed), color = MaterialTheme.colorScheme.error)
            }
            item {
                Button(
                    onClick = { onAction(token, ReminderAction.Acknowledge) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = actionsEnabled,
                ) { Text(stringResource(R.string.reminder_acknowledge)) }
            }
            items(reminder.options.snooze) { delay ->
                OutlinedButton(
                    onClick = { onAction(token, ReminderAction.Snooze(delay)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = actionsEnabled,
                ) { Text(stringResource(R.string.reminder_snooze, elapsedLabel(delay))) }
            }
            if (!reminder.options.acknowledge) {
                item {
                    OutlinedButton(
                        onClick = { onAction(token, ReminderAction.Dismiss) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = actionsEnabled,
                    ) { Text(stringResource(R.string.reminder_dismiss)) }
                }
            }
        }
    }
}

internal data class ReminderTaskControls(
    val session: SessionDetails?,
    val now: ClockReading?,
    val busy: Boolean,
    val failed: Boolean,
    val start: (ReminderToken) -> Unit,
    val act: (TaskAction) -> Unit,
)

internal enum class ReminderPermission { Notifications, NotificationSettings, Exact, FullScreen, Dnd }

@Composable
internal fun ReminderPermissionSettings(board: ReminderBoard, onOpen: (ReminderPermission) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.reminder_permissions), style = MaterialTheme.typography.titleLarge)
        NoticeState(board)
        Text(stringResource(
            if (board.permissions.notifications) R.string.reminder_notifications_enabled else R.string.reminder_notifications_blocked,
        ))
        if (!board.permissions.notifications) {
            OutlinedButton(onClick = { onOpen(ReminderPermission.Notifications) }) {
                Text(stringResource(R.string.reminder_notification_request))
            }
        }
        OutlinedButton(onClick = { onOpen(ReminderPermission.NotificationSettings) }) {
            Text(stringResource(R.string.reminder_notification_settings))
        }
        Text(stringResource(
            if (board.permissions.fullScreen) R.string.reminder_full_enabled else R.string.reminder_full_unavailable,
        ))
        OutlinedButton(onClick = { onOpen(ReminderPermission.FullScreen) }) {
            Text(stringResource(R.string.reminder_full_settings))
        }
        Text(stringResource(if (board.permissions.dndAccess) R.string.reminder_dnd_enabled else R.string.reminder_dnd_limited))
        OutlinedButton(onClick = { onOpen(ReminderPermission.Dnd) }) {
            Text(stringResource(R.string.reminder_dnd_settings))
        }
        OutlinedButton(onClick = { onOpen(ReminderPermission.Exact) }) {
            Text(stringResource(R.string.reminder_exact_settings))
        }
    }
}

@Composable
internal fun ReminderDashboard(
    board: ReminderBoard,
    running: SessionDetails?,
    now: ClockReading?,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            if (running == null) Text(stringResource(R.string.task_none_running))
            else SessionSummary(running, now)
            NoticeState(board)
        }
        if (board.queued.isNotEmpty()) {
            item { Text(stringResource(R.string.reminder_queued, board.queued.size)) }
            items(board.queued) { Text(it.title) }
        }
        item { Text(stringResource(R.string.reminder_upcoming), style = MaterialTheme.typography.titleMedium) }
        if (board.upcoming.isEmpty()) item { Text(stringResource(R.string.reminder_no_upcoming)) }
        items(board.upcoming, key = { it.id.toString() }) {
            Column {
                Text(it.title)
                Text(localDateTime(it.dueAt), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun NoticeState(board: ReminderBoard) {
    if (!board.loaded) return
    val accuracy = when (board.accuracy) {
        AlarmAccuracy.Exact -> R.string.reminder_exact_enabled
        AlarmAccuracy.Inexact -> R.string.reminder_inexact
        AlarmAccuracy.Failed -> R.string.reminder_alarm_failed
    }
    Text(stringResource(accuracy))
    val problem = when (board.noticeIssue) {
        NoticeIssue.NotificationsUnavailable -> R.string.reminder_notifications_blocked
        NoticeIssue.ChannelUnavailable -> R.string.reminder_channel_blocked
        NoticeIssue.FullScreenUnavailable -> R.string.reminder_full_unavailable
        null -> null
    }
    if (problem != null) Text(stringResource(problem), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun elapsedLabel(duration: Duration): String {
    val hours = duration.toHours()
    val minutes = duration.toMinutesPart()
    val seconds = duration.toSecondsPart()
    return listOfNotNull(
        hours.takeIf { it > 0 }?.let { stringResource(R.string.reminder_hours, it) },
        minutes.takeIf { it > 0 }?.let { stringResource(R.string.reminder_minutes, it) },
        seconds.takeIf { it > 0 }?.let { stringResource(R.string.reminder_seconds, it) },
    ).joinToString(" ").ifEmpty { stringResource(R.string.reminder_seconds, 0L) }
}

internal fun localDateTime(instant: Instant): String = instant.atZone(ZoneId.systemDefault()).format(DATE_TIME)

internal val DATE_TIME = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
