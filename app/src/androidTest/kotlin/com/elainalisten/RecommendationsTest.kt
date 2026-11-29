package com.elainalisten

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.elainalisten.article.Chapter
import com.elainalisten.article.PixivEntry
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BraveNovelSearch
import com.elainalisten.data.NovelRecommendation
import com.elainalisten.data.NovelRecommendations
import com.elainalisten.data.NovelSearchException
import com.elainalisten.data.NovelTags
import com.elainalisten.data.PixivCatalog
import com.elainalisten.ui.RecommendationsPage
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RecommendationsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeOpensTheRecommendationsPage() {
        compose.onNodeWithTag("home-recommendations").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.nav_recommendations)).assertIsDisplayed()
    }

    @Test
    fun oneClickSearchUsesCollectionTagsAndShowsSourceAndReason() {
        val seed = bookmark("山雾", "https://one.example/novel/a", text = "她调查这起谜案，发现了密室。")
        val requests = AtomicInteger()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    RecommendationsPage(listOf(seed), emptyMap(), "sample-key", {}, {}) { _, query ->
                        assertEquals("悬疑 小说 推荐", query.text)
                        requests.incrementAndGet()
                        listOf(NovelRecommendation("岛上的灯", "https://reader.example/book", "悬疑小说", emptyList()))
                    }
                }
            }
        }
        val activity = compose.activity
        assertEquals(0, requests.get())
        val button = compose.onNodeWithText(activity.getString(R.string.recommend_search))
        compose.waitUntil(5_000) { runCatching { button.assertIsEnabled() }.isSuccess }
        compose.onNodeWithText(activity.getString(R.string.recommend_show_tags)).performClick()
        compose.onNodeWithText(seed.title).assertIsDisplayed()
        compose.onNodeWithText("悬疑").assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.dismiss)).performClick()
        assertEquals(0, requests.get())
        button.performClick()
        compose.onNodeWithText("岛上的灯").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("reader.example").assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.recommend_query_reason, "悬疑")).assertIsDisplayed()
        assertEquals(1, requests.get())
    }

    @Test
    fun seriesSuggestionsExcludeSavedAndUnavailableEpisodes() {
        val series = PixivSeries("55", "海岛故事", null)
        val seed = bookmark("开篇", PixivNovel.url("10"), series)
        val saved = bookmark("离岛", "https://www.pixiv.net/en/novel/show.php?id=11&from=series", series)
        val catalog = PixivCatalog(series.id, series.title, listOf(
            PixivEntry("13", "返航", 4),
            PixivEntry("10", "开篇", 1),
            PixivEntry("11", "离岛", 2),
            PixivEntry("12", "不可阅读", 3, available = false),
        ))
        val matches = NovelRecommendations.local(listOf(seed, saved), mapOf(series.id to catalog))
        assertEquals(listOf("返航"), matches.map { it.title })
        assertEquals(series.title, matches.single().series)
    }

    @Test
    fun webMatchesRankSharedTagsAndFilterDuplicatesAndSavedWorks() {
        val first = bookmark("雾港", "https://one.example/novel/a", text = "调查密室谜案。")
        val second = bookmark("午夜来信", "https://two.example/novel/b", text = "侦探找到凶手。")
        val profile = NovelTags.profile(listOf(first, second))
        val queries = NovelRecommendations.queries(profile)
        assertFalse(queries.first().text.contains(first.title))
        assertFalse(queries.first().text.contains(first.url.orEmpty()))
        fun hit(title: String, url: String, note: String = "悬疑短篇小说") =
            NovelRecommendation(title, url, note, emptyList())
        val matches = NovelRecommendations.rank(listOf(
            queries[0] to listOf(hit("单站短篇", "https://one.example/novel/c"),
                hit("灯塔来客", "https://two.example/novel/d?utm_source=test"),
                hit("雾港最新章节", "https://mirror.example/novel/a"),
                hit("商品", "https://one.example/shop", "营业时间")),
            queries[1] to listOf(hit("灯塔来客 | 小说目录", "https://mirror.example/read/d"),
                hit("灯塔来客", "https://www.two.example/novel/d#top")),
        ), listOf(first, second), profile)
        assertEquals(listOf("灯塔来客", "单站短篇"), matches.map { it.title })
        assertEquals(listOf("推理", "悬疑").toSet(), matches.first().tags.toSet())
    }

    @Test
    fun labelsUseTheWholeLibraryAndIncludeLocalTextButExcludeWebsiteBookmarks() {
        val entries = listOf(
            bookmark("雾港悬疑", "https://one.example/1"),
            bookmark("古堡", "https://one.example/2", text = "魔法学院来了个魔女。"),
            bookmark("窗前", "https://one.example/3"),
            bookmark("星海", null, text = "星际旅人乘宇宙飞船前往空间站。"),
            bookmark("谜案短篇", "https://one.example/4"),
            bookmark("武侠书站", "https://one.example").copy(isWebsite = true),
        )
        val profile = NovelTags.profile(entries)
        assertEquals(5, profile.works.size)
        assertEquals(listOf("科幻"), profile.works[3].tags)
        assertTrue(profile.works[4].tags.contains("短篇"))
        assertTrue(profile.works[2].tags.isEmpty())
        assertEquals("悬疑", profile.popularTags.first())
        assertFalse("武侠" in profile.popularTags)
        assertTrue(NovelRecommendations.queries(profile).all { it.text == "${it.tag} 小说 推荐" })
    }

    @Test
    fun braveSearchUsesOnlyTheQueryAndHandlesProviderErrors() = runBlocking {
        val query = NovelRecommendations.queries(NovelTags.profile(
            listOf(bookmark("雾港", "https://one.example/secret", text = "调查密室谜案。")))).single()
        val response = """{"web":{"results":[
            {"title":"<b>灯塔</b>","url":"https://reader.example/book","description":"悬疑小说"},
            {"title":"明文链接","url":"http://reader.example/book"}
        ]}}"""
        lateinit var connection: SearchConnection
        val results = BraveNovelSearch { url ->
            assertEquals("api.search.brave.com", url.host)
            assertFalse(url.query.contains("secret"))
            SearchConnection(url, 200, response).also { connection = it }
        }.search("sample-key", query)
        assertEquals("sample-key", connection.getRequestProperty("X-Subscription-Token"))
        assertEquals(listOf("灯塔"), results.map { it.title })
        val failure = runCatching { BraveNovelSearch { SearchConnection(it, 429, "") }.search("sample-key", query) }
        assertEquals(429, (failure.exceptionOrNull() as NovelSearchException).status)
    }

    private fun bookmark(title: String, url: String?, series: PixivSeries? = null, text: String = "正文"): Bookmark {
        val article = ReadableArticle(title, url, listOf(Chapter(title, listOf(text))), pixivSeries = series)
        return Bookmark(Bookmark.idFor(article), title, url, Bookmark.encodeArticle(article),
            0, 0, 0, 0, 0, "voice", 1f, 0)
    }

    private class SearchConnection(url: URL, private val status: Int, private val body: String) : HttpsURLConnection(url) {
        override fun getResponseCode() = status
        override fun getInputStream() = body.byteInputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }
}
