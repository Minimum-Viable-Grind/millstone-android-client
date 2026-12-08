package com.minimumviablegrind.millstone.events

import com.minimumviablegrind.millstone.domain.EventRepository
import com.minimumviablegrind.millstone.domain.RecordedEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Room signals committed changes. Catch up by sequence if invalidations coalesce. */
internal class EventDispatcher(private val events: EventRepository) {
    fun commitsAfter(sequence: Long): Flow<List<RecordedEvent>> = flow {
        var delivered = sequence
        events.observeCommittedSequence().collect { highWater ->
            while (delivered < highWater) {
                val batch = events.eventsAfter(delivered, 64)
                check(batch.isNotEmpty()) { "Committed events missing from the ledger" }
                emit(batch)
                delivered = batch.last().sequence
            }
        }
    }
}
