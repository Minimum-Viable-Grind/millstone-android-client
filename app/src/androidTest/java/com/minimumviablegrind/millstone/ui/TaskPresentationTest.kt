package com.minimumviablegrind.millstone.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.domain.ImportedEntry
import com.minimumviablegrind.millstone.domain.OccurrenceStatus
import com.minimumviablegrind.millstone.domain.OrgSchedule
import com.minimumviablegrind.millstone.domain.ReminderOptions
import com.minimumviablegrind.millstone.domain.ReminderStatus
import com.minimumviablegrind.millstone.domain.SessionStatus
import com.minimumviablegrind.millstone.task.TaskAction
import com.minimumviablegrind.millstone.task.importTaskFixture
import java.time.Duration
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskPresentationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun reminderStartOpensActiveTaskAndHistoryShowsCompletionAfterRecreation() {
        val app = compose.activity.application as MillstoneApplication
        val taskId = UUID.randomUUID()
        val entry = ImportedEntry(
            "stage06-fixture.org", 1, 1, title = "Stage 06 reminder task", taskId = taskId,
            schedule = OrgSchedule(LocalDateTime.now().minusMinutes(2)),
            reminderEnabled = true, reminder = ReminderOptions(sound = "none", vibrate = false),
            expectedDuration = Duration.ofSeconds(1),
        )
        val occurrence = runBlocking {
            app.awaitStartupImport()
            check(app.persistence.snapshot().entries.isEmpty()) { "Task presentation requires a test installation" }
            importTaskFixture(app.persistence, app.clock.read(), listOf(entry))
            app.reminderEngine.refresh()
            app.persistence.occurrences(taskId).single()
        }

        try {
            click(R.string.task_start)
            await(R.string.task_pause)
            val started = runBlocking {
                assertEquals(ReminderStatus.Acknowledged, app.persistence.reminderForOccurrence(occurrence.id)?.status)
                app.persistence.liveSessions().single { it.occurrenceId == occurrence.id }
            }
            compose.activityRule.scenario.recreate()
            await(R.string.task_pause)
            click(R.string.task_pause)
            await(R.string.task_resume)
            click(R.string.task_resume)
            await(R.string.task_pause)
            click(R.string.task_complete)
            await(R.string.task_active_empty, enabled = false)

            click(R.string.task_agenda_tab)
            await(R.string.task_completed, enabled = false)
            click(R.string.task_history_tab)
            await(R.string.task_history_sessions, enabled = false)
            compose.onAllNodes(hasText(entry.title))[0].assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(
                R.string.task_history_filter, compose.activity.getString(R.string.task_history_all),
            )).performClick()
            click(R.string.export_task)
            compose.onNodeWithText("task.completed").assertIsDisplayed()
            runBlocking {
                assertEquals(OccurrenceStatus.Completed, app.persistence.occurrence(occurrence.id)?.status)
                assertEquals(SessionStatus.Completed, app.persistence.session(started.id)?.status)
                assertEquals(2, app.persistence.intervals(started.id).size)
            }
        } finally {
            runBlocking {
                app.taskEngine.act(TaskAction.Complete(occurrence.id))
                importTaskFixture(app.persistence, app.clock.read(), emptyList())
                app.reminderEngine.refresh()
            }
        }
    }

    private fun click(label: Int) {
        await(label)
        compose.onNodeWithText(compose.activity.getString(label)).performClick()
    }

    private fun await(label: Int, enabled: Boolean = true) {
        val text = hasText(compose.activity.getString(label))
        val matches = if (enabled) text and isEnabled() else text
        compose.waitUntil(10_000) { compose.onAllNodes(matches).fetchSemanticsNodes().isNotEmpty() }
    }
}
