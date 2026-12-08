package com.minimumviablegrind.millstone.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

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
    version = 1,
    exportSchema = true,
)
@TypeConverters(PersistenceConverters::class)
internal abstract class MillstoneDatabase : RoomDatabase() {
    abstract fun imports(): ImportDao
    abstract fun runtime(): RuntimeDao
    abstract fun ledger(): LedgerDao

    companion object {
        private const val DATABASE_NAME = "millstone.db"

        fun open(context: Context): MillstoneDatabase =
            Room.databaseBuilder(context.applicationContext, MillstoneDatabase::class.java, DATABASE_NAME)
                .build()
    }
}
