package com.minimumviablegrind.millstone.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.ImportStatus

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<LauncherViewModel> {
        (application as MillstoneApplication).launcherViewModelFactory
    }
    private val syncViewModel by viewModels<SyncViewModel> {
        (application as MillstoneApplication).syncViewModelFactory
    }
    private val folderPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val uri = data?.data
            if (uri != null) {
                syncViewModel.selectRoot(uri.toString(), data.flags and ACCESS_FLAGS == ACCESS_FLAGS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sync = syncViewModel
        enableEdgeToEdge()
        setContent {
            val nativeState by viewModel.nativeState.collectAsStateWithLifecycle()
            val root by sync.root.collectAsStateWithLifecycle()
            val status by sync.sync.collectAsStateWithLifecycle()
            val selecting by sync.isSelecting.collectAsStateWithLifecycle()
            val selectionIssue by sync.folderSelectionIssue.collectAsStateWithLifecycle()
            val colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colorScheme) {
                LauncherScreen(nativeState, root, status, selecting, selectionIssue, ::chooseRoot)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncViewModel.refreshRoot()
    }

    private fun chooseRoot() {
        folderPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            ACCESS_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        ))
    }

    private companion object {
        const val ACCESS_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

@Composable
private fun LauncherScreen(
    nativeState: NativeCheckState,
    root: RootStatus,
    sync: SyncStatus,
    isSelecting: Boolean,
    selectionIssue: String?,
    onChooseRoot: () -> Unit,
) {
    var settings by rememberSaveable { mutableStateOf(false) }
    val status = when (nativeState) {
        NativeCheckState.Checking -> R.string.native_check_running
        NativeCheckState.Ready -> R.string.native_check_ready
        NativeCheckState.Unavailable -> R.string.native_check_unavailable
    }
    Scaffold { contentPadding ->
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(contentPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
            Row {
                TextButton(onClick = { settings = false }, enabled = settings) {
                    Text(stringResource(R.string.sync_title))
                }
                TextButton(onClick = { settings = true }, enabled = !settings) {
                    Text(stringResource(R.string.settings_title))
                }
            }
            if (settings) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(stringResource(R.string.storage_title), style = MaterialTheme.typography.titleLarge)
                        RootSummary(root)
                    }
                    item {
                        Button(onClick = onChooseRoot, enabled = !isSelecting) {
                            Text(stringResource(R.string.storage_choose))
                        }
                        if (isSelecting) Text(stringResource(R.string.storage_saving))
                        if (selectionIssue != null) Text(selectionIssue, color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                SyncScreen(root, sync, status)
            }
        }
    }
}

@Composable
private fun RootSummary(root: RootStatus) {
    val label = when {
        root.loading -> R.string.storage_checking
        root.issue != null -> R.string.storage_unavailable
        root.uri == null -> R.string.storage_not_selected
        else -> R.string.storage_ready
    }
    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    if (root.uri != null) Text(root.uri, style = MaterialTheme.typography.bodySmall)
    if (root.issue != null) Text(root.issue, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun SyncScreen(root: RootStatus, sync: SyncStatus, nativeStatus: Int) {
    LazyColumn(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            RootSummary(root)
            Text(stringResource(nativeStatus), style = MaterialTheme.typography.bodySmall)
        }
        item {
            Text(stringResource(R.string.sync_latest), style = MaterialTheme.typography.titleLarge)
            val run = sync.run
            if (run == null) {
                Text(stringResource(if (sync.unavailable) R.string.sync_unavailable else R.string.sync_empty))
            } else {
                val status = when (run.status) {
                    ImportStatus.Running -> R.string.sync_running
                    ImportStatus.Completed -> R.string.sync_completed
                    ImportStatus.Partial -> R.string.sync_partial
                    ImportStatus.Failed -> R.string.sync_failed
                }
                Text(stringResource(status))
                Text(run.id.toString(), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.sync_counts, run.sourceCount, run.entryCount, run.scriptCount, run.errorCount))
                Text((run.finishedAt ?: run.startedAt).toString(), style = MaterialTheme.typography.bodySmall)
            }
        }
        items(sync.diagnostics) { diagnostic ->
            val location = listOfNotNull(diagnostic.filename, diagnostic.line?.toString()).joinToString(":")
            val message = if (location.isEmpty()) diagnostic.message else {
                stringResource(R.string.sync_diagnostic, location, diagnostic.message)
            }
            Text(message)
        }
    }
}
