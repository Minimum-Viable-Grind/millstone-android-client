package com.minimumviablegrind.millstone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.InvocationKind
import com.minimumviablegrind.millstone.domain.InvocationStatus

@Composable
internal fun AutomationScreen(viewModel: AutomationViewModel) {
    val board by viewModel.board.collectAsStateWithLifecycle()
    val failed by viewModel.failed.collectAsStateWithLifecycle()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        item {
            AutomationSwitch(stringResource(R.string.automation_enable), board.enabled, viewModel::setGlobal)
            if (!board.folderSelected) Text(stringResource(R.string.automation_choose_root))
            if (failed) Text(stringResource(R.string.automation_update_failed), color = MaterialTheme.colorScheme.error)
        }
        if (board.scripts.isEmpty()) item { Text(stringResource(R.string.automation_empty)) }
        items(board.scripts, key = { it.filename }) { script ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AutomationSwitch(script.filename, script.enabled) { viewModel.setScript(script.filename, it) }
                if (script.fingerprint == null) Text(stringResource(R.string.automation_missing))
                else if (!script.referenced) Text(stringResource(R.string.automation_unused))
                if (script.subscriptions.isNotEmpty()) {
                    Text(stringResource(R.string.automation_subscriptions), style = MaterialTheme.typography.titleSmall)
                    script.subscriptions.forEach { Text(it.wireName) }
                }
                script.invocation?.let { invocation ->
                    val kind = stringResource(when (invocation.kind) {
                        InvocationKind.Registration -> R.string.automation_registration
                        InvocationKind.Scheduled -> R.string.automation_scheduled
                        InvocationKind.Unscheduled -> R.string.automation_import
                        InvocationKind.Callback -> R.string.automation_callback
                    })
                    val status = stringResource(when (invocation.status) {
                        InvocationStatus.Running -> R.string.automation_running
                        InvocationStatus.Completed -> R.string.automation_completed
                        InvocationStatus.Failed -> R.string.automation_failed
                        InvocationStatus.Interrupted -> R.string.automation_interrupted
                    })
                    Text(stringResource(R.string.automation_outcome, kind, status))
                    Text(localDateTime(invocation.finishedAt ?: invocation.startedAt), style = MaterialTheme.typography.bodySmall)
                    invocation.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun AutomationSwitch(label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, Modifier.weight(1f))
        Switch(enabled, onChange, Modifier.semantics { contentDescription = label })
    }
}
