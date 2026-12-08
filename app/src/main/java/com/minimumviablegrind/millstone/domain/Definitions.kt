package com.minimumviablegrind.millstone.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID

internal enum class TodoState { Todo, Done }
internal enum class RepeaterMode { Add, CatchUp, FromCompletion }
internal enum class RepeaterUnit { Hour, Day, Week, Month, Year }

internal data class Repeater(val mode: RepeaterMode, val amount: Int, val unit: RepeaterUnit) {
    init {
        require(amount > 0)
    }
}

internal data class OrgSchedule(val localTime: LocalDateTime, val repeater: Repeater? = null)

internal enum class ReminderPriority { Low, Normal, High }

internal data class ReminderOptions(
    val fullscreen: Boolean = false,
    val sound: String = "default",
    val vibrate: Boolean = true,
    val snooze: List<Duration> = listOf(Duration.ofMinutes(5), Duration.ofMinutes(15)),
    val acknowledge: Boolean = true,
    val priority: ReminderPriority = ReminderPriority.Normal,
    val timeout: Duration? = null,
    val soundRepeat: Boolean = false,
    val dndOverride: Boolean = false,
) {
    init {
        require(snooze.all { !it.isNegative && !it.isZero })
        require(timeout == null || (!timeout.isNegative && !timeout.isZero))
    }
}

internal data class ImportedSource(val filename: String, val fingerprint: String, val sizeBytes: Long) {
    init {
        require(sizeBytes >= 0)
    }
}

internal data class ImportedEntry(
    val sourceFilename: String,
    val line: Int,
    val level: Int,
    val parentLine: Int? = null,
    val headingPath: List<String> = emptyList(),
    val title: String,
    val taskId: UUID? = null,
    val todo: TodoState? = null,
    val description: String = "",
    val schedule: OrgSchedule? = null,
    val reminderEnabled: Boolean = false,
    val reminder: ReminderOptions = ReminderOptions(),
    val scriptFilename: String? = null,
    val expectedDuration: Duration? = null,
    val enabled: Boolean = true,
    val rawProperties: Map<String, String> = emptyMap(),
) {
    val requestsReminder: Boolean
        get() = taskId != null && enabled && todo != TodoState.Done && schedule != null && reminderEnabled

    val requestsScript: Boolean
        get() = taskId != null && enabled && todo != TodoState.Done && scriptFilename != null

    init {
        require(line > 0 && level > 0)
        require(parentLine == null || parentLine in 1 until line)
        require(expectedDuration == null || (!expectedDuration.isNegative && !expectedDuration.isZero))
    }
}

internal data class ImportedScript(
    val filename: String,
    val fingerprint: String?,
    val sizeBytes: Long?,
    val diagnostic: String? = null,
) {
    init {
        require(sizeBytes == null || sizeBytes >= 0)
    }
}

internal data class ImportedSnapshot(
    val sources: List<ImportedSource> = emptyList(),
    val entries: List<ImportedEntry> = emptyList(),
    val scripts: List<ImportedScript> = emptyList(),
)

internal enum class ImportTrigger { Startup, Adb }
internal enum class ImportStatus { Running, Completed, Partial, Failed }
internal enum class DiagnosticSeverity { Warning, Error }

internal data class ImportRun(
    val id: UUID,
    val trigger: ImportTrigger,
    val startedAt: Instant,
    val status: ImportStatus = ImportStatus.Running,
    val finishedAt: Instant? = null,
    val sourceCount: Int = 0,
    val entryCount: Int = 0,
    val scriptCount: Int = 0,
    val errorCount: Int = 0,
    val sourceTreeUri: String? = null,
) {
    init {
        require((status == ImportStatus.Running) == (finishedAt == null))
        require(listOf(sourceCount, entryCount, scriptCount, errorCount).all { it >= 0 })
    }
}

internal data class ImportDiagnostic(
    val severity: DiagnosticSeverity,
    val code: String,
    val message: String,
    val filename: String? = null,
    val line: Int? = null,
) {
    init {
        require(line == null || (line > 0 && filename != null))
    }
}
