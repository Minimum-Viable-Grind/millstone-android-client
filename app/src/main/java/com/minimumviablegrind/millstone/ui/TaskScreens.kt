package com.minimumviablegrind.millstone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventCategory
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.domain.TodoState
import com.minimumviablegrind.millstone.task.SessionDetails
import com.minimumviablegrind.millstone.task.TaskAction
import com.minimumviablegrind.millstone.task.TaskBoard
import com.minimumviablegrind.millstone.task.TrackedTime
import com.minimumviablegrind.millstone.task.trackedTime
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun rememberSessionClock(viewModel: TaskViewModel, resumed: Boolean, running: SessionDetails?): ClockReading? {
    var reading by remember(running?.session?.id) { mutableStateOf<ClockReading?>(null) }
    LaunchedEffect(resumed, running) {
        if (resumed && running != null) {
            while (true) {
                reading = viewModel.readClock()
                delay(1_000)
            }
        }
    }
    return reading
}

@Composable
internal fun TaskAgenda(board: TaskBoard, busy: Boolean, onAction: (TaskAction) -> Unit) {
    val sessions = board.live.associateBy { it.session.occurrenceId }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        if (board.agenda.isEmpty()) item { Text(stringResource(R.string.task_agenda_empty)) }
        items(board.agenda, key = { "${it.definition.sourceFilename}:${it.definition.line}" }) { item ->
            val definition = item.definition
            val occurrence = item.occurrence
            val session = occurrence?.let { sessions[it.id] }
            Column {
                Text(definition.title, style = MaterialTheme.typography.titleMedium)
                if (definition.headingPath.isNotEmpty()) Text(definition.headingPath.joinToString(" › "))
                (occurrence?.originalScheduledLocal ?: definition.schedule?.localTime)?.let {
                    Text(it.format(DATE_TIME))
                }
                val status = when {
                    !definition.enabled -> R.string.task_disabled
                    definition.todo == TodoState.Done || occurrence?.status == OccurrenceStatus.Completed -> R.string.task_completed
                    session != null -> sessionStatus(session.session.status)
                    occurrence != null -> R.string.task_open
                    else -> R.string.task_read_only
                }
                Text(stringResource(status))
                ExpectedTime(definition.expectedDuration)
                DefinitionDescription(definition)
                if (occurrence?.status == OccurrenceStatus.Open) {
                    if (session == null) {
                        TaskButtons(busy, onAction,
                            R.string.task_start to TaskAction.Start(occurrence.id),
                            R.string.task_complete to TaskAction.Complete(occurrence.id),
                        )
                    } else {
                        SessionButtons(session, busy, onAction)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ActiveTasks(board: TaskBoard, now: ClockReading?, busy: Boolean, onAction: (TaskAction) -> Unit) {
    val ordered = board.live.sortedBy { it.session.status }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        if (ordered.isEmpty()) item { Text(stringResource(R.string.task_active_empty)) }
        items(ordered, key = { it.session.id.toString() }) {
            SessionSummary(it, now)
            SessionButtons(it, busy, onAction)
        }
    }
}

@Composable
internal fun TaskHistoryScreen(viewModel: TaskViewModel) {
    var limit by rememberSaveable { mutableIntStateOf(30) }
    var category by rememberSaveable { mutableStateOf<EventCategory?>(null) }
    val result by remember(limit, category) { viewModel.history(limit, category) }.collectAsStateWithLifecycle(initialValue = null)
    val history = result?.getOrNull()
    if (history == null) {
        Text(stringResource(if (result == null) R.string.task_loading else R.string.task_load_failed))
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        item { Text(stringResource(R.string.task_history_sessions), style = MaterialTheme.typography.titleLarge) }
        if (history.sessions.isEmpty()) item { Text(stringResource(R.string.task_history_empty_sessions)) }
        items(history.sessions, key = { it.session.id.toString() }) {
            SessionSummary(it, null)
            Text(localDateTime(it.session.startedAt), style = MaterialTheme.typography.bodySmall)
        }
        item {
            Text(stringResource(R.string.task_history_events), style = MaterialTheme.typography.titleLarge)
            EventCategoryFilter(category) {
                category = it
                limit = 30
            }
        }
        if (history.events.isEmpty()) item { Text(stringResource(R.string.task_history_empty_events)) }
        items(history.events, key = { it.sequence }) {
            Text(it.event.type.wireName, style = MaterialTheme.typography.titleSmall)
            val subject = (it.event.data["title"] as? JsonPrimitive)?.content ?: it.event.correlation.scriptFilename
            if (subject != null) Text(subject)
            Text(localDateTime(it.event.timestamp), style = MaterialTheme.typography.bodySmall)
        }
        if (history.hasMore) item {
            OutlinedButton(onClick = { limit += 30 }) { Text(stringResource(R.string.task_history_older)) }
        }
    }
}

@Composable
private fun EventCategoryFilter(category: EventCategory?, onSelect: (EventCategory?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(onClick = { expanded = true }) {
            Text(stringResource(R.string.task_history_filter, stringResource(category?.label ?: R.string.task_history_all)))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (option in listOf(null) + EventCategory.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(option?.label ?: R.string.task_history_all)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
internal fun SessionSummary(details: SessionDetails, now: ClockReading?) {
    Text(details.session.title, style = MaterialTheme.typography.titleMedium)
    Text(stringResource(sessionStatus(details.session.status)))
    if (details.archived) Text(stringResource(R.string.task_archived))
    ElapsedTime(details.intervals.trackedTime(now))
    ExpectedTime(details.session.expectedDuration)
}

@Composable
internal fun ElapsedTime(time: TrackedTime) {
    Text(stringResource(R.string.task_elapsed, elapsedLabel(Duration.ofMillis(time.millis))))
    if (time.estimated) Text(stringResource(R.string.task_estimated), style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun ExpectedTime(expected: Duration?) {
    expected?.let { Text(stringResource(R.string.reminder_expected, elapsedLabel(it))) }
}

@Composable
internal fun DefinitionDescription(entry: ImportedEntry) {
    if (entry.description.isBlank()) return
    var expanded by rememberSaveable(entry.sourceFilename, entry.line) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.task_hide_description else R.string.task_show_description))
    }
    if (expanded) Text(entry.description)
}

@Composable
internal fun SessionButtons(
    details: SessionDetails,
    busy: Boolean,
    onAction: (TaskAction) -> Unit,
    resumeInPrimaryAction: Boolean = false,
) {
    val session = details.session
    val main = when {
        session.status == SessionStatus.Running -> R.string.task_pause to TaskAction.Pause(session.id)
        !details.archived && !resumeInPrimaryAction -> R.string.task_resume to TaskAction.Resume(session.id)
        else -> null
    }
    TaskButtons(busy, onAction, main,
        R.string.task_stop to TaskAction.Stop(session.id),
        R.string.task_complete to TaskAction.Complete(session.occurrenceId),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskButtons(
    busy: Boolean,
    onAction: (TaskAction) -> Unit,
    main: Pair<Int, TaskAction>?,
    vararg secondary: Pair<Int, TaskAction>,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        main?.let { (label, action) ->
            Button(onClick = { onAction(action) }, enabled = !busy) { Text(stringResource(label)) }
        }
        secondary.forEach { (label, action) ->
            OutlinedButton(onClick = { onAction(action) }, enabled = !busy) { Text(stringResource(label)) }
        }
    }
}

private fun sessionStatus(status: SessionStatus): Int = when (status) {
    SessionStatus.Running -> R.string.task_running
    SessionStatus.Paused -> R.string.task_paused
    SessionStatus.Stopped -> R.string.task_stopped
    SessionStatus.Completed -> R.string.task_completed
}
