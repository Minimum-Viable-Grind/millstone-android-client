package com.minimumviablegrind.millstone.reminder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderPriority
import com.minimumviablegrind.millstone.ui.ReminderActivity
import java.time.Instant
import kotlinx.coroutines.delay

internal class AndroidReminderNotices(private val context: Context) : ReminderNotices {
    private val manager: NotificationManager
        get() = checkNotNull(context.getSystemService(NotificationManager::class.java))

    override fun permissions() = PresentationPermissions(
        notifications = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED && manager.areNotificationsEnabled(),
        fullScreen = manager.canUseFullScreenIntent(),
        dndAccess = manager.isNotificationPolicyAccessGranted,
    )

    override suspend fun show(reminder: ReminderInstance, continuation: Boolean): NoticeResult {
        val access = permissions()
        if (!access.notifications) return NoticeResult(null, NoticeIssue.NotificationsUnavailable)
        val token = reminder.token
        return try {
            val channel = channel(reminder, continuation, access.dndAccess)
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return NoticeResult(null, NoticeIssue.ChannelUnavailable)
            }
            val fullScreen = !continuation && reminder.options.fullscreen && access.fullScreen &&
                channel.importance >= NotificationManager.IMPORTANCE_HIGH
            val issue = NoticeIssue.FullScreenUnavailable.takeIf {
                !continuation && reminder.options.fullscreen && !fullScreen
            }
            activeTime(token)?.let { return NoticeResult(it, issue) }
            if (manager.activeNotifications.any { it.id == NOTICE_ID }) manager.cancel(NOTICE_ID)
            val target = PendingIntent.getActivity(
                context, 0, ReminderActivity.openIntent(context, token, fullScreen),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val generic = context.getString(R.string.reminder_generic)
            val publicVersion = Notification.Builder(context, channel.id)
                .setSmallIcon(R.drawable.ic_reminder)
                .setContentTitle(generic)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build()
            val builder = Notification.Builder(context, channel.id)
                .setSmallIcon(R.drawable.ic_reminder)
                .setContentTitle(reminder.title)
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(target)
                .setPublicVersion(publicVersion)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setExtras(android.os.Bundle().apply {
                    putString(EXTRA_ID, token.id.toString())
                    putInt(EXTRA_ATTEMPT, token.attempt)
                })
            if (fullScreen) builder.setFullScreenIntent(target, true)
            manager.notify(NOTICE_ID, builder.build())
            repeat(8) {
                activeTime(token)?.let { posted -> return NoticeResult(posted, issue) }
                delay(40)
            }
            manager.cancel(NOTICE_ID)
            NoticeResult(null, NoticeIssue.ChannelUnavailable)
        } catch (_: SecurityException) {
            NoticeResult(null, NoticeIssue.NotificationsUnavailable)
        } catch (_: IllegalArgumentException) {
            NoticeResult(null, NoticeIssue.ChannelUnavailable)
        }
    }

    override fun cancel() = manager.cancel(NOTICE_ID)

    private fun activeTime(token: ReminderToken): Instant? = manager.activeNotifications.firstOrNull {
        it.id == NOTICE_ID && it.notification.extras.getString(EXTRA_ID) == token.id.toString() &&
            it.notification.extras.getInt(EXTRA_ATTEMPT) == token.attempt
    }?.let { Instant.ofEpochMilli(it.postTime) }

    private fun channel(
        reminder: ReminderInstance,
        continuation: Boolean,
        dndAccess: Boolean,
    ): NotificationChannel {
        val importance = when {
            continuation -> NotificationManager.IMPORTANCE_LOW
            reminder.options.fullscreen || reminder.options.priority == ReminderPriority.High ->
                NotificationManager.IMPORTANCE_HIGH
            reminder.options.priority == ReminderPriority.Normal -> NotificationManager.IMPORTANCE_DEFAULT
            else -> NotificationManager.IMPORTANCE_LOW
        }
        val vibrate = !continuation && reminder.options.vibrate
        val bypass = !continuation && reminder.options.dndOverride && dndAccess
        val channelId = if (continuation) "reminders.pending" else "reminders.$importance.$vibrate.$bypass"
        manager.getNotificationChannel(channelId)?.let { return it }
        val name = when (importance) {
            NotificationManager.IMPORTANCE_HIGH -> R.string.reminder_channel_high
            NotificationManager.IMPORTANCE_DEFAULT -> R.string.reminder_channel_normal
            else -> if (continuation) R.string.reminder_channel_pending else R.string.reminder_channel_low
        }
        val label = if (continuation) context.getString(name) else context.getString(
            R.string.reminder_channel_variant,
            context.getString(name),
            context.getString(if (vibrate) R.string.reminder_channel_vibrate else R.string.reminder_channel_no_vibrate),
            context.getString(if (bypass) R.string.reminder_channel_dnd else R.string.reminder_channel_no_dnd),
        )
        val channel = NotificationChannel(channelId, label, importance)
        channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        channel.enableVibration(vibrate)
        if (bypass) channel.setBypassDnd(true)
        if (importance >= NotificationManager.IMPORTANCE_DEFAULT) {
            channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), reminderAudioAttributes())
        } else channel.setSound(null, null)
        manager.createNotificationChannel(channel)
        return checkNotNull(manager.getNotificationChannel(channelId))
    }

    private companion object {
        const val NOTICE_ID = 741
        const val EXTRA_ID = "millstone.reminder_id"
        const val EXTRA_ATTEMPT = "millstone.reminder_attempt"
    }
}

internal fun reminderAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()
