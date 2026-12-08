package com.minimumviablegrind.millstone.reminder

import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.ReminderInstance
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal data class AlarmDelivery(val id: UUID, val generation: Long)
internal enum class AlarmAccuracy { Exact, Inexact, Failed }

internal interface ReminderAlarms {
    fun exactAllowed(): Boolean
    fun apply(alarm: DesiredAlarm): AlarmAccuracy
}

internal fun interface ScheduledScriptDelivery {
    suspend fun due(alarm: DesiredAlarm)
}

internal data class ReminderToken(val id: UUID, val attempt: Int)
internal val ReminderInstance.token: ReminderToken get() = ReminderToken(id, attempt)

internal data class PresentationPermissions(
    val notifications: Boolean = false,
    val fullScreen: Boolean = false,
    val dndAccess: Boolean = false,
)

internal enum class NoticeIssue { NotificationsUnavailable, ChannelUnavailable, FullScreenUnavailable }

internal data class NoticeResult(val postedAt: Instant?, val issue: NoticeIssue? = null)

internal interface ReminderNotices {
    fun permissions(): PresentationPermissions
    suspend fun show(reminder: ReminderInstance, continuation: Boolean): NoticeResult
    fun cancel()
}

internal interface ForegroundAlerts {
    fun play(reminder: ReminderInstance)
    fun stop()
}

internal sealed interface ReminderAction {
    data object Acknowledge : ReminderAction
    data object Dismiss : ReminderAction
    data class Snooze(val delay: Duration) : ReminderAction
}

internal data class ReminderBoard(
    val loaded: Boolean = false,
    val active: ReminderInstance? = null,
    val queued: List<ReminderInstance> = emptyList(),
    val upcoming: List<ReminderInstance> = emptyList(),
    val activeEntry: ImportedEntry? = null,
    val accuracy: AlarmAccuracy = AlarmAccuracy.Inexact,
    val permissions: PresentationPermissions = PresentationPermissions(),
    val noticeIssue: NoticeIssue? = null,
)
