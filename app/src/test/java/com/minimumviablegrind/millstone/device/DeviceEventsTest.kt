package com.minimumviablegrind.millstone.device

import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.DndMode
import com.minimumviablegrind.millstone.domain.EventEnvelope
import com.minimumviablegrind.millstone.domain.EventPayload
import com.minimumviablegrind.millstone.domain.EventRepository
import com.minimumviablegrind.millstone.domain.NetworkKind
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.events.EventJson
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceEventsTest {
    private val reading = ClockReading(
        Instant.parse("2026-12-08T07:55:00Z"), ZoneId.of("America/Los_Angeles"), 3, null,
    )

    @Test
    fun usesBaselinesDeduplicatesAndRecordsIndependentPowerChanges() = runTest {
        val signals = listOf(
            DeviceSignal.Power(PowerState(false, true), baseline = true),
            DeviceSignal.Power(PowerState(false, true)),
            DeviceSignal.Power(PowerState(true, true)),
            DeviceSignal.Power(PowerState(false, true)),
            DeviceSignal.Power(PowerState(false, false)),
            DeviceSignal.Dnd(DndMode.Off, baseline = true),
            DeviceSignal.Dnd(DndMode.Priority),
            DeviceSignal.Network(NetworkKind.Wifi, baseline = true),
            DeviceSignal.Network(NetworkKind.Wifi),
            DeviceSignal.Network(NetworkKind.Cellular),
            DeviceSignal.Network(NetworkKind.Offline),
            DeviceSignal.UserPresent, DeviceSignal.UserPresent, DeviceSignal.ScreenOff, DeviceSignal.UserPresent,
        )
        val ledger = Ledger()
        DeviceEvents(DeviceSignals { flowOf(*signals.map { TimedDeviceSignal(it, reading) }.toTypedArray()) }, ledger) {
            error("Unexpected persistence error")
        }.observe()

        assertEquals(listOf(
            EventPayload.ChargingChanged(true, true), EventPayload.ChargingChanged(false, true),
            EventPayload.ChargingChanged(false, false), EventPayload.DndChanged(DndMode.Priority),
            EventPayload.NetworkChanged(NetworkKind.Cellular), EventPayload.NetworkChanged(NetworkKind.Offline),
            EventPayload.ScreenUnlocked, EventPayload.ScreenUnlocked,
        ), ledger.drafts.map { it.payload })
        assertTrue(ledger.drafts.all { it.exportDate == LocalDate.parse("2026-12-07") && it.timestamp == reading.instant })
        val payloads = ledger.drafts.map(EventJson::payload)
        assertEquals(true, payloads[1].getValue("plugged").jsonPrimitive.boolean)
        assertEquals(false, payloads[1].getValue("charging").jsonPrimitive.boolean)
        assertEquals(true, payloads[3].getValue("enabled").jsonPrimitive.boolean)
        assertEquals(false, payloads[5].getValue("available").jsonPrimitive.boolean)
    }

    @Test
    fun dndGrantAndRevocationDoNotInventTransitions() {
        val state = DeviceTransitions()
        assertNull(state.accept(DeviceSignal.Dnd(DndMode.Off, baseline = true)))
        assertNull(state.accept(DeviceSignal.Dnd(null, baseline = true)))
        assertNull(state.accept(DeviceSignal.Dnd(DndMode.Alarms, baseline = true)))
        assertEquals(EventPayload.DndChanged(DndMode.Off), state.accept(DeviceSignal.Dnd(DndMode.Off)))
    }

    @Test
    fun cancellationEndsObservationAndReopeningSeedsFreshState() = runTest {
        var closed = false
        val source = DeviceSignals {
            flow {
                try {
                    emit(TimedDeviceSignal(DeviceSignal.Network(NetworkKind.Wifi, baseline = true), reading))
                    emit(TimedDeviceSignal(DeviceSignal.Network(NetworkKind.Cellular), reading))
                    awaitCancellation()
                } finally {
                    closed = true
                }
            }
        }
        val ledger = Ledger()
        val observer = launch { DeviceEvents(source, ledger) {}.observe() }
        yield()
        observer.cancelAndJoin()
        assertTrue(closed)
        assertEquals(listOf(EventPayload.NetworkChanged(NetworkKind.Cellular)), ledger.drafts.map { it.payload })

        DeviceEvents(DeviceSignals {
            flowOf(TimedDeviceSignal(DeviceSignal.Network(NetworkKind.Offline, baseline = true), reading))
        }, ledger) {}.observe()
        assertEquals(1, ledger.drafts.size)
    }

    private class Ledger : EventRepository {
        val drafts = mutableListOf<NewEvent>()
        override suspend fun append(event: NewEvent): RecordedEvent {
            drafts += event
            return RecordedEvent(drafts.size.toLong(), UUID.randomUUID(), EventEnvelope(
                event.id, event.type, event.timestamp, event.exportDate, event.correlation, EventJson.payload(event), 1,
            ))
        }

        override suspend fun eventsAfter(sequence: Long, limit: Int, date: LocalDate?) = emptyList<RecordedEvent>()
        override fun observeCommittedSequence() = flowOf(0L)
    }
}
