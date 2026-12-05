package com.elainalisten

import androidx.compose.ui.test.onAllNodesWithTag

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.lifecycleScope
import com.elainalisten.article.PixivEntry
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.PixivCatalog
import com.elainalisten.data.QueueEntry
import com.elainalisten.tts.Voice
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SeriesLibraryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun libraryDisplaysStoredCharacterCountsAndUnknownQueueLinks() {
        val reader = compose.activity.reading
        val database = BookmarkDatabase.open(compose.activity)
        val body = "字".repeat(12_000)
        val title = "收藏与听单长标题回归测试".repeat(8)
        val article = ReadableArticle(title, "https://example.test/count-test",
            listOf(Chapter("正文", listOf(body))))
        val id = Bookmark.idFor(article)
        val link = QueueEntry.fromLink("仅链接测试", "https://example.test/count-link")
        try {
            appCall {
                assertEquals(id, reader.putBookmark(article))
                database.queue().append(listOf(link))
                assertEquals(1, reader.addToQueue(article))
                assertEquals(12_000, database.bookmarks().find(id)?.characterCount)
                assertEquals(12_000, database.queue().find(id)?.characterCount)
                assertEquals(null, database.queue().find(link.id)?.characterCount)
            }
            compose.onNodeWithTag("home-bookmarks").performClick()
            assertTwoLineTitle(title)
            compose.onNodeWithText("1.2 万字").assertIsDisplayed()
            compose.onNodeWithText("example.test · 1.2 万字").assertDoesNotExist()
            val actions = compose.onNodeWithTag("bookmark-actions-$id")
            actions.performClick()
            compose.onNodeWithText(text(R.string.queue_remove)).assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reader.queue.value.none { it.id == id } }
            actions.performClick()
            compose.onNodeWithText(text(R.string.queue_add)).assertIsEnabled().performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reader.queue.value.any { it.id == id } }
            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.onNodeWithTag("home-queue").performClick()
            assertTwoLineTitle(title)
            compose.onNodeWithText("1.2 万字").assertIsDisplayed()
            compose.onNode(hasTestTag("queue-${link.id}") and hasText("字数待获取")).assertExists()
        } finally {
            appCall {
                reader.removeBookmark(id)
                database.queue().remove(id)
                database.queue().remove(link.id)
            }
            database.close()
        }
    }

    @Test
    fun libraryAndQueueShowFullSeriesCountWhenOnlyOneEpisodeIsSaved() {
        val activity = compose.activity
        val app = activity.application as ElainaApplication
        val reader = activity.reading
        val database = BookmarkDatabase.open(activity)
        val seriesId = "633100"
        val episodeId = "633101"
        val seriesTitle = "总话数显示测试"
        val title = "测试展开的系列长标题".repeat(8)
        val url = PixivNovel.url(episodeId)
        val article = ReadableArticle(title, url, listOf(Chapter(title, listOf("窗外落下细雨。"))),
            pixivSeries = PixivSeries(seriesId, seriesTitle, null, 1))
        val id = Bookmark.idFor(article)
        val catalog = PixivCatalog(seriesId, seriesTitle, listOf(
            PixivEntry(episodeId, title, 1),
            PixivEntry("633102", "下一话", 2),
            PixivEntry("633103", "无法打开的一话", 3, available = false),
        ))
        val seriesHeader = "bookmark-series-$seriesId"
        val seriesUrl = PixivNovel.seriesUrl(seriesId)
        val fixture = """
            <title>$seriesTitle</title><script>
              window.fetch = async uri => {
                const body = uri.endsWith('/content_titles') ? ${catalog.encode().entries} : {};
                return new Response(JSON.stringify({error: false, body}));
              };
            </script>
        """.trimIndent()
        try {
            compose.onNodeWithText(text(R.string.home_browse_action)).performScrollTo().performClick()
            compose.runOnIdle { app.browser.view().loadDataWithBaseURL(seriesUrl, fixture, "text/html", "UTF-8", seriesUrl) }
            compose.waitUntil(timeoutMillis = 15_000) { reader.catalogs.value[seriesId]?.entries?.size == 3 }
            appCall {
                assertEquals(id, reader.putBookmark(article))
                assertEquals(1, reader.addToQueue(article))
            }
            compose.waitUntil(timeoutMillis = 10_000) {
                reader.bookmarks.value.any { it.id == id } && reader.queue.value.any { it.id == id }
            }
            compose.onNodeWithTag("tab-home").performClick()
            compose.onNodeWithTag("home-bookmarks").performClick()
            compose.onNode(hasText("共 3 话") and hasAnyAncestor(hasTestTag(seriesHeader)),
                useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag(seriesHeader).performClick()
            assertTwoLineTitle("1 · $title")

            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.onNodeWithTag("home-queue").performClick()
            compose.onNode(hasText("共 3 话") and hasAnyAncestor(hasTestTag("queue-$id")),
                useUnmergedTree = true).assertIsDisplayed()
        } finally {
            appCall {
                reader.removeBookmark(id)
                database.queue().remove(id)
                withContext(Dispatchers.IO) {
                    database.openHelper.writableDatabase.execSQL("DELETE FROM pixiv_catalogs WHERE id = ?", arrayOf(seriesId))
                }
            }
            database.close()
        }
    }

    @Test
    fun seriesAddsOnlyMissingWorksRetriesAnEpisodeAndPreservesItsNumberAfterRename() {
        val activity = compose.activity
        val app = activity.application as ElainaApplication
        val reader = activity.reading
        val database = BookmarkDatabase.open(activity)
        val series = "631100"
        val firstId = "631101"
        val secondId = "631102"
        val tenthId = "631110"
        val firstKey = Bookmark.idForUrl(PixivNovel.url(firstId))
        val secondKey = Bookmark.idForUrl(PixivNovel.url(secondId))
        val title = "系列收藏回归测试"
        val url = PixivNovel.seriesUrl(series)
        fun novel(id: String, name: String) = JSONObject().put("id", id).put("title", name)
            .put("content", "沿着河岸慢慢走。".repeat(100))
            .put("seriesNavData", JSONObject().put("seriesId", series).put("title", title))
        val first = novel(firstId, "开场")
        val second = novel(secondId, "中场")
        val tenth = novel(tenthId, "尾声")
        val entries = JSONArray()
            .put(JSONObject().put("id", tenthId).put("title", "尾声").put("order", 10).put("available", false))
            .put(JSONObject().put("id", secondId).put("title", "中场").put("order", 2))
            .put(JSONObject().put("id", firstId).put("title", "开场").put("order", 1))
        val fixture = """
            <title>$title</title><script>
              window.fetch = async uri => {
                const body = uri.endsWith('/content_titles') ? $entries :
                  uri.endsWith('/$firstId') ? $first : uri.endsWith('/$secondId') ? $second : $tenth;
                return new Response(JSON.stringify({error: false, body}));
              };
            </script><article>$title</article>
        """.trimIndent()
        try {
            compose.onNodeWithText(text(R.string.home_browse_action)).performScrollTo().performClick()
            compose.runOnIdle { app.browser.view().loadDataWithBaseURL(url, fixture, "text/html", "UTF-8", url) }
            awaitText(R.string.bookmarks_save_series)
            compose.waitUntil(timeoutMillis = 15_000) { reader.catalogs.value[series]?.entries?.size == 3 }
            val original = checkNotNull(PixivNovel.parse(firstId, first))
            val alias = original.copy(sourceUrl = "https://www.pixiv.net/en/novel/show.php?id=$firstId&from=series")
            assertEquals(firstKey, appCall { reader.putBookmark(alias) })
            assertEquals(1, appCall { reader.addToQueue(alias) })
            assertEquals(0, appCall { reader.addToQueue(original) })
            assertEquals(1, appCall { reader.addPixivSeries(series) })
            compose.onNodeWithText(text(R.string.bookmarks_save_series)).performClick()
            compose.waitUntil(timeoutMillis = 15_000) {
                reader.seriesImports.value.isEmpty() && reader.catalogs.value[series]?.failed == setOf(tenthId)
            }
            compose.onNodeWithText(compose.activity.getString(R.string.series_import_progress, 2, 3)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.series_retry_episode)).performClick()
            awaitText(R.string.bookmarks_series_added)
            assertTrue(appCall { checkNotNull(database.pixivCatalogs().find(series)).decode().failed.isEmpty() })
            compose.onNodeWithText(text(R.string.bookmarks_series_added)).assertIsEnabled()
            compose.onNodeWithText(text(R.string.queue_add_series)).performClick()
            awaitText(R.string.queue_series_added)
            compose.onNodeWithText(text(R.string.queue_series_added)).assertIsEnabled()

            val episodeUrl = PixivNovel.url(secondId)
            compose.runOnIdle { app.browser.view().loadDataWithBaseURL(episodeUrl, fixture, "text/html", "UTF-8", episodeUrl) }
            compose.waitUntil(timeoutMillis = 15_000) { app.browser.state.url == episodeUrl && !app.browser.state.loading }
            awaitText(R.string.bookmarks_series_added)
            compose.onNodeWithText(text(R.string.bookmarks_series_added)).assertIsEnabled()

            compose.onNodeWithTag("tab-home").performClick()
            compose.onNodeWithTag("home-bookmarks").performClick()
            val list = compose.onNodeWithTag("bookmark-list")
            val seriesTag = "bookmark-series-$series"
            val header = compose.onNodeWithTag(seriesTag)
            list.performScrollToNode(hasTestTag(seriesTag))
            compose.onNodeWithText("1 · 开场").assertDoesNotExist()
            val headerBounds = header.getUnclippedBoundsInRoot()
            header.performClick()
            val firstCardTag = "bookmark-card-$firstKey"
            list.performScrollToNode(hasTestTag(firstCardTag))
            compose.onNodeWithText("1 · 开场").assertIsDisplayed()
            compose.onNode(hasText("800 字") and hasAnyAncestor(hasTestTag(firstCardTag)),
                useUnmergedTree = true).assertIsDisplayed()
            compose.onNode(hasTestTag("library-cover") and hasAnyAncestor(hasTestTag(firstCardTag)),
                useUnmergedTree = true).assertDoesNotExist()
            val episodeBounds = compose.onNodeWithTag(firstCardTag).getUnclippedBoundsInRoot()
            assertTrue(episodeBounds.right - episodeBounds.left < headerBounds.right - headerBounds.left)
            assertTrue(episodeBounds.bottom - episodeBounds.top < headerBounds.bottom - headerBounds.top)
            list.performScrollToNode(hasTestTag(seriesTag))
            header.performClick()
            compose.onNodeWithText("1 · 开场").assertDoesNotExist()
            header.performClick()
            list.performScrollToNode(hasTestTag(firstCardTag))
            compose.onNodeWithTag(firstCardTag).performClick()
            compose.waitUntil(timeoutMillis = 15_000) { PixivNovel.novelId(reader.state.value.article?.sourceUrl) == firstId }
            compose.runOnIdle { reader.pause() }
            compose.onNodeWithTag("tab-home").performClick()
            compose.onNodeWithTag("home-bookmarks").performClick()
            list.performScrollToNode(hasTestTag(seriesTag))
            if (compose.onAllNodesWithTag(firstCardTag).fetchSemanticsNodes().isEmpty()) header.performClick()
            list.performScrollToNode(hasText("1 · 开场"))
            list.performScrollToNode(hasText("10 · 尾声"))
            list.performScrollToNode(hasText("2 · 中场"))
            compose.onNodeWithTag("bookmark-actions-$secondKey").performClick()
            compose.onNodeWithText(text(R.string.bookmark_rename)).performClick()
            compose.onNode(hasSetTextAction() and hasText(text(R.string.bookmark_display_name)))
                .performTextReplacement("改名后仍在第二话")
            compose.onNodeWithText(text(R.string.folder_save)).performClick()
            val renamed = compose.onNodeWithText("改名后仍在第二话")
            renamed.assertIsDisplayed()
            assertEquals("改名后仍在第二话", appCall { database.bookmarks().find(secondKey)?.displayName })
            compose.onNodeWithTag("bookmark-card-$secondKey").performClick()
            compose.onNodeWithText(text(R.string.read_original)).performClick()
            val originalBody = compose.onNodeWithTag("article-body")
            originalBody.performScrollToIndex(1)
            val paragraph = compose.onNodeWithTag("article-paragraph-0-0")
            val beforeTap = paragraph.getUnclippedBoundsInRoot()
            compose.onNodeWithTag("article-actions").assertDoesNotExist()
            paragraph.performTouchInput { click(center) }
            compose.onNodeWithTag("article-actions").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.queue_item_added)).assertIsEnabled()
            compose.onNodeWithText(text(R.string.bookmarks_saved)).assertIsEnabled()
            compose.onNodeWithText(text(R.string.queue_series_added)).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.bookmarks_series_added)).assertDoesNotExist()
            assertEquals(beforeTap, paragraph.getUnclippedBoundsInRoot())
            originalBody.performTouchInput { click(bottomCenter - androidx.compose.ui.geometry.Offset(0f, 10f)) }
            compose.onNodeWithTag("article-actions").assertDoesNotExist()

            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.onNodeWithTag("tab-home").performClick()
            compose.onNodeWithTag("home-bookmarks").performClick()
            list.performScrollToNode(hasTestTag(seriesTag))
            compose.onNodeWithTag("bookmark-series-actions-$series").performClick()
            compose.onNodeWithText(text(R.string.library_download_series)).assertIsEnabled()
            compose.onNodeWithText(text(R.string.library_remove_series)).performClick()
            compose.onNode(hasText(text(R.string.library_remove_series)) and hasClickAction()).performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                reader.bookmarks.value.none { PixivNovel.novelId(it.url) in setOf(firstId, secondId, tenthId) }
            }
            assertTrue(reader.queue.value.any { PixivNovel.novelId(it.sourceUrl) == secondId })
        } finally {
            appCall {
                for (id in listOf(firstId, secondId, tenthId)) {
                    val key = Bookmark.idForUrl(PixivNovel.url(id))
                    database.bookmarks().delete(key)
                    database.queue().remove(key)
                }
                withContext(Dispatchers.IO) {
                    database.openHelper.writableDatabase.execSQL("DELETE FROM pixiv_catalogs WHERE id = ?", arrayOf(series))
                }
            }
            database.close()
        }
    }

    @Test
    fun singlesAndSeriesShareTenItemPagesInNewestFirstOrder() {
        val reader = compose.activity.reading
        val database = BookmarkDatabase.open(compose.activity)
        val now = System.currentTimeMillis()
        fun bookmark(index: Int, series: Int? = null): Bookmark {
            val title = "分页测试${if (series == null) "单篇" else "篇目"} $index"
            val article = ReadableArticle(title, series?.let { PixivNovel.url((632100 + index).toString()) },
                listOf(Chapter(title, listOf("窗外落下细雨。"))),
                pixivSeries = series?.let { PixivSeries((632200 + it).toString(), "分页测试系列 $it", null, index) })
            return Bookmark(Bookmark.idFor(article), title, article.sourceUrl, Bookmark.encodeArticle(article),
                0, 0, 0, 0, 0, Voice.Matcha.id, 1f, now - index,
                characterCount = article.characterCount, coverAttemptedAt = now)
        }
        val books = (1..11).map { bookmark(it, it.takeIf { it % 2 == 0 }) } + bookmark(12, 2)
        try {
            appCall {
                books.drop(1).forEach { database.bookmarks().insert(it) }
                reader.putBookmark(books.first().readArticle())
            }
            val ids = books.map(Bookmark::id).toSet()
            compose.waitUntil(timeoutMillis = 10_000) {
                reader.bookmarks.value.map(Bookmark::id).containsAll(ids)
            }
            compose.onNodeWithTag("home-bookmarks").performClick()
            val list = compose.onNodeWithTag("bookmark-list")
            compose.onNodeWithText("搜索收藏标题").assertDoesNotExist()
            compose.onNodeWithText(text(R.string.nav_recommendations)).assertDoesNotExist()
            compose.onNodeWithText("单篇").assertDoesNotExist()
            compose.onNodeWithText("系列").assertDoesNotExist()

            list.performScrollToNode(hasText("分页测试系列 2"))
            compose.onNode(hasText("已收藏 2 话") and hasAnyAncestor(hasTestTag("bookmark-series-632202")),
                useUnmergedTree = true).assertIsDisplayed()
            val first = compose.onNodeWithText("分页测试单篇 1").getUnclippedBoundsInRoot()
            val second = compose.onNodeWithText("分页测试系列 2").getUnclippedBoundsInRoot()
            val third = compose.onNodeWithText("分页测试单篇 3").getUnclippedBoundsInRoot()
            assertTrue(first.top < second.top && second.top < third.top)

            fun pagination(label: String) = compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("bookmark-pagination")))
            list.performScrollToNode(hasTestTag("bookmark-pagination"))
            pagination("1 / 2").assertIsDisplayed()
            pagination(text(R.string.bookmarks_previous_page)).assertIsNotEnabled()
            pagination(text(R.string.bookmarks_next_page)).performClick()
            compose.onNodeWithText("分页测试单篇 11").assertIsDisplayed()
            compose.onNodeWithText("分页测试系列 2").assertDoesNotExist()
            pagination("2 / 2").assertIsDisplayed()
            pagination(text(R.string.bookmarks_next_page)).assertIsNotEnabled()
        } finally {
            appCall { books.forEach { reader.removeBookmark(it.id) } }
            database.close()
        }
    }

    private fun assertTwoLineTitle(title: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val layout = layouts.single()
        assertEquals(2, layout.lineCount)
        assertTrue(layout.isLineEllipsized(1))
    }

    private fun awaitText(id: Int) {
        compose.waitUntil(timeoutMillis = 15_000) { compose.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun <T> appCall(block: suspend () -> T): T {
        val result = AtomicReference<Result<T>>()
        compose.runOnUiThread {
            compose.activity.lifecycleScope.launch { result.set(runCatching { block() }) }
        }
        compose.waitUntil(timeoutMillis = 15_000) { result.get() != null }
        return result.get().getOrThrow()
    }

    private fun text(id: Int) = compose.activity.getString(id)
}
