package com.elainalisten

import android.graphics.Bitmap
import android.content.res.Configuration
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.article.ArticleExtractor
import com.elainalisten.data.Bookmark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import com.elainalisten.tts.SpeechAudio
import com.elainalisten.tts.Voice
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlayerLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun bookmarkAndQueueButtonsToggleAndSeekControlsRecoverWhenAudioIsReady() {
        val reading = compose.activity.reading
        val article = checkNotNull(ArticleExtractor.fromText("窗台上落着一片叶子。".repeat(20), "播放器按钮测试"))
        val id = Bookmark.idFor(article)
        val audioReady = CompletableDeferred<Unit>()
        val app = compose.activity.application as PlaybackTestApplication
        app.azureSpeechOverride = {
            audioReady.await()
            SpeechAudio(FloatArray(24_000), 24_000)
        }
        fun action(resource: Int) = compose.onNodeWithContentDescription(compose.activity.getString(resource))
        try {
            compose.runOnIdle { reading.playArticle(article, voice = Voice.AzureXiaoxiao) }
            compose.onNodeWithTag("mini-player").performClick()
            val progress = compose.onNodeWithTag("player-progress")
            progress.performScrollTo().assertIsNotEnabled()
            action(R.string.player_forward_30).performScrollTo().assertIsNotEnabled()
            action(R.string.player_rewind_30).assertIsNotEnabled()

            action(R.string.bookmarks_save).performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.bookmarks.value.any { it.id == id } }
            action(R.string.bookmarks_saved).assertIsEnabled().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.dismiss)).performClick()
            action(R.string.bookmarks_saved).performClick()
            compose.onNode(hasText(compose.activity.getString(R.string.bookmarks_remove)) and hasClickAction()).performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.bookmarks.value.none { it.id == id } }

            action(R.string.queue_add).performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.queue.value.any { it.id == id } }
            action(R.string.queue_item_added).assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.queue.value.none { it.id == id } }

            audioReady.complete(Unit)
            compose.waitUntil(timeoutMillis = 15_000) { reading.state.value.readyDurationMs > 0 }
            progress.assertIsEnabled()
            action(R.string.player_forward_30).performScrollTo().assertIsEnabled()
            action(R.string.player_rewind_30).assertIsEnabled()
        } finally {
            audioReady.complete(Unit)
            app.azureSpeechOverride = null
            compose.runOnIdle {
                reading.pause()
                reading.removeQueueEntry(id)
            }
            runBlocking { reading.removeBookmark(id) }
        }
    }

    @Test
    fun playerControlsStayReachableWhileDetailsScroll() {
        val reading = compose.activity.reading
        val sample = checkNotNull(ArticleExtractor.fromText(
            "夕阳穿过窗户照在桌上。她把书翻到最后一页，抬头看见远处的灯亮了。".repeat(15),
            "黄昏后的图书馆",
        ))
        try {
            compose.runOnIdle {
                reading.setSpeed(1f)
                reading.playArticle(sample, voice = Voice.AzureXiaoxiao)
                reading.pause()
            }
            compose.onNodeWithTag("mini-player").performClick()
            val toggle = compose.onNodeWithTag("player-toggle")
            val seek = compose.onNodeWithTag("player-progress")
            compose.onNodeWithTag("tab-home").assertDoesNotExist()
            compose.onNodeWithTag("mini-player").assertDoesNotExist()
            compose.onNodeWithTag("player-cover").assertIsDisplayed()
            toggle.performScrollTo().assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            seek.performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("player-original").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.sleep_title))
                .performScrollTo().performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.sleep_start)).assertIsDisplayed()
            val arguments = InstrumentationRegistry.getArguments()
            if (arguments.getString("capturePlayer") == "true") {
                compose.waitUntil(timeoutMillis = 15_000) { !reading.state.value.generating }
                compose.runOnIdle { reading.seekTo(42_000L) }
                val screen = compose.onRoot().captureToImage().asAndroidBitmap()
                File(compose.activity.cacheDir, "player-layout-preview.png").outputStream().use {
                    check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally {
            compose.runOnIdle { reading.pause() }
        }
    }
}
