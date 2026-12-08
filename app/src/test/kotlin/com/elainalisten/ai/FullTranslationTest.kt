package com.elainalisten.ai

import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FullTranslationTest {
    @Test
    fun shrinksTruncatedRequestsAndResumesOnlyUnfinishedFragments() = runBlocking {
        val dao = MemoryTranslations()
        val long = "ながい文章です。".repeat(700)
        val plan = FullTranslationPlan(article(listOf("あ。い。", long)), null)
        val sent = mutableListOf<String>()
        var cancel = true
        val store = FullTranslationStore(dao) { _, prompt ->
            sent += prompt.input
            assertTrue(prompt.input.toByteArray().size <= 1_400)
            assertEquals(4_096, prompt.maxTokens)
            when (prompt.input) {
                "あ。い。" -> throw AiFailure("truncated", truncated = true)
                "あ。" -> "甲。"
                "い。" -> if (cancel) throw CancellationException() else "乙。"
                else -> "长。"
            }
        }
        try {
            store.translate(plan, AiEndpoint.default)
            error("expected cancellation")
        } catch (_: CancellationException) {
            assertFalse(plan.state(dao.loadForWork(plan.workId)).complete)
        }
        assertEquals(listOf("あ。い。", "あ。", "い。"), sent)

        sent.clear()
        cancel = false
        store.translate(plan, AiEndpoint.default)
        assertEquals("い。", sent.first())
        assertFalse("あ。" in sent || "あ。い。" in sent)
        assertEquals(long.length, sent.drop(1).sumOf(String::length))
        val completed = plan.state(dao.loadForWork(plan.workId))
        assertTrue(completed.complete)
        assertEquals("甲。乙。", plan.translated(completed)?.chapters?.single()?.paragraphs?.first())
        assertEquals("あ。い。", plan.article.chapters.single().paragraphs.first())
        sent.clear()
        store.translate(plan, AiEndpoint.default)
        assertTrue(sent.isEmpty())

        val changed = FullTranslationPlan(article(listOf("え。", long)), null)
        assertEquals(plan.workId, changed.workId)
        assertNotEquals(plan.trackId, changed.trackId)
        val stale = changed.state(dao.loadForWork(changed.workId))
        assertTrue(stale.stale)
        assertFalse(stale.complete)
    }

    @Test
    fun chapterScopeSendsOnlyItsParagraphsAndChecksRatingBeforeAnyRequest() = runBlocking {
        val dao = MemoryTranslations()
        val source = article(listOf("第一章。")).let { it.copy(chapters = it.chapters + Chapter("二", listOf("二章。"))) }
        val sent = mutableListOf<String>()
        val store = FullTranslationStore(dao) { _, prompt -> sent += prompt.input; "译文。" }
        val chapter = FullTranslationPlan(source, 1)
        store.translate(chapter, AiEndpoint.default)
        assertEquals(listOf("二章。"), sent)
        assertEquals(listOf("二"), chapter.translated(chapter.state(dao.loadForWork(chapter.workId)))?.chapters?.map { it.title })
        val restricted = FullTranslationPlan(source.copy(chapters = source.chapters + Chapter("三", listOf("R-18"))), null)
        try {
            store.translate(restricted, AiEndpoint.default)
            error("expected restriction")
        } catch (_: AiFailure) {
            assertEquals(listOf("二章。"), sent)
        }
        assertEquals(2, translationSplit("🟣あ"))
    }

    @Test
    fun translatesRequestedParagraphFirstAndBuildsPartialArticle() = runBlocking {
        val dao = MemoryTranslations()
        val plan = FullTranslationPlan(article(listOf("原文甲。", "原文乙。", "原文丙。")), null)
        val sent = mutableListOf<String>()
        var stopAtLast = true
        val store = FullTranslationStore(dao) { _, prompt ->
            sent += prompt.input
            if (prompt.input == "原文丙。" && stopAtLast) throw CancellationException()
            "译${prompt.input}"
        }

        try {
            store.translate(plan, AiEndpoint.default, start = 0 to 1)
            error("expected cancellation")
        } catch (_: CancellationException) { }

        assertEquals(listOf("原文乙。", "原文甲。", "原文丙。"), sent)
        val rows = dao.loadForWork(plan.workId)
        val state = plan.state(rows)
        assertTrue(state.isCompleted(0, 1))
        assertEquals(listOf("译原文甲。", "译原文乙。", "原文丙。"), plan.partial(state).chapters.single().paragraphs)
        assertEquals(null, plan.translated(state))
        stopAtLast = false
    }

    private fun article(paragraphs: List<String>) =
        ReadableArticle("作品", "https://example.org/story", listOf(Chapter("一", paragraphs)))

    private class MemoryTranslations : TranslationDao {
        private val rows = MutableStateFlow<List<SavedTranslation>>(emptyList())

        override fun forWork(workId: String) = rows.map { it.filter { row -> row.workId == workId } }

        override suspend fun loadForWork(workId: String) = rows.value.filter { it.workId == workId }

        override suspend fun save(translation: SavedTranslation) {
            rows.value = rows.value.filterNot {
                it.workId == translation.workId && it.chapter == translation.chapter &&
                    it.paragraph == translation.paragraph && it.original == translation.original
            } + translation
        }
    }
}
