package com.minimumviablegrind.millstone.device

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DndMode
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventRepository
import com.minimumviablegrind.millstone.domain.NetworkKind
import com.minimumviablegrind.millstone.domain.NewEvent
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

internal data class PowerState(val charging: Boolean, val plugged: Boolean)

internal sealed interface DeviceSignal {
    data class Dnd(val mode: DndMode?, val baseline: Boolean = false) : DeviceSignal
    data class Power(val state: PowerState, val baseline: Boolean = false) : DeviceSignal
    data class Network(val kind: NetworkKind, val baseline: Boolean = false) : DeviceSignal
    data object ScreenOff : DeviceSignal
    data object UserPresent : DeviceSignal
}

internal data class TimedDeviceSignal(val signal: DeviceSignal, val reading: ClockReading)

internal fun interface DeviceSignals {
    fun observe(): Flow<TimedDeviceSignal>
}

internal class DeviceEvents(
    private val signals: DeviceSignals,
    private val events: EventRepository,
    private val reportFailure: () -> Unit,
) {
    suspend fun observe() {
        val transitions = DeviceTransitions()
        signals.observe().collect { (signal, reading) ->
            transitions.accept(signal)?.let { payload ->
                try {
                    events.append(NewEvent.capture(UUID.randomUUID(), payload, reading))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    reportFailure()
                }
            }
        }
    }
}

internal class DeviceTransitions {
    private var dnd: DndMode? = null
    private var power: PowerState? = null
    private var network: NetworkKind? = null
    private var userPresent = false

    fun accept(signal: DeviceSignal): EventPayload? = when (signal) {
        is DeviceSignal.Dnd -> {
            val before = dnd
            dnd = signal.mode
            signal.mode?.takeIf { !signal.baseline && before != null && before != it }?.let { EventPayload.DndChanged(it) }
        }
        is DeviceSignal.Power -> {
            val before = power
            power = signal.state
            signal.state.takeIf { !signal.baseline && before != null && before != it }
                ?.let { EventPayload.ChargingChanged(it.charging, it.plugged) }
        }
        is DeviceSignal.Network -> {
            val before = network
            network = signal.kind
            signal.kind.takeIf { !signal.baseline && before != null && before != it }?.let { EventPayload.NetworkChanged(it) }
        }
        DeviceSignal.ScreenOff -> {
            userPresent = false
            null
        }
        DeviceSignal.UserPresent -> {
            val wasPresent = userPresent
            userPresent = true
            EventPayload.ScreenUnlocked.takeUnless { wasPresent }
        }
    }
}
