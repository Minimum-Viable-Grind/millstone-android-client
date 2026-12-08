package com.minimumviablegrind.millstone.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.InvocationKind
import com.minimumviablegrind.millstone.domain.Occurrence
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.RecurrenceCursor
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.ScriptInvocation
import com.minimumviablegrind.millstone.domain.ScriptSubscription
import com.minimumviablegrind.millstone.domain.SessionInterval
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.domain.TaskSession
import java.util.UUID

@Entity(
    tableName = "occurrences",
    primaryKeys = ["id"],
    indices = [
        Index(value = ["taskId", "identityStamp"], unique = true),
        Index(value = ["openTaskId"], unique = true),
    ],
)
internal data class OccurrenceRow(
    @Embedded val value: Occurrence,
    val identityStamp: String = value.identityStamp,
    val openTaskId: UUID? = value.taskId.takeIf { value.status == OccurrenceStatus.Open },
)

@Entity(
    tableName = "recurrence_cursors",
    primaryKeys = ["taskId"],
    foreignKeys = [
        ForeignKey(
            entity = OccurrenceRow::class,
            parentColumns = ["id"],
            childColumns = ["currentOccurrenceId"],
        ),
    ],
    indices = [Index(value = ["currentOccurrenceId"])],
)
internal data class RecurrenceCursorRow(@Embedded val value: RecurrenceCursor)

@Entity(
    tableName = "reminder_instances",
    primaryKeys = ["id"],
    foreignKeys = [
        ForeignKey(entity = OccurrenceRow::class, parentColumns = ["id"], childColumns = ["occurrenceId"]),
    ],
    indices = [
        Index(value = ["occurrenceId"], unique = true),
        Index(value = ["status", "dueAt", "id"]),
    ],
)
internal data class ReminderRow(@Embedded val value: ReminderInstance)

@Entity(
    tableName = "desired_alarms",
    primaryKeys = ["id"],
    indices = [Index(value = ["kind", "targetId"], unique = true)],
)
internal data class DesiredAlarmRow(@Embedded val value: DesiredAlarm)

@Entity(
    tableName = "task_sessions",
    primaryKeys = ["id"],
    foreignKeys = [
        ForeignKey(entity = OccurrenceRow::class, parentColumns = ["id"], childColumns = ["occurrenceId"]),
    ],
    indices = [
        Index(value = ["occurrenceId", "startedAt", "id"]),
        Index(value = ["runningSlot"], unique = true),
        Index(value = ["activeOccurrenceId"], unique = true),
    ],
)
internal data class SessionRow(
    @Embedded val value: TaskSession,
    val runningSlot: Int? = 1.takeIf { value.status == SessionStatus.Running },
    val activeOccurrenceId: UUID? = value.occurrenceId.takeIf { value.endedAt == null },
)

@Entity(
    tableName = "session_intervals",
    primaryKeys = ["id"],
    foreignKeys = [
        ForeignKey(entity = SessionRow::class, parentColumns = ["id"], childColumns = ["sessionId"]),
    ],
    indices = [
        Index(value = ["sessionId", "startedAt", "id"]),
        Index(value = ["openSessionId"], unique = true),
    ],
)
internal data class IntervalRow(
    @Embedded val value: SessionInterval,
    val openSessionId: UUID? = value.sessionId.takeIf { value.endedAt == null },
)

@Entity(
    tableName = "script_invocations",
    primaryKeys = ["id"],
    indices = [
        Index(value = ["occurrenceId", "scheduledSlot"], unique = true),
        Index(value = ["taskId", "entryFingerprint", "scriptFingerprint", "unscheduledSlot"], unique = true),
        Index(value = ["scriptFilename", "startedAt", "id"]),
        Index(value = ["scriptFilename", "triggeringEventId"]),
    ],
)
internal data class InvocationRow(
    @Embedded val value: ScriptInvocation,
    val scheduledSlot: Int? = 1.takeIf { value.kind == InvocationKind.Scheduled },
    val unscheduledSlot: Int? = 1.takeIf { value.kind == InvocationKind.Unscheduled },
)

@Entity(tableName = "script_subscriptions", primaryKeys = ["scriptFilename", "eventType"])
internal data class SubscriptionRow(@Embedded val value: ScriptSubscription)

@Dao
internal interface RuntimeDao {
    @Insert
    suspend fun insertOccurrences(rows: List<OccurrenceRow>)

    @Update
    suspend fun updateOccurrences(rows: List<OccurrenceRow>): Int

    @Query("SELECT * FROM occurrences WHERE id = :id")
    suspend fun occurrence(id: UUID): OccurrenceRow?

    @Query("SELECT * FROM occurrences WHERE taskId = :taskId ORDER BY identityStamp")
    suspend fun occurrences(taskId: UUID): List<OccurrenceRow>

    @Query("""
        SELECT occurrences.* FROM occurrences
        JOIN imported_entries ON imported_entries.taskId = occurrences.taskId
        LEFT JOIN recurrence_cursors ON recurrence_cursors.taskId = occurrences.taskId
        WHERE occurrences.openTaskId IS NOT NULL
            OR occurrences.id = recurrence_cursors.currentOccurrenceId
            OR (occurrences.identityStamp = '' AND occurrences.completedAt IS NOT NULL)
    """)
    suspend fun agendaOccurrences(): List<OccurrenceRow>

