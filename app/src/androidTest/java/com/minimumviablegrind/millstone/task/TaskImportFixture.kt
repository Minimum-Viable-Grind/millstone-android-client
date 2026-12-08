package com.minimumviablegrind.millstone.task

import com.minimumviablegrind.millstone.data.RoomPersistence
import com.minimumviablegrind.millstone.domain.ClockReading
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.ImportStatus
import com.minimumviablegrind.millstone.domain.ImportTrigger
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedScript
import com.minimumviablegrind.millstone.domain.ImportedSnapshot
import com.minimumviablegrind.millstone.domain.ImportedSource
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.sync.ImportReconciler
import java.util.UUID

internal suspend fun importTaskFixture(
    store: RoomPersistence,
    clock: ClockReading,
    entries: List<ImportedEntry>,
    scripts: List<ImportedScript> = emptyList(),
) {
    val run = ImportRun(UUID.randomUUID(), ImportTrigger.Adb, clock.instant)
    val snapshot = ImportedSnapshot(
        entries.map { it.sourceFilename }.distinct().map { ImportedSource(it, "fixture", 1) }, entries, scripts,
    )
    val correlation = EventCorrelation(importId = run.id)
    store.beginImport(run, NewEvent.capture(UUID.randomUUID(), EventType.SyncStarted, clock, correlation))
    store.replaceSnapshot(
        run.copy(status = ImportStatus.Completed, finishedAt = clock.instant, entryCount = entries.size),
        snapshot, emptyList(), NewEvent.capture(UUID.randomUUID(), EventType.SyncCompleted, clock, correlation),
    ) { prior ->
        ImportReconciler().plan(this, prior, snapshot, clock, store.settings().preferences.canRunAutomation,
            store::isScriptEnabled)
    }
}
