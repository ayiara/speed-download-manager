package com.sdm.speeddownloadmanager

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdm.speeddownloadmanager.util.LocaleHelper
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareSheetInstrumentedTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var targetContext: Context
    private lateinit var localizedContext: Context

    @Before
    fun setUp() {
        targetContext = ApplicationProvider.getApplicationContext()
        localizedContext = LocaleHelper.localizedContext(targetContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                targetContext.packageName,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }

    @Test
    fun actionSendIntent_opensPrefilledDialogOnceDoesNotRetriggerOnRecreateAndHandlesOnNewIntent() {
        val addTitle = localizedContext.getString(R.string.dialog_add_title)
        val cancelLabel = localizedContext.getString(R.string.action_cancel)
        val downloadsTabLabel = localizedContext.getString(R.string.nav_downloads)

        val initialUrl = "https://example.com/sdm-test.zip"
        val updatedUrl = "https://cdn.example.org/second-build.apk?v=2"

        val initialShareIntent = Intent(targetContext, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Check this build: $initialUrl.")
        }

        ActivityScenario.launch<MainActivity>(initialShareIntent).use { scenario ->
            // 1. Downloads tab is active and Add Download dialog opens with the cleaned URL pre-filled
            composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                composeTestRule.onAllNodesWithText(addTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onAllNodesWithText(downloadsTabLabel).onFirst().assertIsDisplayed()
            composeTestRule.onNodeWithText(addTitle).assertIsDisplayed()
            composeTestRule.onNodeWithText(initialUrl).assertIsDisplayed()

            // 2. Dismiss the dialog
            composeTestRule.onNodeWithText(cancelLabel).performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                composeTestRule.onAllNodesWithText(addTitle).fetchSemanticsNodes().isEmpty()
            }

            // 3. Recreate Activity (simulates configuration change / screen rotation)
            scenario.recreate()
            composeTestRule.waitForIdle()
            composeTestRule.onAllNodesWithText(downloadsTabLabel).onFirst().assertIsDisplayed()
            // Add Download dialog must NOT reopen after recreate()
            composeTestRule.onNodeWithText(addTitle).assertDoesNotExist()
            composeTestRule.onNodeWithText(initialUrl).assertDoesNotExist()

            // 4. Deliver a second ACTION_SEND intent to the running singleTop MainActivity (onNewIntent)
            scenario.onActivity { activity ->
                val secondShareIntent = Intent(activity, MainActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "New release link ($updatedUrl)!")
                }
                activity.startActivity(secondShareIntent)
            }

            composeTestRule.waitUntil(timeoutMillis = 10_000L) {
                composeTestRule.onAllNodesWithText(updatedUrl).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText(addTitle).assertIsDisplayed()
            composeTestRule.onNodeWithText(updatedUrl).assertIsDisplayed()

            // Cleanly dismiss before exiting
            composeTestRule.onNodeWithText(cancelLabel).performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                composeTestRule.onAllNodesWithText(addTitle).fetchSemanticsNodes().isEmpty()
            }
        }
    }
}
