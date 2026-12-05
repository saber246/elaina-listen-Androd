package com.elainalisten

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.ui.TranslationDialog
import com.elainalisten.ui.TranslationTarget
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TranslationDialogTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun sendsReviewedSelectionOnlyAndSavesSeparateTranslation() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ElainaApplication
        val previous = app.aiSettings.enabled.value
        val id = "translation-test-${UUID.randomUUID()}"
        val text = "前の文。こんにちは。次の文。"
        val article = ReadableArticle("test", null, listOf(Chapter("chapter", listOf(text))))
        val target = TranslationTarget(id, 0, 0, text, onlyParagraph = true)
        val sent = AtomicReference<String>()
        try {
            app.aiSettings.enable(true)
            compose.runOnIdle {
                compose.activity.setContent {
                    TranslationDialog(app, article, target, onClose = {}, translate = { _, prompt ->
                        sent.set(prompt.input)
                        "你好。"
                    })
                }
            }
            compose.onNodeWithTag("translation-selection").performSemanticsAction(SemanticsActions.SetSelection) {
                assertTrue(it(4, 10, false))
            }
            compose.onNodeWithText("预览发送内容").performClick()
            compose.onNodeWithTag("translation-send-text").assertIsDisplayed()
            compose.onNodeWithTag("translation-send").assertIsNotEnabled()
            assertNull(sent.get())
            compose.onNodeWithTag("translation-terms").performClick()
            compose.onNodeWithTag("translation-send").performClick()
            compose.onNodeWithText("你好。").assertIsDisplayed()
            assertEquals("こんにちは。", sent.get())
            assertTrue(runBlocking { app.database.translations().forWork(id).first().isEmpty() })
            compose.onNodeWithText("保存译文").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                runBlocking { app.database.translations().forWork(id).first().isNotEmpty() }
            }
            val saved = runBlocking { app.database.translations().forWork(id).first().single() }
            assertEquals("こんにちは。", saved.original)
            assertEquals("你好。", saved.translation)
            assertEquals(text, article.chapters.single().paragraphs.single())
        } finally {
            app.aiSettings.enable(previous)
        }
    }
}
