package com.minimumviablegrind.millstone.reminder

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.ui.ReminderActivity
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderPlatformTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun alarmTokenKeepsStableIdentityAcrossGenerationChangesAndCanBeCancelled() {
        val port = AndroidReminderAlarms(context)
        val original = DesiredAlarm(UUID.randomUUID(), AlarmKind.Reminder, UUID.randomUUID(),
            Instant.now().plusSeconds(86_400), 1)
        val updated = original.copy(dueAt = original.dueAt?.plusSeconds(10), generation = 2)
        val first = ReminderAlarmReceiver.intent(context, original)
        val next = ReminderAlarmReceiver.intent(context, updated)
        assertTrue(first.filterEquals(next))
        assertFalse(first.filterEquals(ReminderAlarmReceiver.intent(context, original.copy(id = UUID.randomUUID()))))
        try {
            val accuracy = port.apply(original)
            assertNotEquals(AlarmAccuracy.Failed, accuracy)
            if (!port.exactAllowed()) assertEquals(AlarmAccuracy.Inexact, accuracy)
            val pending = PendingIntent.getBroadcast(
                context, 0, first, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            assertNotNull(pending)
            assertTrue(checkNotNull(pending).isImmutable)
            assertNotEquals(AlarmAccuracy.Failed, port.apply(updated))
        } finally {
            assertNotEquals(AlarmAccuracy.Failed, port.apply(updated.copy(dueAt = null, generation = 3)))
        }
        assertNull(PendingIntent.getBroadcast(
            context, 0, next, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ))
    }

    @Test
    fun presentationUsesActualPlatformPermissionsAndPrivateComponents() {
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val permissions = AndroidReminderNotices(context).permissions()
        assertEquals(
            manager.areNotificationsEnabled() && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
            permissions.notifications,
        )
        assertEquals(manager.canUseFullScreenIntent(), permissions.fullScreen)
        assertEquals(manager.isNotificationPolicyAccessGranted, permissions.dndAccess)
        val packages = context.packageManager
        val flags = PackageManager.ComponentInfoFlags.of(0)
        assertFalse(packages.getActivityInfo(ComponentName(context, ReminderActivity::class.java), flags).exported)
        assertFalse(packages.getReceiverInfo(ComponentName(context, ReminderAlarmReceiver::class.java), flags).exported)
        val info = packages.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(
            PackageManager.GET_PERMISSIONS.toLong(),
        ))
        assertTrue(info.requestedPermissions.orEmpty().contains(Manifest.permission.SCHEDULE_EXACT_ALARM))
        assertFalse(info.requestedPermissions.orEmpty().contains(Manifest.permission.USE_EXACT_ALARM))
    }
}
