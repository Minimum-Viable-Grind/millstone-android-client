package com.minimumviablegrind.millstone.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.EventCategory
import com.minimumviablegrind.millstone.domain.MillstoneClock
import com.minimumviablegrind.millstone.reminder.ReminderEngine
import com.minimumviablegrind.millstone.task.TaskAction
import com.minimumviablegrind.millstone.task.TaskEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class TaskViewModel(
    private val persistence: RoomPersistence,
    private val engine: TaskEngine,
    private val clock: MillstoneClock,
    private val reminders: ReminderEngine,
    private val processScope: CoroutineScope,
) : ViewModel() {
    val board = persistence.observeTasks().map { Result.success(it) }
        .catch { emit(Result.failure(it)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableFailed = MutableStateFlow(false)
    val failed = mutableFailed.asStateFlow()

    fun history(limit: Int, category: EventCategory?) = persistence.observeTaskHistory(limit, category).map { Result.success(it) }
        .catch { emit(Result.failure(it)) }

    suspend fun readClock() = clock.read()

    fun act(action: TaskAction, onCommitted: () -> Unit = {}) {
        if (!mutableBusy.compareAndSet(false, true)) return
        mutableFailed.value = false
        processScope.launch {
            try {
                val changed = engine.act(action)
                if (changed) withContext(Dispatchers.Main.immediate) { onCommitted() }
                if (action is TaskAction.Complete || action is TaskAction.StartFromReminder) {
                    try {
                        reminders.refresh()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Log.w("MillstoneAlarm", "Desired schedules will be reconciled on the next refresh")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneTask", "Could not apply task action")
                mutableFailed.value = true
            } finally {
                mutableBusy.value = false
            }
        }
    }
}
