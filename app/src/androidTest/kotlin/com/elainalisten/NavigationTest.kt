package com.elainalisten

import android.view.KeyEvent
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class NavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeAndBottomBarReachAllPrimaryPages() {
        compose.runOnIdle { (compose.activity.application as ElainaApplication).browser.showHome() }
        compose.onNodeWithTag("home-input").assertIsDisplayed()
        compose.onNodeWithTag("tab-home").assertIsSelected()
        compose.onNodeWithTag("mini-player").assertDoesNotExist()
        compose.onNodeWithTag("tab-browser").performClick().assertIsSelected()
        compose.onNodeWithText(text(R.string.browser_empty)).assertIsDisplayed()
        compose.onNodeWithTag("tab-my").performClick().assertIsSelected()
        compose.onAllNodesWithText(text(R.string.my_shelf))[0].assertIsDisplayed()
        compose.onNodeWithTag("tab-comic").performClick().assertIsSelected()
        compose.onNodeWithText("导入").assertIsDisplayed()
        compose.onNodeWithTag("tab-home").performClick()
        compose.onNodeWithContentDescription(text(R.string.nav_creative)).performClick()
        compose.onNodeWithContentDescription(text(R.string.creative_add)).assertIsDisplayed()

        compose.onNodeWithTag("tab-bookmarks").assertDoesNotExist()
        compose.onNodeWithTag("tab-queue").assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
        compose.onNodeWithTag("tab-home").assertIsSelected()
        compose.onNodeWithTag("home-bookmarks").performClick()
        compose.onNodeWithText(text(R.string.bookmarks_empty)).assertIsDisplayed()

        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
        compose.onNodeWithTag("home-queue").performClick()
        compose.onNodeWithText(text(R.string.nav_queue)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
        compose.onNodeWithTag("tab-home").assertIsSelected()
        compose.onNodeWithTag("tab-home").assertIsDisplayed()

        compose.onNodeWithTag("tab-browser").performClick()
        compose.onNodeWithText(text(R.string.browser_empty)).assertIsDisplayed()
    }

    @Test
    fun creativeHomeOpensStorySetupDirectly() {
        compose.onNodeWithContentDescription(text(R.string.nav_creative)).performClick()
        compose.onNodeWithText("我的作品").assertDoesNotExist()
        compose.onAllNodesWithContentDescription(text(R.string.creative_add)).assertCountEquals(1)
        compose.onNodeWithContentDescription(text(R.string.creative_add)).performClick()
        compose.onNodeWithText("AI 故事生成设置").assertIsDisplayed()
    }

    @Test
    fun voicePageReturnsToItsEntryPoint() {
        compose.onNodeWithTag("tab-my").performClick()
        compose.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
        compose.onNodeWithText(text(R.string.nav_settings)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.nav_voices)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.voice_default_label)).assertIsDisplayed()

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText(text(R.string.nav_settings)).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("tab-home").assertIsDisplayed()
    }

    @Test
    fun selectedPageSurvivesActivityRecreation() {
        compose.onNodeWithTag("home-bookmarks").performClick()
        compose.onNodeWithText(text(R.string.bookmarks_empty)).assertIsDisplayed()

        compose.activityRule.scenario.recreate()

        compose.onNodeWithTag("tab-bookmarks").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.bookmarks_empty)).assertIsDisplayed()
    }

    @Test
    fun homeInputRejectsHttpAndStartsReadingPlainText() {
        compose.onNodeWithTag("home-input").performClick()
        compose.onNodeWithText(text(R.string.article_start)).assertIsNotEnabled()
        compose.onNodeWithTag("manual-reading-text").performTextInput("http://example.invalid/")
        compose.onNodeWithText(text(R.string.article_start)).performClick()
        compose.onNodeWithText(text(R.string.browser_unsupported)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.dismiss)).performClick()
        compose.onNodeWithTag("home-input").performClick()
        compose.onNodeWithTag("manual-reading-text").performTextInput("月光越过窗台，落在地板上。".repeat(5))
        compose.onNodeWithText(text(R.string.article_start)).performClick()
        compose.onNodeWithTag("player-cover").assertIsDisplayed()
        compose.onNodeWithTag("tab-home").assertDoesNotExist()
        compose.waitUntil(timeoutMillis = 15_000) { compose.activity.reading.resume.value != null }
        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
        compose.onNodeWithTag("mini-player").assertIsDisplayed()
        compose.onNodeWithTag("home-recent").assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.bookmarks_resume)).performScrollTo().performClick()
        compose.onNodeWithTag("player-cover").assertIsDisplayed()
        compose.onNodeWithTag("tab-home").assertDoesNotExist()
        compose.runOnIdle { compose.activity.reading.pause() }
    }

    private fun text(id: Int): String = compose.activity.getString(id)
}
