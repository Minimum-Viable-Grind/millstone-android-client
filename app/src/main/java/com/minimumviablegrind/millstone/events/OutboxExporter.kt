package com.minimumviablegrind.millstone.events

import com.minimumviablegrind.millstone.domain.ExportCheckpoint
import com.minimumviablegrind.millstone.domain.ExportLedger
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.sync.StorageProblem
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ExportState { Checking, Current, Writing, FolderRequired, Blocked }

internal data class OutboxStatus(
    val state: ExportState = ExportState.Checking,
    val pendingDays: Int = 0,
    val lastSuccess: Instant? = null,
    val problemCode: String? = null,
)

internal class OutboxExporter(
    scope: CoroutineScope,
    private val ledger: ExportLedger,
    private val storage: OutboxFiles,
    private val selectedRoot: suspend () -> String?,
    private val clock: MillstoneClock,
    private val reportError: (String) -> Unit,
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val mutableStatus = MutableStateFlow(OutboxStatus())
    val status = mutableStatus.asStateFlow()

    init {
        scope.launch {
            for (request in requests) {
                try {
                    drain()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val problem = failure.code()
                    reportError(problem)
                    mutableStatus.value = mutableStatus.value.copy(state = ExportState.Blocked, problemCode = problem)
                }
            }
        }
    }

    fun request() {
        requests.trySend(Unit)
    }

    private suspend fun drain() {
        val root = selectedRoot()
        val pending = ledger.pendingExportDates()
        val lastSuccess = ledger.latestSuccessfulExport()?.updatedAt
        mutableStatus.value = when {
            root == null -> OutboxStatus(ExportState.FolderRequired, pending.size, lastSuccess)
            pending.isEmpty() -> OutboxStatus(ExportState.Current, lastSuccess = lastSuccess)
            else -> OutboxStatus(ExportState.Writing, pending.size, lastSuccess)
        }
        if (root == null || pending.isEmpty()) return

        val outbox = try {
            access { storage.open(root) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val code = failure.code()
            for (date in pending) recordFailure(date, code)
            throw failure
        }
        var problem: String? = null
        for (date in pending) {
            if (selectedRoot() != root) {
                request()
                return
            }
            try {
                exportDate(root, outbox, date)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = failure.code()
                reportError(problem)
                recordFailure(date, problem)
            }
        }
        val remaining = ledger.pendingExportDates().size
        val state = when {
            problem != null -> ExportState.Blocked
            remaining > 0 -> ExportState.Writing
            else -> ExportState.Current
        }
        mutableStatus.value = OutboxStatus(state, remaining, ledger.latestSuccessfulExport()?.updatedAt, problem)
        if (state == ExportState.Writing) request()
    }

    private suspend fun exportDate(root: String, outbox: DailyOutbox, date: LocalDate) {
        var after = ledger.exportCheckpoint(date)?.scannedThroughSequence ?: 0L
        while (selectedRoot() == root) {
            val batch = ledger.exportBatch(date, after, 64)
            if (batch.isEmpty()) return
            val lines = batch.map { EventJson.line(it).toByteArray(Charsets.UTF_8) }
            access { outbox.append(date, lines) }
            after = batch.last().sequence
            ledger.saveExportCheckpoint(ExportCheckpoint(date, after, clock.read().instant))
        }
    }

    private suspend fun recordFailure(date: LocalDate, code: String) {
        val after = ledger.exportCheckpoint(date)?.scannedThroughSequence ?: 0L
        ledger.saveExportCheckpoint(ExportCheckpoint(date, after, clock.read().instant, code))
    }

    private suspend fun <T : Any> access(operation: suspend () -> T): T =
        withTimeoutOrNull(15_000) { operation() }
            ?: throw StorageProblem("outbox_timeout", "The storage provider did not respond")

    private fun Exception.code() = (this as? StorageProblem)?.code ?: "export_failed"
}
