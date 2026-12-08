package com.minimumviablegrind.millstone.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class AndroidReminderAlarms(private val context: Context) : ReminderAlarms {
    private val service: AlarmManager get() = checkNotNull(context.getSystemService(AlarmManager::class.java))

    override fun exactAllowed(): Boolean = service.canScheduleExactAlarms()

    override fun apply(alarm: DesiredAlarm): AlarmAccuracy {
        val intent = ReminderAlarmReceiver.intent(context, alarm)
        return try {
            val due = alarm.dueAt
            if (due == null) {
                PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_NO_CREATE or IMMUTABLE)?.let {
                    service.cancel(it)
                    it.cancel()
                }
                return AlarmAccuracy.Exact
            }
            val pending = checkNotNull(PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_CANCEL_CURRENT or IMMUTABLE,
            ))
            if (exactAllowed()) {
                try {
                    service.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due.toEpochMilli(), pending)
                    return AlarmAccuracy.Exact
                } catch (_: SecurityException) {
                    Log.i("MillstoneAlarm", "Exact alarm access changed. Using inexact delivery.")
                }
            }
            service.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due.toEpochMilli(), pending)
            AlarmAccuracy.Inexact
        } catch (_: RuntimeException) {
            Log.w("MillstoneAlarm", "Could not apply desired alarm " + alarm.id)
            AlarmAccuracy.Failed
        }
    }

    private companion object {
        const val IMMUTABLE = PendingIntent.FLAG_IMMUTABLE
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val changed = intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        val delivery = parseDelivery(intent)
        if (!changed && delivery == null) return
        val app = context.applicationContext as MillstoneApplication
        val pending = goAsync()
        val work = app.processScope.launch {
            try {
                if (delivery != null) app.reminderEngine.alarmDelivered(delivery)
                else app.reminderEngine.refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("MillstoneAlarm", "Reminder work will be reconciled on the next launch")
            }
        }
        app.processScope.launch {
            try {
                withTimeoutOrNull(8_000) { work.join() }
            } finally {
                pending.finish()
            }
        }
    }

    private fun parseDelivery(intent: Intent): AlarmDelivery? {
        if (intent.action != ACTION_DELIVER || intent.data?.authority != "alarm") return null
        val id = intent.data?.lastPathSegment?.let {
            try { UUID.fromString(it) } catch (_: IllegalArgumentException) { null }
        } ?: return null
        val generation = intent.getLongExtra(EXTRA_GENERATION, -1)
        return AlarmDelivery(id, generation).takeIf { generation > 0 }
    }

    internal companion object {
        private const val ACTION_DELIVER = "com.minimumviablegrind.millstone.DELIVER_ALARM"
        private const val EXTRA_GENERATION = "generation"

        fun intent(context: Context, alarm: DesiredAlarm) =
            Intent(context, ReminderAlarmReceiver::class.java).setAction(ACTION_DELIVER)
                .setData(Uri.Builder().scheme("millstone").authority("alarm").appendPath(alarm.id.toString()).build())
                .putExtra(EXTRA_GENERATION, alarm.generation)
    }
}
