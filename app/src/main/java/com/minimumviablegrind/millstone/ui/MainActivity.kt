package com.minimumviablegrind.millstone.ui

import android.app.Activity
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.reminder.ReminderBoard
import com.minimumviablegrind.millstone.task.TaskAction
import com.minimumviablegrind.millstone.task.TaskBoard

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<LauncherViewModel> {
        (application as MillstoneApplication).launcherViewModelFactory
    }
    private val syncViewModel by viewModels<SyncViewModel> {
        (application as MillstoneApplication).syncViewModelFactory
    }
    private val reminderViewModel by viewModels<ReminderViewModel> {
        (application as MillstoneApplication).reminderViewModelFactory
    }
    private val taskViewModel by viewModels<TaskViewModel> {
        (application as MillstoneApplication).taskViewModelFactory
    }
    private val automationViewModel by viewModels<AutomationViewModel> {
        (application as MillstoneApplication).automationViewModelFactory
    }
    private var resumed by mutableStateOf(false)
    private var locked by mutableStateOf(true)
    private var activeRoute by mutableIntStateOf(0)
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        reminderViewModel.refresh()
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
        route(intent)
        val sync = syncViewModel
        enableEdgeToEdge()
        setContent {
            val nativeState by viewModel.nativeState.collectAsStateWithLifecycle()
            val root by sync.root.collectAsStateWithLifecycle()
            val status by sync.sync.collectAsStateWithLifecycle()
            val selecting by sync.isSelecting.collectAsStateWithLifecycle()
            val selectionIssue by sync.folderSelectionIssue.collectAsStateWithLifecycle()
            val reminders by reminderViewModel.board.collectAsStateWithLifecycle()
            val tasks by taskViewModel.board.collectAsStateWithLifecycle()
            val busy by taskViewModel.busy.collectAsStateWithLifecycle()
            val failed by taskViewModel.failed.collectAsStateWithLifecycle()
            val taskBoard = tasks?.getOrNull()
            val live = taskBoard?.live.orEmpty()
            val running = live.firstOrNull { it.session.status == SessionStatus.Running }
            var page by rememberSaveable { mutableStateOf(LauncherPage.Sync) }
            LaunchedEffect(activeRoute) { if (activeRoute != 0) page = LauncherPage.Active }
            val showElapsed = reminders.active != null || page == LauncherPage.Active || page == LauncherPage.Dashboard
            val now = rememberSessionClock(taskViewModel, resumed && !locked && showElapsed, running)
            val action: (TaskAction) -> Unit = { taskAction ->
                taskViewModel.act(taskAction) {
                    if (taskAction is TaskAction.Start || taskAction is TaskAction.Resume ||
                        taskAction is TaskAction.StartFromReminder
                    ) page = LauncherPage.Active
                }
            }
            RefreshRemindersWhenDue(reminders, resumed, reminderViewModel::refresh)
            val colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colorScheme) {
                val active = reminders.active
                if (active == null) {
                    LauncherScreen(
                        nativeState, root, status, selecting, selectionIssue, reminders,
                        page, { page = it }, taskBoard, tasks?.isFailure == true, now, busy, failed,
                        taskViewModel, syncViewModel, { AutomationScreen(automationViewModel) },
                        { DeviceSettings(application as MillstoneApplication, reminders.permissions.dndAccess) },
                        action, ::chooseRoot, ::openPermission,
                    )
                } else {
                    ReminderPanel(
                        active, reminders.activeEntry, resumed, locked, window,
                        reminderViewModel::shown, reminderViewModel::act,
                        ReminderTaskControls(
                            live.firstOrNull { it.session.occurrenceId == active.occurrenceId },
                            now, busy, failed, { action(TaskAction.StartFromReminder(it)) }, action,
                        ),
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refreshKeyguard()
        reminderViewModel.setVisible(true, (application as MillstoneApplication)::awaitStartupImport)
        (application as MillstoneApplication).refreshDeviceCapabilities()
        syncViewModel.refreshRoot()
    }

    override fun onPause() {
        resumed = false
        reminderViewModel.setVisible(false, (application as MillstoneApplication)::awaitStartupImport)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        refreshKeyguard()
    }

    private fun refreshKeyguard() {
        locked = shouldRedactReminder()
    }

    private fun route(intent: Intent) {
        if (intent.getBooleanExtra(OPEN_ACTIVE, false)) {
            intent.removeExtra(OPEN_ACTIVE)
            activeRoute++
        }
    }

    private fun openPermission(permission: ReminderPermission) {
        if (permission == ReminderPermission.Notifications) {
            permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val packageUri = Uri.fromParts("package", packageName, null)
        val intent = when (permission) {
            ReminderPermission.Exact -> Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            ReminderPermission.FullScreen -> Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri)
            ReminderPermission.Dnd -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            else -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.reminder_settings_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun chooseRoot() {
        folderPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            ACCESS_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        ))
    }

    internal companion object {
        const val OPEN_ACTIVE = "millstone.open_active"
        private const val ACCESS_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

private enum class LauncherPage(val label: Int) {
    Dashboard(R.string.reminder_tab),
    Agenda(R.string.task_agenda_tab),
    Active(R.string.task_active_tab),
    History(R.string.task_history_tab),
    Automation(R.string.automation_tab),
    Sync(R.string.sync_title),
    Settings(R.string.settings_title),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LauncherScreen(
    nativeState: NativeCheckState,
    root: RootStatus,
    sync: SyncStatus,
    isSelecting: Boolean,
    selectionIssue: String?,
    reminders: ReminderBoard,
    page: LauncherPage,
    onPage: (LauncherPage) -> Unit,
    tasks: TaskBoard?,
    loadFailed: Boolean,
    now: ClockReading?,
    busy: Boolean,
    actionFailed: Boolean,
    taskViewModel: TaskViewModel,
    syncViewModel: SyncViewModel,
    automation: @Composable () -> Unit,
    deviceSettings: @Composable () -> Unit,
    onTask: (TaskAction) -> Unit,
    onChooseRoot: () -> Unit,
    onPermission: (ReminderPermission) -> Unit,
) {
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
            FlowRow {
                LauncherPage.entries.forEach {
                    TextButton(onClick = { onPage(it) }, enabled = it != page) { Text(stringResource(it.label)) }
                }
            }
            if (actionFailed) Text(stringResource(R.string.task_action_failed), color = MaterialTheme.colorScheme.error)
            when (page) {
                LauncherPage.Settings -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Text(stringResource(R.string.storage_title), style = MaterialTheme.typography.titleLarge)
                            RootSummary(root)
                        }
                        item {
                            FolderSelection(isSelecting, selectionIssue, onChooseRoot)
                        }
                        item {
                            Button(onClick = { onPage(LauncherPage.Automation) }) {
                                Text(stringResource(R.string.settings_script))
                            }
                        }
                        item { ExportSettings(syncViewModel) }
                        item { deviceSettings() }
                        item { ReminderPermissionSettings(reminders, onPermission) }
                    }
                }
                LauncherPage.Dashboard -> ReminderDashboard(
                    reminders, tasks?.live?.firstOrNull { it.session.status == SessionStatus.Running }, now,
                )
                LauncherPage.Sync -> SyncScreen(root, sync, status, syncViewModel, isSelecting, selectionIssue, onChooseRoot)
                LauncherPage.History -> TaskHistoryScreen(taskViewModel)
                LauncherPage.Automation -> automation()
                LauncherPage.Agenda, LauncherPage.Active -> when {
                    tasks == null -> Text(stringResource(if (loadFailed) R.string.task_load_failed else R.string.task_loading))
                    page == LauncherPage.Agenda -> TaskAgenda(tasks, busy, onTask)
                    else -> ActiveTasks(tasks, now, busy, onTask)
                }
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
private fun FolderSelection(selecting: Boolean, issue: String?, onChooseRoot: () -> Unit) {
    Button(onClick = onChooseRoot, enabled = !selecting) { Text(stringResource(R.string.storage_choose)) }
    if (selecting) Text(stringResource(R.string.storage_saving))
    if (issue != null) Text(issue, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun SyncScreen(
    root: RootStatus,
    sync: SyncStatus,
    nativeStatus: Int,
    viewModel: SyncViewModel,
    selecting: Boolean,
    selectionIssue: String?,
    onChooseRoot: () -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            RootSummary(root)
            Text(stringResource(nativeStatus), style = MaterialTheme.typography.bodySmall)
        }
        if (!root.loading && (root.uri == null || root.issue != null || selecting || selectionIssue != null)) {
            item { FolderSelection(selecting, selectionIssue, onChooseRoot) }
        }
        item { OutboxSummary(viewModel) }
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
