package com.minimumviablegrind.millstone.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.sync.ImportOutcome
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

class ImportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != IMPORT_ACTION) return
        val request = intent.getStringExtra("import_id")
        val id = if (request == null) UUID.randomUUID() else parseRequestId(request)
        if (id == null) {
            printResult(null, ImportStatus.Failed, 1, "invalid_import_id")
            return
        }
        val pending = goAsync()
        val app = context.applicationContext as MillstoneApplication
        val worker = app.processScope.launch {
            val outcome = try {
                app.importCoordinator.requestAdb(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ImportOutcome(id, ImportStatus.Failed, 1, "import_unavailable")
            }
            printResult(outcome.id, outcome.status, outcome.errorCount, outcome.code)
        }
        app.processScope.launch {
            try {
                withTimeoutOrNull(BROADCAST_WAIT_MILLIS) { worker.join() }
            } finally {
                pending.finish()
            }
        }
    }

    private fun parseRequestId(value: String): UUID? = try {
        UUID.fromString(value).takeIf { it.toString().equals(value, ignoreCase = true) }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun printResult(id: UUID?, status: ImportStatus, errors: Int, code: String?) {
        val result = JSONObject()
            .put("import_id", id?.toString() ?: JSONObject.NULL)
            .put("status", status.name.lowercase(Locale.ROOT))
            .put("error_count", errors)
            .put("code", code ?: JSONObject.NULL)
        Log.i("MillstoneImport", "IMPORT_RESULT $result")
    }

    private companion object {
        const val IMPORT_ACTION = "com.minimumviablegrind.millstone.IMPORT"
        const val BROADCAST_WAIT_MILLIS = 8_000L
    }
}
