package com.minimumviablegrind.millstone.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.minimumviablegrind.millstone.domain.AppSettings
import com.minimumviablegrind.millstone.domain.EventCorrelation
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ExportCheckpoint
import com.minimumviablegrind.millstone.domain.ExportPreferences
import com.minimumviablegrind.millstone.domain.NewEvent
import com.minimumviablegrind.millstone.domain.RecordedEvent
import com.minimumviablegrind.millstone.domain.SettingsPreferences
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "app_settings")
internal data class SettingsRow(
    val deviceId: UUID,
    val storageTreeUri: String?,
    val automationEnabled: Boolean,
    @Embedded(prefix = "export_") val export: ExportPreferences,
    @PrimaryKey val slot: Int = 1,
) {
    fun toDomain() = AppSettings(deviceId, SettingsPreferences(storageTreeUri, automationEnabled, export))

    companion object {
        fun from(settings: AppSettings) = SettingsRow(
            settings.deviceId,
            settings.preferences.storageTreeUri,
            settings.preferences.automationEnabled,
            settings.preferences.export,
        )
    }
}

@Entity(
    tableName = "event_ledger",
    indices = [
        Index(value = ["eventId"], unique = true),
        Index(value = ["exportDate", "sequence"]),
        Index(value = ["correlation_taskId", "sequence"]),
    ],
)
internal data class EventRow(
    val eventId: UUID,
    val deviceId: UUID,
    val type: EventType,
    val timestamp: Instant,
    val exportDate: LocalDate,
    @Embedded(prefix = "correlation_") val correlation: EventCorrelation,
    val payloadJson: String,
    val schemaVersion: Int,
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
) {
    fun toDomain() = RecordedEvent(
        sequence,
        deviceId,
        NewEvent(eventId, type, timestamp, exportDate, correlation, payloadJson, schemaVersion),
    )

    companion object {
        fun from(event: NewEvent, deviceId: UUID) = EventRow(
            event.id, deviceId, event.type, Instant.ofEpochMilli(event.timestamp.toEpochMilli()), event.exportDate,
            event.correlation, event.payloadJson, event.schemaVersion,
        )
    }
}

@Entity(tableName = "export_checkpoints", primaryKeys = ["date"])
internal data class ExportCheckpointRow(@Embedded val value: ExportCheckpoint)

@Entity(tableName = "script_preferences", primaryKeys = ["filename"])
internal data class ScriptPreferenceRow(val filename: String, val enabled: Boolean)

@Entity(tableName = "script_storage", primaryKeys = ["filename", "key"])
internal data class ScriptValueRow(val filename: String, val key: String, val valueJson: String)

@Dao
internal interface LedgerDao {
    @Query("SELECT * FROM app_settings WHERE slot = 1")
    suspend fun settings(): SettingsRow?

    @Query("SELECT * FROM app_settings WHERE slot = 1")
    fun observeSettings(): Flow<SettingsRow?>

    @Upsert
    suspend fun putSettings(row: SettingsRow)

    @Insert
    suspend fun insertEvent(row: EventRow): Long

    @Query("SELECT * FROM event_ledger WHERE sequence > :sequence ORDER BY sequence LIMIT :limit")
    suspend fun eventsAfter(sequence: Long, limit: Int): List<EventRow>

    @Query("SELECT * FROM event_ledger ORDER BY sequence DESC LIMIT :limit")
    suspend fun recentEvents(limit: Int): List<EventRow>

    @Query("""
        SELECT * FROM event_ledger
        WHERE exportDate = :date AND sequence > :sequence
        ORDER BY sequence LIMIT :limit
    """)
    suspend fun eventsForDateAfter(date: LocalDate, sequence: Long, limit: Int): List<EventRow>

    @Query("SELECT EXISTS(SELECT 1 FROM event_ledger WHERE sequence = :sequence AND exportDate = :date)")
    suspend fun hasEvent(date: LocalDate, sequence: Long): Boolean

    @Query("""
        SELECT DISTINCT event_ledger.exportDate FROM event_ledger
        LEFT JOIN export_checkpoints ON export_checkpoints.date = event_ledger.exportDate
        WHERE event_ledger.sequence > COALESCE(export_checkpoints.scannedThroughSequence, 0)
        ORDER BY event_ledger.exportDate
    """)
    suspend fun pendingExportDates(): List<LocalDate>

    @Query("SELECT * FROM export_checkpoints WHERE date = :date")
    suspend fun exportCheckpoint(date: LocalDate): ExportCheckpointRow?

    @Upsert
    suspend fun upsertCheckpoint(row: ExportCheckpointRow)

    @Query("SELECT enabled FROM script_preferences WHERE filename = :filename")
    suspend fun scriptEnabled(filename: String): Boolean?

    @Upsert
    suspend fun putScriptPreference(row: ScriptPreferenceRow)

    @Query("SELECT valueJson FROM script_storage WHERE filename = :filename AND `key` = :key")
    suspend fun scriptValue(filename: String, key: String): String?

    @Upsert
    suspend fun putScriptValue(row: ScriptValueRow)

    @Query("DELETE FROM script_storage WHERE filename = :filename AND `key` = :key")
    suspend fun deleteScriptValue(filename: String, key: String)
}
