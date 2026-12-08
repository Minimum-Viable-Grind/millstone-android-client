package com.minimumviablegrind.millstone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.EventCategory
import com.minimumviablegrind.millstone.events.ExportState

@Composable
internal fun ExportSettings(viewModel: SyncViewModel) {
    val preferences by viewModel.exportPreferences.collectAsStateWithLifecycle()
    val failed by viewModel.exportSettingsFailed.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.export_new_events), style = MaterialTheme.typography.titleLarge)
        if (failed) Text(stringResource(R.string.export_settings_failed), color = MaterialTheme.colorScheme.error)
        preferences?.let { export ->
            for (category in EventCategory.entries) {
                val label = stringResource(category.exportLabel)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Switch(
                        checked = export.isEnabled(category),
                        onCheckedChange = { viewModel.setExportCategory(category, it) },
                        modifier = Modifier.semantics { contentDescription = label },
                    )
                }
            }
        }
    }
}

@Composable
internal fun OutboxSummary(viewModel: SyncViewModel) {
    val status by viewModel.exportStatus.collectAsStateWithLifecycle()
    val label = when (status.state) {
        ExportState.Checking -> R.string.export_checking
        ExportState.Current -> R.string.export_current
        ExportState.Writing -> R.string.export_writing
        ExportState.FolderRequired -> R.string.export_folder_required
        ExportState.Blocked -> R.string.export_blocked
    }
    Text(stringResource(R.string.export_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(label))
    if (status.pendingDays > 0) {
        Text(pluralStringResource(R.plurals.export_pending, status.pendingDays, status.pendingDays))
    }
    status.lastSuccess?.let { Text(stringResource(R.string.export_last_success, localDateTime(it))) }
    if (status.state == ExportState.Blocked) {
        status.problemCode?.let { Text(stringResource(R.string.export_problem_code, it)) }
        OutlinedButton(onClick = viewModel::retryExport) { Text(stringResource(R.string.export_retry)) }
    }
}

private val EventCategory.exportLabel get() = when (this) {
    EventCategory.Task -> R.string.export_task
    EventCategory.Reminder -> R.string.export_reminder
    EventCategory.Script -> R.string.export_script
    EventCategory.Sync -> R.string.export_sync
    EventCategory.App -> R.string.export_app
    EventCategory.Device -> R.string.export_device
}
