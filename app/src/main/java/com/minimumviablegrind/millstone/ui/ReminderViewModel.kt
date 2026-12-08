package com.minimumviablegrind.millstone.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import com.minimumviablegrind.millstone.reminder.ReminderAction
import com.minimumviablegrind.millstone.reminder.ReminderEngine
import com.minimumviablegrind.millstone.reminder.ReminderToken
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ReminderViewModel(
    private val engine: ReminderEngine,
    private val processScope: CoroutineScope,
) : ViewModel() {
    val board = engine.board
    private val surface = UUID.randomUUID()

    fun setVisible(visible: Boolean, beforeRefresh: suspend () -> Unit = {}) {
        engine.setSurface(surface, visible)
        run {
            beforeRefresh()
            engine.refresh()
        }
    }

    fun refresh() = run { engine.refresh() }
    suspend fun confirmLaunch(): Boolean = withContext(Dispatchers.Default) {
        try {
            engine.refresh()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w("MillstoneAlarm", "Could not verify the reminder activity target")
            false
        }
    }
    fun shown(token: ReminderToken) = run { engine.shownOnScreen(surface, token) }
    fun act(token: ReminderToken, action: ReminderAction) = run { engine.act(token, action) }

    private fun run(work: suspend () -> Unit) {
        processScope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneAlarm", "Could not update reminder presentation")
            }
        }
    }
}
