package com.minimumviablegrind.millstone.sync

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DiagnosticSeverity
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportRepository
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.domain.ImportTrigger
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.ScriptStorageRepository
import com.minimumviablegrind.millstone.domain.SettingsRepository
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ImportOutcome(
    val id: UUID,
    val status: ImportStatus,
    val errorCount: Int,
    val code: String? = null,
)

internal class ImportCoordinator(
    private val storage: SharedTree,
    private val settings: SettingsRepository,
    private val imports: ImportRepository,
    private val scripts: ScriptStorageRepository,
    private val clock: MillstoneClock,
    private val reportError: (String) -> Unit = {},
    private val onCommitted: suspend () -> Unit = {},
    private val beforeImport: suspend () -> Unit = {},
) {
    private val reader = SnapshotReader(storage)
    private val reconciler = ImportReconciler()
    private val lock = Mutex()
    private var initialized = false

    suspend fun startup(): ImportOutcome? = lock.withLock {
        if (initialized) return@withLock null
        beforeImport()
        recoverInterrupted()
        val uri = settings.settings().preferences.storageTreeUri ?: return@withLock null
        runImport(UUID.randomUUID(), ImportTrigger.Startup, uri)
    }

    suspend fun requestAdb(id: UUID): ImportOutcome {
        if (!lock.tryLock()) return ImportOutcome(id, ImportStatus.Failed, 1, "busy")
        return try {
            beforeImport()
            recoverInterrupted()
            val previous = imports.importRun(id)
            if (previous != null) {
                ImportOutcome(id, ImportStatus.Failed, 1, "duplicate_request")
            } else {
                runImport(id, ImportTrigger.Adb, settings.settings().preferences.storageTreeUri)
            }
        } finally {
            lock.unlock()
        }
    }

    suspend fun selectRoot(uri: String): Unit = lock.withLock {
        beforeImport()
        recoverInterrupted()
        val previous = settings.settings().preferences.storageTreeUri
        val wasAccessible = previous == uri && rootProblem(uri) == null
        try {
            val prepared = withTimeoutOrNull(ACCESS_TIMEOUT_MILLIS) {
                storage.retain(uri)
                reader.prepareRoot(uri)
                true
            }
            if (prepared == null) throw StorageProblem("storage_timeout", "The selected folder did not respond in time")
            settings.updateSettings { it.copy(storageTreeUri = uri) }
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                if (previous != uri && settings.settings().preferences.storageTreeUri != uri) release(uri)
            }
            throw failure
        }
        if (previous != null && previous != uri) withContext(NonCancellable) { release(previous) }
        if (!wasAccessible) runImport(UUID.randomUUID(), ImportTrigger.Startup, uri)
        Unit
    }

    suspend fun rootProblem(uri: String): StorageProblem? = try {
        withTimeoutOrNull(ACCESS_TIMEOUT_MILLIS) {
            storage.root(uri)
            true
        }.let {
            if (it == true) null else StorageProblem("storage_timeout", "The selected folder did not respond in time")
        }
    } catch (problem: StorageProblem) {
        problem
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        StorageProblem("root_unavailable", "The storage provider could not open the selected folder")
    }

    private suspend fun release(uri: String) {
        try {
            if (withTimeoutOrNull(ACCESS_TIMEOUT_MILLIS) { storage.release(uri); true } != true) {
                reportError("Timed out releasing an unused folder grant")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportError("Could not release an unused folder grant")
        }
    }

    private suspend fun recoverInterrupted() {
        if (initialized) return
        for (run in imports.runningImports()) {
            fail(run, listOf(error("interrupted", "Import was interrupted before it completed")))
        }
        initialized = true
    }

    private suspend fun runImport(id: UUID, trigger: ImportTrigger, uri: String?): ImportOutcome = try {
        val started = clock.read()
        val run = ImportRun(id, trigger, started.instant, sourceTreeUri = uri)
        imports.beginImport(run, event(run, started))
        finishImport(run)
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable) {
            val run = imports.importRun(id)
            if (run?.status == ImportStatus.Running) {
                fail(run, listOf(error("interrupted", "Import was interrupted before it completed")))
            }
        }
        throw cancelled
    }

    private suspend fun finishImport(run: ImportRun): ImportOutcome {
        val read = try {
            val uri = run.sourceTreeUri
                ?: throw StorageProblem("root_required", "Choose the Millstone folder first")
            withTimeoutOrNull(IMPORT_READ_TIMEOUT_MILLIS) { reader.read(uri) }
                ?: throw StorageProblem("import_timeout", "Inbox reading exceeded the import time limit")
        } catch (problem: StorageProblem) {
            return fail(run, listOf(error(problem.code, problem.message.orEmpty(), problem.filename)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportError("Unexpected error while staging an import")
            return fail(run, listOf(error("storage_io", "Could not read the selected storage")))
        }

        if (read is SnapshotRead.Failed) return fail(run, read.diagnostics)
        read as SnapshotRead.Ready
        val finished = clock.read()
        val errors = read.diagnostics.count { it.severity == DiagnosticSeverity.Error }
        val result = run.copy(
            finishedAt = finished.instant,
            status = if (errors == 0) ImportStatus.Completed else ImportStatus.Partial,
            sourceCount = read.snapshot.sources.size,
            entryCount = read.snapshot.entries.size,
            scriptCount = read.snapshot.scripts.size,
            errorCount = errors,
        )
        try {
            imports.replaceSnapshot(result, read.snapshot, read.diagnostics, event(result, finished)) {
                prior -> reconciler.plan(
                    this, prior, read.snapshot, finished, settings.settings().preferences.canRunAutomation,
                    scripts::isScriptEnabled,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportError("Could not commit a validated import snapshot")
            return fail(run, read.diagnostics + error("commit_failed", "Could not commit the snapshot. Previous definitions were kept"))
        }
        onCommitted()
        return ImportOutcome(run.id, result.status, errors)
    }

    private suspend fun fail(run: ImportRun, diagnostics: List<ImportDiagnostic>): ImportOutcome {
        val finished = clock.read()
        val result = run.copy(
            status = ImportStatus.Failed,
            finishedAt = finished.instant,
            errorCount = diagnostics.count { it.severity == DiagnosticSeverity.Error },
        )
        imports.failImport(result, diagnostics, event(result, finished, diagnostics.lastOrNull()?.code))
        return ImportOutcome(run.id, result.status, result.errorCount, diagnostics.lastOrNull()?.code)
    }

    private fun event(run: ImportRun, reading: ClockReading, failureCode: String? = null): NewEvent =
        NewEvent.capture(UUID.randomUUID(), EventPayload.Sync(run, failureCode), reading, EventCorrelation(importId = run.id))

    private fun error(code: String, message: String, filename: String? = null) =
        ImportDiagnostic(DiagnosticSeverity.Error, code, message, filename)

    private companion object {
        const val ACCESS_TIMEOUT_MILLIS = 5_000L
        const val IMPORT_READ_TIMEOUT_MILLIS = 20_000L
    }
}
