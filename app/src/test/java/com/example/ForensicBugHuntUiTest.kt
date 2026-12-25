package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForensicBugHuntUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    @After
    fun resetPreferences() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        LipiPreferencesRepository(ctx).update { KeyboardPreferences() }
    }

    @Test
    fun `forensic_08_ui_toolbar_customization_toggle_and_panel_visibility`() {
        composeRule.waitForIdle()
        // Scroll outer keyboard container into view first, then horizontal toolbar pill
        composeRule.onNodeWithTag("key_space").performScrollTo()
        composeRule.onNodeWithTag("ime_handwriting_btn").performScrollTo().assertIsDisplayed()

        // Go to Customize and toggle off "Write" toolbar tool
        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("toolbar_toggle_Write").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Return to Studio Sandbox and confirm "Write" toolbar pill is hidden while AI stays visible
        composeRule.onNodeWithTag("nav_studio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("key_space").performScrollTo()
        composeRule.onNodeWithTag("ime_ai_toolbar_btn").performScrollTo().assertIsDisplayed()
        assertTrue(
            "Customized toolbar must hide disabled 'Write' pill",
            composeRule.onAllNodesWithTag("ime_handwriting_btn").fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun `forensic_09_dark_app_with_light_ime_subpanel_fields_no_crash_and_visible`() {
        composeRule.waitForIdle()
        // Enable Dark App Theme + Warm Light IME Theme
        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Dark").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Warm Light").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_studio").performClick()
        composeRule.waitForIdle()

        // Open AI Copilot: Smart Reply tab opens by default; switch to AI Actions for Ask AI /calc
        composeRule.onNodeWithTag("key_space").performScrollTo()
        composeRule.onNodeWithTag("ime_ai_toolbar_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ime_copilot_tab_smart_reply").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ime_copilot_tab_actions").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ime_ask_ai_input").performScrollTo().performTextReplacement("/calc 100 * 5%")
        composeRule.onNodeWithTag("ime_ask_ai_send").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("5", useUnmergedTree = true)[0].assertIsDisplayed()

        // Open Pro Tools Calculator tab and verify calc input displays cleanly
        composeRule.onNodeWithTag("ime_tools_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ime_calc_input").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `forensic_11_light_app_with_dark_amoled_ime_independent_render`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Light").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AMOLED").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_studio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("key_space").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("key_enter").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `uv_ui_translate_toolbar_opens_panel_and_toggles_mode`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("key_space").performScrollTo()
        composeRule.onNodeWithTag("ime_translate_toolbar_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("uv_ime_panel").assertIsDisplayed()
        // Verify Movie, Drama, Video, Meeting, Conversation, Live Translation are ALL visible in AUTO mode
        composeRule.onNodeWithTag("uv_scenario_movie").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("uv_scenario_drama").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("uv_scenario_video").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("uv_scenario_meeting").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("uv_scenario_conversation").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("uv_scenario_live_translation").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("uv_mode_manual").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("uv_mode_auto").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("uv_close_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(
            "Universal Voice panel should close cleanly back to keys",
            composeRule.onAllNodesWithTag("uv_ime_panel").fetchSemanticsNodes().isEmpty()
        )
    }
}
