package com.minimumviablegrind.millstone.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ImportedSourceRow::class,
        ImportedEntryRow::class,
        ImportedScriptRow::class,
        ImportRunRow::class,
        ImportDiagnosticRow::class,
        OccurrenceRow::class,
        RecurrenceCursorRow::class,
        ReminderRow::class,
        DesiredAlarmRow::class,
        SessionRow::class,
        IntervalRow::class,
        InvocationRow::class,
        SubscriptionRow::class,
        SettingsRow::class,
        EventRow::class,
        ExportCheckpointRow::class,
        ScriptPreferenceRow::class,
        ScriptValueRow::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(PersistenceConverters::class)
internal abstract class MillstoneDatabase : RoomDatabase() {
    abstract fun imports(): ImportDao
    abstract fun runtime(): RuntimeDao
    abstract fun ledger(): LedgerDao

    companion object {
        private const val DATABASE_NAME = "millstone.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE event_ledger ADD COLUMN exportEligible INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    "CREATE INDEX index_event_ledger_exportEligible_exportDate_sequence " +
                        "ON event_ledger (exportEligible, exportDate, sequence)",
                )
            }
        }

        fun open(context: Context): MillstoneDatabase =
            Room.databaseBuilder(context.applicationContext, MillstoneDatabase::class.java, DATABASE_NAME)
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
