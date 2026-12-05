package com.elainalisten

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.article.Chapter
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.ReadableArticle
import com.elainalisten.browser.PixivPageReader
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.NovelRecommendations
import com.elainalisten.data.RecommendationLibrary
import com.elainalisten.data.RecommendationNotice
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PixivTagBackfillTest {
    @Test
    fun backfillIncludesWorksWithAuthorsAndResumesAfterRateLimit() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, BookmarkDatabase::class.java).build()
        try {
            val library = RecommendationLibrary(db)
            for (id in listOf("11", "12", "13")) {
                val article = ReadableArticle("旧藏 $id", PixivNovel.url(id), listOf(Chapter("", listOf("海边的旧书。"))),
                    officialTags = if (id == "13") listOf("星际") else emptyList(),
                    authorId = if (id == "13") "13" else null)
                db.bookmarks().insert(Bookmark(id, article.title, article.sourceUrl, Bookmark.encodeArticle(article),
                    0, 0, 0, 0, 0, "matcha", 1f, System.currentTimeMillis()))
            }
            library.recordMetadata("pixiv:11", emptyList(), "7", null)
            library.editWork("pixiv:11", listOf("悬疑"), listOf("奇幻"))
            val requests = mutableListOf<String>()
            val notices = mutableListOf<RecommendationNotice>()
            var limited = true
            val path = Regex("/ajax/novel/(\\d+)")
            val pixiv = PixivPageReader { script ->
                val id = path.find(script.replace("\\/", "/"))?.groupValues?.get(1)
                if (id != null) {
                    requests += id
                    JSONObject().put("started", true)
                } else if (requests.last() == "12") {
                    JSONObject().put("status", if (limited) 429 else 404)
                } else {
                    val body = JSONObject().put("id", requests.last()).put("tags", JSONArray().put("ファンタジー"))
                    JSONObject().put("value", JSONObject().put("error", false).put("body", body))
                }
            }
            val recommendations = NovelRecommendations(context, library) { fetch -> fetch(pixiv) }
            recommendations.backfillPixivTags { notices += it }
            assertEquals(listOf(RecommendationNotice.Limited), notices)
            assertEquals(listOf("12"), library.pendingPixivTagIds())
            val work = checkNotNull(db.recommendations().work("pixiv:11"))
            assertEquals("奇幻", work.pixiv)
            assertEquals(listOf("悬疑"), work.tags())
            assertEquals("7", work.authorId)

            limited = false
            recommendations.backfillPixivTags { notices += it }
            assertEquals(listOf("11", "12", "12"), requests)
            assertTrue(library.pendingPixivTagIds().isEmpty())
            assertEquals(1, notices.size)
        } finally {
            db.close()
        }
        Unit
    }
}
