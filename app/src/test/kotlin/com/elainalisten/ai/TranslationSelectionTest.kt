package com.elainalisten.ai

import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import org.junit.Assert.*
import org.junit.Test

class TranslationSelectionTest {
    private val paragraph = "冒頭。おはようございます。終わり。"
    private val article = ReadableArticle("sample", null, listOf(Chapter("chapter", listOf(paragraph, "次の段。"))))

    @Test fun reverseSelectionSendsExactlyTheShownSubstring() {
        val start = paragraph.indexOf("お")
        val end = paragraph.indexOf("終")
        val selection = translationSelection(paragraph, end, start, false)
        assertEquals("おはようございます。", selection)
        assertEquals(selection, translationPrompt(checkNotNull(selection)).input)
        assertNull(translationSelection(paragraph, 0, paragraph.length, true))
        assertNull(translationSelection(paragraph, 0, 0, false))
        assertNull(translationSelection("あ".repeat(4001), 0, 4001, false))
    }

    @Test fun markedAdultWorksAreBlockedBeforeRequest() {
        assertTrue(translationRestricted(article.copy(officialTags = listOf("Ｒ－１８Ｇ"))))
        assertTrue(translationRestricted(article.copy(contentRating = 1)))
        assertFalse(translationRestricted(article))
    }
}
