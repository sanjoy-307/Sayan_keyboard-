package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LipiE2EAndChaosUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    @After
    fun resetPreferences() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        LipiPreferencesRepository(ctx).update { KeyboardPreferences() }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h640dp")
    fun `e2e_01_compact_screen_empty_error_states_and_ime_buttons_resilient`() {
        composeRule.waitForIdle()

        // Enable / Select IME buttons must never crash on environments without IME settings/picker
        composeRule.onNodeWithTag("enable_ime_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("switch_ime_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Scroll outer keyboard container into view, then open Clipboard empty state cleanly
        composeRule.onNodeWithTag("key_space").performScrollTo()
        composeRule.onNodeWithTag("ime_clipboard_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clipboard history is empty").performScrollTo().assertIsDisplayed()

        // Navigate to AI Lab -> verify empty input error banner cleanly shown
        composeRule.onNodeWithTag("nav_ai_lab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ai_writer_input").performScrollTo().performTextReplacement("")
        composeRule.onNodeWithTag("intent_verify_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Verification Error: Enter a message draft first.", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Verify world language directory shows honest Cloud AI badge for non-bundled languages
        composeRule.onNodeWithTag("ai_lab_tab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hindi (हिन्दी)", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("Cloud AI", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1000dp-h700dp")
    fun `e2e_02_expanded_tablet_theme_dynamic_color_and_reduced_motion`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()

        // Toggle Light mode, Dark mode, and disable motion animations
        composeRule.onNodeWithText("Light").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Dark").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Motion & Ripple Animations").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Verify Privacy tab empty audit log / status displays cleanly
        composeRule.onNodeWithTag("cust_tab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Zero-Trust Privacy & Security Controls").performScrollTo().assertIsDisplayed()

        // Return to Studio via system back press (BackHandler)
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sayan Keyboard").assertIsDisplayed()
    }

    @Test
    fun `chaos_03_seeded_monkey_50_ui_actions_zero_crashes`() {
        composeRule.waitForIdle()
        val rng = Random(20261217)
        val navTags = listOf("nav_studio", "nav_ai_lab", "nav_rag_agents", "nav_customize")
        val studioTags = listOf(
            "key_a", "key_m", "key_i", "key_space", "key_shift",
            "key_backspace", "key_language_switch", "key_symbols_toggle",
            "ime_emoji_btn", "ime_clipboard_btn", "ime_handwriting_btn",
            "ime_ai_toolbar_btn", "sandbox_incognito_chip", "sandbox_clear_btn"
        )

        repeat(50) { step ->
            val pickNav = step % 7 == 0
            if (pickNav) {
                val tag = navTags[rng.nextInt(navTags.size)]
                runCatching { composeRule.onNodeWithTag(tag).performClick() }
            } else {
                // Ensure we have keyboard interactions mixed with sub-tabs across screens
                when (rng.nextInt(4)) {
                    0 -> {
                        composeRule.onNodeWithTag("nav_studio").performClick()
                        val k = studioTags[rng.nextInt(studioTags.size)]
                        runCatching { composeRule.onNodeWithTag(k).performScrollTo().performClick() }
                    }
                    1 -> {
                        composeRule.onNodeWithTag("nav_ai_lab").performClick()
                        val t = "ai_lab_tab_${rng.nextInt(4)}"
                        runCatching { composeRule.onNodeWithTag(t).performClick() }
                    }
                    2 -> {
                        composeRule.onNodeWithTag("nav_rag_agents").performClick()
                        val t = "rag_tab_${rng.nextInt(3)}"
                        runCatching { composeRule.onNodeWithTag(t).performClick() }
                    }
                    else -> {
                        composeRule.onNodeWithTag("nav_customize").performClick()
                        val t = "cust_tab_${rng.nextInt(3)}"
                        runCatching { composeRule.onNodeWithTag(t).performClick() }
                    }
                }
            }
            composeRule.waitForIdle()
        }

        // App shell remains responsive and navigable after 50 chaotic transitions
        composeRule.onNodeWithTag("nav_studio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sayan Keyboard").assertIsDisplayed()
    }
}