    @Upsert
    suspend fun upsertCursors(rows: List<RecurrenceCursorRow>)

    @Query("SELECT * FROM recurrence_cursors WHERE taskId = :taskId")
    suspend fun recurrence(taskId: UUID): RecurrenceCursorRow?

    @Query("DELETE FROM recurrence_cursors WHERE taskId IN (:taskIds)")
    suspend fun deleteCursors(taskIds: Set<UUID>)

    @Insert
    suspend fun insertReminders(rows: List<ReminderRow>)

    @Update
    suspend fun updateReminders(rows: List<ReminderRow>): Int

    @Query("SELECT * FROM reminder_instances WHERE id = :id")
    suspend fun reminder(id: UUID): ReminderRow?

    @Query("SELECT * FROM reminder_instances WHERE occurrenceId = :occurrenceId")
    suspend fun reminderForOccurrence(occurrenceId: UUID): ReminderRow?

    @Query("SELECT * FROM reminder_instances WHERE status = :status ORDER BY dueAt, id")
    suspend fun reminders(status: ReminderStatus): List<ReminderRow>

    @Upsert
    suspend fun upsertAlarm(row: DesiredAlarmRow)

    @Query("SELECT * FROM desired_alarms WHERE id = :id")
    suspend fun alarm(id: UUID): DesiredAlarmRow?

    @Query("SELECT * FROM desired_alarms ORDER BY id")
    suspend fun alarms(): List<DesiredAlarmRow>

    @Insert
    suspend fun insertSessions(rows: List<SessionRow>)

    @Update
    suspend fun updateSessions(rows: List<SessionRow>): Int

    @Query("SELECT * FROM task_sessions WHERE id = :id")
    suspend fun session(id: UUID): SessionRow?

    @Query("SELECT * FROM task_sessions WHERE activeOccurrenceId IS NOT NULL ORDER BY startedAt, id")
    suspend fun liveSessions(): List<SessionRow>

    @Query("SELECT * FROM task_sessions WHERE occurrenceId = :occurrenceId ORDER BY startedAt, id")
    suspend fun sessions(occurrenceId: UUID): List<SessionRow>

    @Query("SELECT * FROM task_sessions WHERE endedAt IS NOT NULL ORDER BY startedAt DESC, id DESC LIMIT :limit")
    suspend fun recentFinishedSessions(limit: Int): List<SessionRow>

    @Insert
    suspend fun insertIntervals(rows: List<IntervalRow>)

    @Update
    suspend fun updateIntervals(rows: List<IntervalRow>): Int

    @Query("SELECT * FROM session_intervals WHERE sessionId = :sessionId ORDER BY startedAt, id")
    suspend fun intervals(sessionId: UUID): List<IntervalRow>

    @Insert
    suspend fun insertInvocations(rows: List<InvocationRow>)

    @Update
    suspend fun updateInvocations(rows: List<InvocationRow>): Int

    @Query("SELECT * FROM script_invocations WHERE scriptFilename = :filename ORDER BY startedAt, id")
    suspend fun invocations(filename: String): List<InvocationRow>

    @Query("SELECT * FROM script_invocations WHERE id = :id")
    suspend fun scriptInvocation(id: UUID): InvocationRow?

    @Query("SELECT * FROM script_invocations WHERE scriptFilename = :filename ORDER BY startedAt DESC, rowid DESC LIMIT 1")
    suspend fun latestInvocation(filename: String): InvocationRow?

    @Query("SELECT * FROM script_invocations WHERE status = 'Running' ORDER BY startedAt, id")
    suspend fun runningInvocations(): List<InvocationRow>

    @Query("SELECT * FROM script_invocations WHERE scriptFilename = :filename AND triggeringEventId = :eventId LIMIT 1")
    suspend fun callbackInvocation(filename: String, eventId: UUID): InvocationRow?

    @Query("SELECT * FROM script_invocations WHERE occurrenceId = :occurrenceId AND scheduledSlot = 1")
    suspend fun scheduledInvocation(occurrenceId: UUID): InvocationRow?

    @Query("""
        SELECT * FROM script_invocations
        WHERE taskId = :taskId AND entryFingerprint = :entryFingerprint
            AND scriptFingerprint = :scriptFingerprint AND unscheduledSlot = 1
    """)
    suspend fun unscheduledInvocation(taskId: UUID, entryFingerprint: String, scriptFingerprint: String): InvocationRow?

    @Query("DELETE FROM script_subscriptions WHERE scriptFilename = :filename")
    suspend fun deleteSubscriptions(filename: String)

    @Insert
    suspend fun insertSubscriptions(rows: List<SubscriptionRow>)

    @Query("SELECT * FROM script_subscriptions WHERE scriptFilename = :filename ORDER BY eventType")
    suspend fun subscriptions(filename: String): List<SubscriptionRow>
}
