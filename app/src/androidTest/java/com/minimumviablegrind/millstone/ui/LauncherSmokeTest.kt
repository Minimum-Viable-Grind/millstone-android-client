package com.minimumviablegrind.millstone.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minimumviablegrind.millstone.R
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.domain.EventType
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LauncherSmokeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun launcherDisplaysRealNativeSmokeResult() {
        val appName = composeRule.activity.getString(R.string.app_name)
        val nativeReady = composeRule.activity.getString(R.string.native_check_ready)
        composeRule.onNodeWithText(appName).assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(nativeReady).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(nativeReady).assertIsDisplayed()
        val app = composeRule.activity.application as MillstoneApplication
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runBlocking { app.persistence.eventsAfter(0, 100).count { it.event.type == EventType.AppStarted } == 1 }
        }
    }
}
