package com.elainalisten.data

import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.WebAddress
import java.io.IOException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup

internal data class NovelRecommendation(
    val title: String,
    val url: String,
    val description: String = "",
    val tags: List<String>,
    val series: String? = null,
)

internal data class NovelQuery(val tag: String, val text: String)

internal object NovelRecommendations {
    private val trackingParameters = setOf("fbclid", "gclid", "yclid", "ref")
    private val novelClues = listOf("小说", "小說", "小説", "同人文", "连载", "連載", "书评", "書評", "fiction", "novel")
    private val readerTitleSuffix = Regex("""\s*(?:最新章节|最新章節|在线阅读|在線閱讀|全文阅读|全文閱讀|免费阅读|免費閱讀).*""")

    fun queries(profile: CollectionTaste): List<NovelQuery> =
        profile.popularTags.take(3).map { NovelQuery(it, "$it 小说 推荐") }

    fun local(
        bookmarks: List<Bookmark>,
        catalogs: Map<String, PixivCatalog>,
    ): List<NovelRecommendation> {
        val saved = savedLinks(bookmarks)
        val recommendations = linkedMapOf<String, NovelRecommendation>()
        val visitedCatalogs = mutableSetOf<String>()
        for (bookmark in bookmarks.filterNot(Bookmark::isWebsite)) {
            val id = PixivNovel.novelId(bookmark.url) ?: continue
            val series = bookmark.pixivSeries()
            val catalog = series?.let { catalogs[it.id] } ?: catalogs.values.firstOrNull { entry ->
                entry.entries.any { it.id == id }
            } ?: continue
            if (!visitedCatalogs.add(catalog.id)) continue
            val name = catalog.title.ifBlank { series?.title.orEmpty() }
            if (name.isBlank()) continue
            for (entry in catalog.entries.filter { it.available }.sortedBy { it.number }) {
                val url = PixivNovel.url(entry.id)
                val key = identity(url)
                if (key in saved) continue
                recommendations.putIfAbsent(key, NovelRecommendation(entry.title, url, tags = emptyList(), series = name))
                if (recommendations.size == 12) return recommendations.values.toList()
            }
        }
        return recommendations.values.take(12)
    }

    fun rank(
        results: List<Pair<NovelQuery, List<NovelRecommendation>>>,
        bookmarks: List<Bookmark>,
        profile: CollectionTaste,
    ): List<NovelRecommendation> {
        val saved = savedLinks(bookmarks)
        val savedTitles = bookmarks.filterNot(Bookmark::isWebsite).map { titleKey(it.title) }
            .filter { it.length >= 2 }.toSet()
        val candidates = linkedMapOf<String, NovelRecommendation>()
        for ((query, hits) in results) {
            for (hit in hits) {
                if (!WebAddress.isAllowed(hit.url)) continue
                val key = identity(hit.url)
                val title = titleKey(hit.title)
                val evidence = hit.title + " " + hit.description
                if (key in saved || title in savedTitles || title.isEmpty()) continue
                if (PixivNovel.novelId(hit.url) == null && novelClues.none { evidence.contains(it, ignoreCase = true) }) continue
                val previous = candidates[key]
                val reasons = (previous?.tags.orEmpty() + query.tag).distinct()
                candidates[key] = (previous ?: hit).copy(tags = reasons)
            }
        }
        return candidates.values.sortedWith(
            compareByDescending<NovelRecommendation> { result -> result.tags.sumOf { profile.tagCounts[it] ?: 0 } }
                .thenByDescending { result ->
                result.tags.count { (result.title + result.description).contains(it) }
            },
        ).distinctBy { titleKey(it.title) }.take(24)
    }

    fun browserSearch(queries: List<NovelQuery>): String =
        "https://search.brave.com/search?q=" + encode(queries.joinToString(" OR ") { it.text })

    private fun savedLinks(bookmarks: List<Bookmark>): Set<String> =
        bookmarks.mapNotNull(Bookmark::url).filter(WebAddress::isAllowed).map(::identity).toSet()

    private fun identity(url: String): String {
        PixivNovel.novelId(url)?.let { return "pixiv:$it" }
        val uri = URI(url).normalize()
        val path = uri.rawPath.trimEnd('/')
        val parameters = uri.rawQuery.orEmpty().split('&').filter { parameter ->
            val name = parameter.substringBefore('=').lowercase(Locale.ROOT)
            name.isNotEmpty() && name !in trackingParameters && !name.startsWith("utm_")
        }.sorted().joinToString("&")
        return uri.host.lowercase(Locale.ROOT).removePrefix("www.") +
            (if (uri.port != -1 && uri.port != 443) ":${uri.port}" else "") + path + "?" + parameters
    }

    private fun titleKey(title: String): String {
        val mainTitle = title.substringBefore(" - ").substringBefore(" | ").substringBefore('｜')
            .replace(readerTitleSuffix, "").ifBlank { title }
        return mainTitle.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
    }

    internal fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

internal class NovelSearchException(val status: Int) : IOException()

internal class BraveNovelSearch(
    private val connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    suspend fun search(key: String, query: NovelQuery): List<NovelRecommendation> = withContext(Dispatchers.IO) {
        val url = URL("https://api.search.brave.com/res/v1/web/search?q=${NovelRecommendations.encode(query.text)}" +
            "&count=12&result_filter=web&text_decorations=false&safesearch=strict")
        val connection = connect(url)
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("X-Subscription-Token", key)
            val status = connection.responseCode
            if (status != 200) throw NovelSearchException(status)
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val body = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    ensureActive()
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (body.length + count > 256_000) throw IOException("Search response too large")
                    body.append(buffer, 0, count)
                }
                body.toString()
            }
            val hits = JSONObject(response).optJSONObject("web")?.optJSONArray("results")
                ?: return@withContext emptyList()
            buildList {
                for (index in 0 until minOf(hits.length(), 12)) {
                    val row = hits.optJSONObject(index) ?: continue
                    val address = row.optString("url")
                    if (!WebAddress.isAllowed(address)) continue
                    val title = clean(row.optString("title"), 180)
                    if (title.isEmpty()) continue
                    add(NovelRecommendation(title, address, clean(row.optString("description"), 360), emptyList()))
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun clean(value: String, limit: Int): String = Jsoup.parseBodyFragment(value).text().take(limit)
}
