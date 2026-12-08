package com.minimumviablegrind.millstone.task

import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.SessionInterval
import com.minimumviablegrind.millstone.domain.TaskSession

internal data class SessionDetails(
    val session: TaskSession,
    val intervals: List<SessionInterval>,
    val occurrence: Occurrence,
) {
    val archived: Boolean get() = occurrence.status == OccurrenceStatus.Archived
}

internal data class AgendaEntry(val definition: ImportedEntry, val occurrence: Occurrence?)

internal data class TaskBoard(val agenda: List<AgendaEntry>, val live: List<SessionDetails>)

internal data class TaskHistory(
    val sessions: List<SessionDetails>,
    val events: List<RecordedEvent>,
    val hasMore: Boolean,
)
