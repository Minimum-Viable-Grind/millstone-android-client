package com.minimumviablegrind.millstone.ui

import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.AlarmKind
import com.minimumviablegrind.millstone.domain.DesiredAlarm
import com.minimumviablegrind.millstone.domain.EventType
import com.minimumviablegrind.millstone.domain.ReminderInstance
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.RowEdits
import com.minimumviablegrind.millstone.domain.RuntimeUpdate
import com.minimumviablegrind.millstone.reminder.ReminderAction
import com.minimumviablegrind.millstone.reminder.token
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderPresentationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun overdueReminderDisplaysKeepsScreenOnAndRequiresExplicitAcknowledge() {
        val app = compose.activity.application as MillstoneApplication
        val due = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(90)
        val reminder = ReminderInstance(
            UUID.randomUUID(), null, "Stage 05 instrumentation fixture", due,
            options = ReminderOptions(fullscreen = true, vibrate = false),
        )
        val alarm = DesiredAlarm(UUID.randomUUID(), AlarmKind.Reminder, reminder.id, due, 1)
        val baseline = runBlocking { app.persistence.eventsAfter(0, 100).lastOrNull()?.sequence ?: 0 }
        val acknowledge = compose.activity.getString(R.string.reminder_acknowledge)
        try {
            runBlocking {
                app.awaitStartupImport()
                app.persistence.commit {
                    RuntimeUpdate(reminders = RowEdits(create = listOf(reminder)), alarms = listOf(alarm))
                }
                app.reminderEngine.refresh()
            }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(acknowledge) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(reminder.title).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            Espresso.pressBack()
            compose.onNodeWithText(reminder.title).assertIsDisplayed()
            compose.onNodeWithText(acknowledge).performClick()
            val appName = compose.activity.getString(R.string.app_name)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(appName)).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                assertEquals(0, compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            runBlocking {
                assertEquals(ReminderStatus.Acknowledged, app.persistence.reminder(reminder.id)?.status)
                val events = app.persistence.eventsAfter(baseline, 100)
                    .filter { it.event.correlation.reminderId == reminder.id }.map { it.event.type }
                assertEquals(listOf(EventType.ReminderTriggered, EventType.ReminderAcknowledged), events)
            }
        } finally {
            runBlocking {
                app.reminderEngine.act(reminder.token, ReminderAction.Acknowledge)
            }
        }
    }
}
