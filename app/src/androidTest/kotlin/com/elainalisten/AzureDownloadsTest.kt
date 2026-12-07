package com.elainalisten

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.tts.AzureDownloads
import com.elainalisten.tts.DownloadItem
import com.elainalisten.tts.SpeechAudio
import com.elainalisten.tts.Voice
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AzureDownloadsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun downloadConfirmationCenterOriginalAndPlaybackUseTheSavedAudio() {
        val activity = compose.activity
        val app = activity.application as PlaybackTestApplication
        val reading = activity.reading
        val title = "下载中心验证 ${UUID.randomUUID()}"
        val text = "薄雾沿海岸散开。"
        val article = ReadableArticle(title, null, listOf(Chapter(title, listOf(text, "……", "渔船驶向港口。"))))
        val networkCalls = AtomicInteger()
        app.azureSpeechOverride = {
            networkCalls.incrementAndGet()
            SpeechAudio(FloatArray(24_000), 24_000)
        }
        try {
            compose.runOnIdle { reading.playArticle(article, voice = Voice.AzureXiaoxiao) }
            compose.waitUntil(10_000) { reading.state.value.readyParts == 3 }
            compose.runOnIdle { reading.pause() }
            val id = runBlocking { withContext(Dispatchers.Main.immediate) { reading.putBookmark(article) } }
            compose.onNodeWithTag("tab-home").performClick()
            compose.onNodeWithTag("home-bookmarks").performClick()
            compose.onNodeWithTag("bookmark-actions-$id").performClick()
            compose.onNodeWithText(activity.getString(R.string.library_download_audio)).performClick()
            compose.onNodeWithText(activity.getString(R.string.download_confirm_title)).assertIsDisplayed()
            awaitText("预估大小", substring = true)
            awaitText("预估耗时", substring = true)
            compose.onNodeWithTag("confirm-article-download").performClick()
            compose.waitUntil(10_000) { app.downloads.items.value.any { it.title == title && it.complete && !it.downloading } }
            val download = app.downloads.items.value.single { it.title == title }
            val play = compose.onNodeWithTag("download-play-${download.id}")
            play.performScrollTo().assertIsDisplayed()
            assertEquals(4, networkCalls.get())

            app.azureSpeechOverride = {
                networkCalls.incrementAndGet()
                error("Offline playback tried to use Azure")
            }
            compose.onNodeWithText(activity.getString(R.string.read_original)).performClick()
            awaitText(text)
            compose.onNodeWithText(text).assertIsDisplayed()
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            play.performScrollTo().performClick()
            compose.waitUntil(10_000) { reading.state.value.playing && reading.state.value.article?.title == title }
            compose.waitUntil(10_000) { reading.state.value.readyParts == 3 }
            assertEquals(4, networkCalls.get())
            compose.onNodeWithContentDescription(activity.getString(R.string.navigate_back)).performClick()
            play.performScrollTo().assertIsDisplayed()
        } finally {
            compose.runOnIdle { reading.pause() }
            runBlocking { reading.removeBookmark(Bookmark.idFor(article)) }
            app.azureSpeechOverride = null
            app.downloads.items.value.firstOrNull { it.title == title }?.let { app.downloads.delete(it.id) }
        }
    }

    @Test
    fun cancelledDownloadReopensAtItsLastCompletePacketAndDeletesItsOwnStorage() = runBlocking {
        val app = compose.activity.application
        val title = "下载断点验证 ${UUID.randomUUID()}"
        val article = ReadableArticle(title, null, listOf(
            Chapter("第一章", listOf("第一段正文。", "第二段正文。")),
            Chapter("第二章", listOf("……", "结尾正文。")),
        ))
        val startedSecond = CompletableDeferred<Unit>()
        val initial = AzureDownloads(app) { _, text, _ ->
            if (text == "第二段正文。") {
                startedSecond.complete(Unit)
                awaitCancellation()
            }
            SpeechAudio(floatArrayOf(0.25f, 0.5f), 24_000)
        }
        initial.start(article, Voice.AzureYunxi, 80)
        withTimeout(10_000) { startedSecond.await() }
        val id = initial.awaitItem(title) { it.ready == 1 }.id
        initial.cancel(id)
        val partial = initial.awaitItem(title) { !it.downloading }
        val archiveFile = File(app.filesDir, "offline-articles/$id.pcm")
        try {
            archiveFile.appendBytes(byteArrayOf(0, 0, 0, 8, 0, 0))
            val requests = mutableListOf<String>()
            val reopened = AzureDownloads(app) { _, text, _ ->
                requests += text
                SpeechAudio(floatArrayOf(0.5f, 0.25f), 24_000)
            }
            val recovered = reopened.awaitItem(title) { it.ready == 1 }
            assertEquals(partial.bytes, recovered.bytes)
            assertEquals(article, reopened.article(id)?.article)
            reopened.resume(id)
            val finished = reopened.awaitItem(title) { it.complete && !it.downloading }
            assertEquals(listOf("第二段正文。", "结尾正文。"), requests)
            assertEquals(Voice.AzureYunxi, finished.voice)
            assertEquals(archiveFile.length(), finished.bytes)
            assertEquals(0.25f, reopened.audio(id, 0, 0)?.samples?.first())
            assertTrue(reopened.audio(id, 1, 0)?.samples?.all { it == 0f } == true)
            assertNotNull(reopened.audio(id, 1, 1))
            val long = article.copy(chapters = listOf(Chapter(title, List(100) { "小说第${it + 1}段。" })))
            assertTrue(reopened.estimate(long, 80).seconds >= 360)
            reopened.delete(id)
            withTimeout(10_000) { reopened.items.first { rows -> rows.none { it.id == id } } }
            assertTrue(!archiveFile.exists())
        } finally {
            if (archiveFile.isFile) archiveFile.delete()
        }
    }

    private fun awaitText(text: String, substring: Boolean = false) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private suspend fun AzureDownloads.awaitItem(title: String, predicate: (DownloadItem) -> Boolean): DownloadItem =
        withTimeout(10_000) {
            items.first { rows -> rows.any { it.title == title && predicate(it) } }.first { it.title == title }
        }
}
