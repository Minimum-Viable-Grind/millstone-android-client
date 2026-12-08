package com.minimumviablegrind.millstone.ui

import androidx.lifecycle.ViewModel
import com.minimumviablegrind.millstone.automation.AutomationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class AutomationViewModel(
    private val engine: AutomationEngine,
    private val scope: CoroutineScope,
) : ViewModel() {
    val board = engine.board
    private val mutableFailed = MutableStateFlow(false)
    val failed = mutableFailed.asStateFlow()

    init {
        act { engine.refreshBoard() }
    }

    fun setGlobal(enabled: Boolean) = act { engine.setGlobal(enabled) }
    fun setScript(filename: String, enabled: Boolean) = act { engine.setScript(filename, enabled) }

    private fun act(work: suspend () -> Unit) {
        scope.launch {
            mutableFailed.value = false
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableFailed.value = true
            }
        }
    }
}
