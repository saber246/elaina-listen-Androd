package com.elainalisten

import android.content.Context
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.content.edit
import com.elainalisten.ai.FullTranslationPlan
import com.elainalisten.ai.SavedTranslation
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.data.WorkProgress
import com.elainalisten.tts.SpeechAudio
import com.elainalisten.tts.Voice
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReaderExperienceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun readingBackgroundPreviewsInPlaceAndManualScrollingCanReturnToPlayback() {
        val activity = compose.activity
        val reading = activity.reading
        val prefs = activity.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val previous = prefs.getString("reader_background", null)
        val article = article(List(36) { "第 ${it + 1} 段。${"窗外的树影落在地上。".repeat(10)}" })
        try {
            openOriginal(article)
            val body = compose.onNodeWithTag("article-body")
            val before = body.captureToImage().toPixelMap()[1, 1]
            compose.onNodeWithContentDescription("阅读设置").performClick()
            compose.onNodeWithText("护眼纸色").performClick()
            assertNotEquals(before, body.captureToImage().toPixelMap()[1, 1])
            assertFalse(reading.state.value.playRequested)

            body.performTouchInput { swipeUp() }
            compose.onNodeWithText("回到朗读位置").assertIsDisplayed()
            compose.runOnIdle { reading.seekTo(500) }
            compose.onNodeWithText("回到朗读位置").assertIsDisplayed().performClick()
            compose.onNodeWithTag("article-paragraph-0-0").assertIsDisplayed()
        } finally {
            compose.runOnIdle { reading.pause() }
            prefs.edit { putString("reader_background", previous) }
        }
    }

    @Test
    fun viewingOriginalOrTranslationDoesNotSwitchPlaybackUntilListenIsPressed() {
        val app = compose.activity.application as PlaybackTestApplication
        val reading = compose.activity.reading
        val article = article(listOf("原文第一句。", "原文第二句。"))
        val plan = FullTranslationPlan(article, null)
        runBlocking {
            for ((chapter, paragraph, text) in plan.paragraphs) {
                app.database.translations().save(SavedTranslation(plan.workId, chapter, paragraph,
                    plan.key(0, text.length), "译文第 ${paragraph + 1} 段。", "test", "test"))
            }
            app.database.progress().put(WorkProgress(plan.trackId, 0, 1, 1, 100, 100,
                Voice.AzureYunxi.id, 1f, 80, false, 1))
        }
        try {
            openOriginal(article)
            compose.waitUntil(8_000) { compose.onAllNodesWithText("译文").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("译文").performClick()
            compose.onNodeWithText("译文第 1 段。").assertIsDisplayed()
            assertNull(reading.state.value.translationId)
            assertFalse(reading.state.value.playRequested)

            compose.onNodeWithText("朗读译文").performClick()
            compose.waitUntil(8_000) { reading.state.value.translationId == plan.trackId && reading.state.value.playing }
            assertEquals(1, reading.state.value.paragraphIndex)
            assertEquals(Voice.AzureYunxi, reading.state.value.voice)
            compose.onNodeWithText("原文").performClick()
            compose.onNodeWithText("原文第一句。").assertIsDisplayed()
            assertEquals(plan.trackId, reading.state.value.translationId)
        } finally {
            compose.runOnIdle { reading.pause() }
        }
    }

    @Test
    fun downloadCenterResumesSavedChapterAndStillOffersRestart() {
        val app = compose.activity.application as PlaybackTestApplication
        val reading = compose.activity.reading
        val article = article(listOf("第一章的文字。"), listOf("第二章的文字。"))
        val id = Bookmark.idFor(article)
        app.azureSpeechOverride = { SpeechAudio(FloatArray(120_000), 24_000) }
        app.downloads.start(article, Voice.AzureXiaoxiao, 80)
        try {
            compose.waitUntil(12_000) { app.downloads.items.value.any { it.title == article.title && it.complete } }
            runBlocking {
                app.database.progress().put(WorkProgress(id, 1, 0, 0, 1_100, 1_100,
                    Voice.AzureXiaoxiao.id, 1.2f, 80, false, 1))
            }
            app.azureSpeechOverride = { error("Offline playback requested synthesis") }
            compose.onNodeWithTag("home-downloads").performScrollTo().performClick()
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText("继续离线听", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("继续离线听", substring = true).performClick()
            compose.waitUntil(8_000) { reading.state.value.playing && reading.state.value.article == article }
            assertEquals(1, reading.state.value.chapterIndex)
            assertEquals(1.2f, reading.state.value.speed)
            assertTrue(reading.state.value.positionMs >= 1_100)
            compose.runOnIdle { reading.pause() }
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.navigate_back)).performClick()
            compose.onNodeWithText("从头播放").performClick()
            compose.waitUntil(8_000) { reading.state.value.playing && reading.state.value.chapterIndex == 0 }
        } finally {
            compose.runOnIdle { reading.pause() }
            app.azureSpeechOverride = null
            app.downloads.items.value.firstOrNull { it.title == article.title }?.let { app.downloads.delete(it.id) }
        }
    }

    private fun openOriginal(article: ReadableArticle) {
        val reading = compose.activity.reading
        compose.runOnIdle { reading.playArticle(article, voice = Voice.AzureXiaoxiao) }
        compose.waitUntil(8_000) { reading.state.value.readyParts > 0 }
        compose.runOnIdle { reading.pause() }
        compose.onNodeWithTag("mini-player").performClick()
        compose.onNodeWithTag("player-original").performScrollTo().performClick()
    }

    private fun article(vararg paragraphs: List<String>) = ReadableArticle(
        "阅读体验 ${UUID.randomUUID()}", null,
        paragraphs.mapIndexed { index, text -> Chapter("第 ${index + 1} 章", text) },
    )
}
