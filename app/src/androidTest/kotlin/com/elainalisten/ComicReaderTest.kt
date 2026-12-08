package com.elainalisten

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.elainalisten.comic.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import java.io.File
import java.util.UUID

class ComicReaderTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun readsLocalPagesInBothDirectionsAndRestoresPosition() {
        val app = compose.activity.application as ElainaApplication
        val image = File.createTempFile("comic-test", ".png", app.cacheDir)
        val bitmap = Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888)
        image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val source = UUID.randomUUID().toString()
        val work = ComicWork("local:$source", "local", source, "测试漫画 $source", null, "test", null, 0, 1,
            readingMode = ComicReadingMode.RightToLeft)
        val chapter = ComicChapter(work.id, "main", "第一章", 0, 3, "test")
        runBlocking {
            app.comics.save(work, listOf(chapter), List(3) { ComicPage(work.id, chapter.chapterId, it, image.toURI().toString(), 32, 64) })
        }
        try {
            compose.onNodeWithTag("tab-comic").performClick()
            compose.onNodeWithText(work.title).performClick()
            compose.onNodeWithText("1 / 3").assertIsDisplayed()
            compose.onNodeWithContentDescription("第 1 页").performTouchInput { click(center.copy(x = width * 0.15f)) }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("2 / 3").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("返回").performClick()
            compose.waitUntil(5_000) { runBlocking { app.comics.dao.progress(work.id)?.page == 1 } }
            compose.onAllNodesWithText(work.title).onLast().performClick()
            compose.onNodeWithText("2 / 3").assertIsDisplayed()
            compose.onNodeWithContentDescription("阅读设置").performClick()
            compose.onNodeWithText("从左到右").performClick()
            compose.waitUntil(5_000) { runBlocking { app.comics.dao.work(work.id)?.readingMode == ComicReadingMode.LeftToRight } }
            compose.onNodeWithContentDescription("第 2 页").performTouchInput { click(center.copy(x = width * 0.85f)) }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("3 / 3").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("返回").performClick()
            compose.waitUntil(5_000) { runBlocking { app.comics.dao.progress(work.id)?.page == 2 } }
            assertEquals(2, runBlocking { app.comics.dao.progress(work.id)?.page })
            compose.onAllNodesWithText(work.title).onLast().performClick()
            compose.onNodeWithContentDescription("阅读设置").performClick()
            compose.onNodeWithText("上下连续滚动").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("第 3 页").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("第 3 页").performTouchInput { swipeDown() }
            compose.onNodeWithContentDescription("返回").performClick()
            compose.waitUntil(5_000) {
                val stored = runBlocking { app.comics.dao.progress(work.id) }
                stored != null && (stored.page < 2 || stored.fraction > 0)
            }
            val stored = runBlocking { app.comics.dao.progress(work.id) }!!
            compose.onAllNodesWithText(work.title).onLast().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("${stored.page + 1} / 3").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("返回").performClick()
        } finally {
            runBlocking {
                app.comics.dao.removeWork(work.id)
            }
            image.delete()
        }
    }
}
