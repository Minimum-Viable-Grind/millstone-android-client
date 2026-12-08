package com.minimumviablegrind.millstone.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.minimumviablegrind.millstone.domain.ImportDiagnostic
import com.minimumviablegrind.millstone.domain.ImportRun
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ImportedScript
import com.minimumviablegrind.millstone.domain.ImportedSource
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "imported_sources", primaryKeys = ["filename"])
internal data class ImportedSourceRow(@Embedded val value: ImportedSource)

@Entity(
    tableName = "imported_entries",
    primaryKeys = ["sourceFilename", "line"],
    foreignKeys = [
        ForeignKey(
            entity = ImportedSourceRow::class,
            parentColumns = ["filename"],
            childColumns = ["sourceFilename"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["taskId"], unique = true), Index(value = ["scriptFilename"])],
)
internal data class ImportedEntryRow(@Embedded val value: ImportedEntry)

@Entity(tableName = "imported_scripts", primaryKeys = ["filename"])
internal data class ImportedScriptRow(@Embedded val value: ImportedScript)

@Entity(tableName = "import_runs", primaryKeys = ["id"], indices = [Index(value = ["startedAt", "id"])])
internal data class ImportRunRow(@Embedded val value: ImportRun)

@Entity(
    tableName = "import_diagnostics",
    primaryKeys = ["importId", "position"],
    foreignKeys = [
        ForeignKey(entity = ImportRunRow::class, parentColumns = ["id"], childColumns = ["importId"]),
    ],
)
internal data class ImportDiagnosticRow(
    val importId: UUID,
    val position: Int,
    @Embedded val value: ImportDiagnostic,
)

@Dao
internal interface ImportDao {
    @Insert
    suspend fun insertSources(rows: List<ImportedSourceRow>)

    @Insert
    suspend fun insertEntries(rows: List<ImportedEntryRow>)

    @Insert
    suspend fun insertScripts(rows: List<ImportedScriptRow>)

    @Query("DELETE FROM imported_sources")
    suspend fun deleteSources()

    @Query("DELETE FROM imported_scripts")
    suspend fun deleteScripts()

    @Query("SELECT * FROM imported_sources ORDER BY filename")
    suspend fun sources(): List<ImportedSourceRow>

    @Query("SELECT * FROM imported_entries ORDER BY sourceFilename, line")
    suspend fun entries(): List<ImportedEntryRow>

    @Query("SELECT * FROM imported_entries WHERE taskId = :id")
    suspend fun entry(id: UUID): ImportedEntryRow?

    @Query("SELECT * FROM imported_scripts ORDER BY filename")
    suspend fun scripts(): List<ImportedScriptRow>

    @Query("SELECT EXISTS(SELECT 1 FROM imported_scripts WHERE filename = :filename AND fingerprint IS NOT NULL)")
    suspend fun hasScriptAsset(filename: String): Boolean

    @Query("SELECT * FROM import_runs WHERE status IN ('Completed', 'Partial') ORDER BY rowid DESC LIMIT 1")
    suspend fun latestSuccessfulRun(): ImportRunRow?

    @Insert
    suspend fun insertRun(row: ImportRunRow)

    @Update
    suspend fun updateRun(row: ImportRunRow): Int

    @Query("SELECT * FROM import_runs WHERE id = :id")
    suspend fun run(id: UUID): ImportRunRow?

    @Query("SELECT * FROM import_runs ORDER BY rowid DESC LIMIT 1")
    suspend fun latestRun(): ImportRunRow?

    @Query("SELECT * FROM import_runs ORDER BY rowid DESC LIMIT 1")
    fun observeLatestRun(): Flow<ImportRunRow?>

    @Query("SELECT * FROM import_runs WHERE status = 'Running' ORDER BY rowid")
    suspend fun runningRuns(): List<ImportRunRow>

    @Insert
    suspend fun insertDiagnostics(rows: List<ImportDiagnosticRow>)

    @Query("SELECT * FROM import_diagnostics WHERE importId = :id ORDER BY position")
    suspend fun diagnostics(id: UUID): List<ImportDiagnosticRow>
}
