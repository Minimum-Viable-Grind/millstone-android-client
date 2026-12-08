package com.minimumviablegrind.millstone.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportRepository
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.SettingsRepository
import com.minimumviablegrind.millstone.sync.ImportCoordinator
import com.minimumviablegrind.millstone.sync.StorageProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class RootStatus(val uri: String? = null, val issue: String? = null, val loading: Boolean = false)
internal data class SyncStatus(
    val run: ImportRun? = null,
    val diagnostics: List<ImportDiagnostic> = emptyList(),
    val unavailable: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class SyncViewModel(
    private val coordinator: ImportCoordinator,
    settings: SettingsRepository,
    imports: ImportRepository,
    private val processScope: CoroutineScope,
) : ViewModel() {
    private val accessRefresh = MutableStateFlow(0)
    private val selecting = MutableStateFlow(false)
    private val selectionIssue = MutableStateFlow<String?>(null)
    val isSelecting = selecting.asStateFlow()
    val folderSelectionIssue = selectionIssue.asStateFlow()

    val root = combine(
        settings.observeSettings().map { it.preferences.storageTreeUri }.distinctUntilChanged(), accessRefresh,
    ) { uri, _ -> uri }
        .mapLatest { uri -> RootStatus(uri, uri?.let { coordinator.rootProblem(it)?.message }) }
        .catch { emit(RootStatus(issue = "Could not read the saved folder settings")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RootStatus(loading = true))

    val sync = imports.observeLatestImport()
        .mapLatest { run -> SyncStatus(run, run?.let { imports.diagnostics(it.id) }.orEmpty()) }
        .catch { emit(SyncStatus(unavailable = true)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncStatus())

    init {
        processScope.launch {
            try {
                coordinator.startup()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneImport", "Could not initialize startup import")
            }
        }
    }

    fun refreshRoot() {
        accessRefresh.update { it + 1 }
    }

    fun selectRoot(uri: String, readWriteGranted: Boolean) {
        if (!readWriteGranted) {
            selectionIssue.value = "The picker must grant both read and write access"
            return
        }
        if (!selecting.compareAndSet(expect = false, update = true)) return
        selectionIssue.value = null
        processScope.launch {
            try {
                coordinator.selectRoot(uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: StorageProblem) {
                selectionIssue.value = problem.message
            } catch (_: Exception) {
                selectionIssue.value = "Could not save the selected folder"
            } finally {
                selecting.value = false
                refreshRoot()
            }
        }
    }
}
