package com.reelkit.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reelkit.app.ui.navigation.ReelKitRoute
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReelKitNavigationUiTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var activity: MainActivity

    @Before
    fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity = it }
        composeRule.waitForIdle()
    }

    @After
    fun closeApp() {
        // Avoid ActivityScenario.close() blocking 45s on MuMu TaskTab multi-display teardown.
        runCatching { scenario.onActivity { it.finish() } }
    }

    private fun str(resId: Int): String = activity.getString(resId)

    @Test
    fun bottomBarAndHomeShortcutsAlwaysNavigateCleanly() {
        composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()

        // Tap Tools tab -> Tools screen -> Tap Home tab -> Home returns cleanly.
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Tools.path}").performClick()
        composeRule.onNodeWithText(str(R.string.video_reels)).assertIsDisplayed()
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Home.path}").performClick()
        composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()

        // Tap "See all" shortcut on Home -> Tools screen -> Tap Home tab -> Home returns cleanly.
        composeRule.onNodeWithText(str(R.string.see_all)).performClick()
        composeRule.onNodeWithText(str(R.string.video_reels)).assertIsDisplayed()
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Home.path}").performClick()
        composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()

        // Enter Video Compressor from Tools -> tap Tools tab returns to Tools list.
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Tools.path}").performClick()
        composeRule.onNodeWithTag("tools_list").performScrollToNode(hasTestTag("tool_card_${ReelKitRoute.VideoCompressor.path}"))
        composeRule.onNodeWithTag("tool_card_${ReelKitRoute.VideoCompressor.path}").performClick()
        composeRule.onNodeWithText(str(R.string.choose_video)).assertIsDisplayed()

        composeRule.onNodeWithTag("nav_${ReelKitRoute.Tools.path}").performClick()
        composeRule.onNodeWithText(str(R.string.video_reels)).assertIsDisplayed()

        // Re-enter Video Compressor -> tap Home tab returns cleanly to Home.
        composeRule.onNodeWithTag("tools_list").performScrollToNode(hasTestTag("tool_card_${ReelKitRoute.VideoCompressor.path}"))
        composeRule.onNodeWithTag("tool_card_${ReelKitRoute.VideoCompressor.path}").performClick()
        composeRule.onNodeWithText(str(R.string.choose_video)).assertIsDisplayed()
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Home.path}").performClick()
        composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()

        // Library -> Vault -> Home round-trip.
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Library.path}").performClick()
        composeRule.onNodeWithText(str(R.string.search_library)).assertIsDisplayed()
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Vault.path}").performClick()
        composeRule.onNodeWithTag("nav_${ReelKitRoute.Home.path}").performClick()
        composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()

        // Settings gear -> Settings screen -> Back returns cleanly to Home.
        composeRule.onNodeWithContentDescription(str(R.string.settings)).performClick()
        composeRule.onNodeWithText(str(R.string.language)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(str(R.string.close)).performClick()
        composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()
    }

    @Test
    fun everyToolInToolsOpensAndReturnsToHome() {
        val allTools = listOf(
            ReelKitRoute.VideoCompressor to R.string.video_compressor,
            ReelKitRoute.AudioExtractor to R.string.audio_extractor,
            ReelKitRoute.VerticalBlur to R.string.vertical_blur,
            ReelKitRoute.QuickEdit to R.string.quick_edit,
            ReelKitRoute.FrameGrabber to R.string.frame_grabber,
            ReelKitRoute.StatusSplitter to R.string.status_splitter,
            ReelKitRoute.StatusSaver to R.string.status_saver,
            ReelKitRoute.StickerMaker to R.string.sticker_maker,
            ReelKitRoute.LinkSaver to R.string.link_saver,
            ReelKitRoute.VoiceTools to R.string.voice_tools,
        )
        allTools.forEach { (route, titleRes) ->
            composeRule.onNodeWithTag("nav_${ReelKitRoute.Tools.path}").performClick()
            composeRule.onNodeWithTag("tools_list").performScrollToNode(hasTestTag("tool_card_${route.path}"))
            composeRule.onNodeWithTag("tool_card_${route.path}").performClick()
            composeRule.waitForIdle()
            val acceptNodes = composeRule.onAllNodesWithText(str(R.string.disclaimer_accept)).fetchSemanticsNodes()
            if (acceptNodes.isNotEmpty()) {
                composeRule.onNodeWithText(str(R.string.disclaimer_accept)).performClick()
            }
            composeRule.onNodeWithText(str(titleRes)).assertIsDisplayed()
            composeRule.onNodeWithTag("nav_${ReelKitRoute.Home.path}").performClick()
            composeRule.onNodeWithText(str(R.string.welcome_back)).assertIsDisplayed()
        }
    }
}
