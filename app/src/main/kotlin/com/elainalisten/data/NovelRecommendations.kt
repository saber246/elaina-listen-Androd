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
    val seeds: List<String>,
    val series: String? = null,
)

internal data class NovelQuery(val seed: String, val text: String)

internal object NovelRecommendations {
    const val maxSeeds = 3
    private val trackingParameters = setOf("fbclid", "gclid", "yclid", "ref")
    private val novelClues = listOf("小说", "小說", "小説", "同人文", "连载", "連載", "书评", "書評", "fiction", "novel")
    private val readerTitleSuffix = Regex("""\s*(?:最新章节|最新章節|在线阅读|在線閱讀|全文阅读|全文閱讀|免费阅读|免費閱讀).*""")

    fun queries(seeds: List<Bookmark>, keywords: String): List<NovelQuery> {
        val preference = queryText(keywords, 80)
        return seeds.take(maxSeeds).mapNotNull { bookmark ->
            val title = queryText(bookmark.title, 90)
            if (title.isEmpty()) null else NovelQuery(title,
                listOf("\"$title\"", "类似 小说 推荐", preference).filter(String::isNotBlank).joinToString(" "))
        }.distinctBy(NovelQuery::text)
    }

    fun local(
        seeds: List<Bookmark>,
        bookmarks: List<Bookmark>,
        catalogs: Map<String, PixivCatalog>,
    ): List<NovelRecommendation> {
        val saved = savedLinks(bookmarks)
        val recommendations = linkedMapOf<String, NovelRecommendation>()
        for (seed in seeds.take(maxSeeds)) {
            val id = PixivNovel.novelId(seed.url) ?: continue
            val series = seed.pixivSeries()
            val catalog = series?.let { catalogs[it.id] } ?: catalogs.values.firstOrNull { entry ->
                entry.entries.any { it.id == id }
            }
            val name = catalog?.title?.ifBlank { null } ?: series?.title?.ifBlank { null } ?: continue
            val later = catalog?.entries.orEmpty().filter { it.available && it.id != id }.sortedBy { it.number }
            for (entry in later) {
                val url = PixivNovel.url(entry.id)
                val key = identity(url)
                if (key in saved) continue
                val previous = recommendations[key]
                recommendations[key] = NovelRecommendation(
                    entry.title, url, seeds = (previous?.seeds.orEmpty() + seed.title).distinct(), series = name,
                )
            }
        }
        return recommendations.values.take(12)
    }

    fun rank(
        results: List<Pair<NovelQuery, List<NovelRecommendation>>>,
        bookmarks: List<Bookmark>,
        keywords: String,
    ): List<NovelRecommendation> {
        val saved = savedLinks(bookmarks)
        val savedTitles = bookmarks.filterNot(Bookmark::isWebsite).map { titleKey(it.title) }
            .filter { it.length >= 2 }.toSet()
        val candidates = linkedMapOf<String, NovelRecommendation>()
        val keywordTerms = queryText(keywords, 80).split(Regex("[ ,，、]+")).filter(String::isNotEmpty)
        for ((query, hits) in results) {
            for (hit in hits) {
                if (!WebAddress.isAllowed(hit.url)) continue
                val key = identity(hit.url)
                val title = titleKey(hit.title)
                val evidence = hit.title + " " + hit.description
                if (key in saved || title in savedTitles || title.isEmpty()) continue
                if (PixivNovel.novelId(hit.url) == null && novelClues.none { evidence.contains(it, ignoreCase = true) }) continue
                val previous = candidates[key]
                val reasons = (previous?.seeds.orEmpty() + query.seed).distinct()
                candidates[key] = (previous ?: hit).copy(seeds = reasons)
            }
        }
        return candidates.values.sortedWith(
            compareByDescending<NovelRecommendation> { it.seeds.size }.thenByDescending { result ->
                keywordTerms.count { (result.title + result.description).contains(it, ignoreCase = true) }
            },
        ).distinctBy { titleKey(it.title) }.take(24)
    }

    fun browserSearch(query: NovelQuery): String = "https://search.brave.com/search?q=" + encode(query.text)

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

    private fun queryText(text: String, limit: Int): String = text.replace(Regex("[\"“”\\p{Cntrl}]"), " ").trim().take(limit)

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
