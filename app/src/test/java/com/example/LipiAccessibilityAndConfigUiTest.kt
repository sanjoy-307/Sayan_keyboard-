package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w840dp-h480dp")
class LipiAccessibilityAndConfigUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setLargeFontScale() {
        RuntimeEnvironment.setFontScale(1.5f)
    }

    @Test
    fun `ui_01_large_font_150_percent_and_landscape_tablet_render_all_tabs`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_studio").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_ai_lab").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI & Multimodal Lab").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_rag_agents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Memory, RAG & AI Agents").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Customization & Privacy").assertIsDisplayed()
    }

    @Test
    fun `ui_02_customize_theme_and_privacy_controls_accessible`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()

        // Privacy tab switch toggles incognito and reflects in Studio banner
        composeRule.onNodeWithTag("cust_tab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("privacy_incognito_switch").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_studio").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText("Incognito Mode — Zero history & cloud upload paused", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Incognito Mode — Zero history & cloud upload paused", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Restore default off
        composeRule.onNodeWithTag("sandbox_incognito_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
    }
}
