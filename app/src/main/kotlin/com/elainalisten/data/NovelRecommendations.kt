package com.elainalisten.data

import android.content.Context
import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.PixivPageReader
import com.elainalisten.browser.RecommendationHttpError
import com.elainalisten.browser.WebAddress
import com.elainalisten.browser.searchEncode
import com.elainalisten.browser.searchNovelPages
import com.elainalisten.browser.withPixivSearchSession
import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class NovelCandidate(
    val title: String,
    val url: String,
    val tags: List<String>,
    val authorId: String? = null,
    val authorName: String? = null,
    val seriesId: String? = null,
)

internal object RecommendationRank {
    fun key(url: String): String {
        PixivNovel.novelId(url)?.let { return "pixiv:$it" }
        val uri = URI(url).normalize()
        val query = uri.rawQuery.orEmpty().split('&').filter { parameter ->
            val name = parameter.substringBefore('=').lowercase(Locale.ROOT)
            name.isNotBlank() && !name.startsWith("utm_") && name !in setOf("fbclid", "gclid", "ref")
        }.sorted().joinToString("&")
        val port = uri.port.takeIf { it != -1 && it != 443 }?.let { ":$it" }.orEmpty()
        return host(url) + port + uri.rawPath.trimEnd('/') + if (query.isEmpty()) "" else "?$query"
    }

    fun host(url: String): String = URI(url).host.lowercase(Locale.ROOT).removePrefix("www.")

    fun eligible(tags: List<InterestTag>): List<InterestTag> =
        tags.filter { !it.deleted && !it.blocked && it.weight >= .15 }
            .sortedWith(compareByDescending<InterestTag> { it.weight }.thenBy { it.tag }).take(20)

    fun recent(previous: Recommendation, now: Long): Boolean =
        (previous.status == "DISMISSED" && now - (previous.feedbackAt ?: previous.shownAt) < 90 * dayMs) ||
            now - previous.shownAt < 30 * dayMs

    fun rank(
        candidates: List<NovelCandidate>,
        interests: List<InterestTag>,
        authors: Set<String>,
        series: Set<String>,
        knownHosts: Set<String>,
        excluded: Set<String>,
        now: Long,
        batch: Int,
    ): List<Recommendation> {
        val active = eligible(interests)
        val blocked = interests.filter { it.blocked }.map { it.tag }.toSet()
        val denominator = active.firstOrNull()?.weight?.times(1.5) ?: 1.0
        return candidates.mapNotNull { candidate ->
            if (!WebAddress.isAllowed(candidate.url) || candidate.title.isBlank()) return@mapNotNull null
            val key = key(candidate.url)
            val tags = candidate.tags.map(InterestProfile::normalize).filter(String::isNotBlank).distinct()
            if (key in excluded || tags.any { it in blocked }) return@mapNotNull null
            val matches = active.filter { it.tag in tags }
            val sameAuthor = candidate.authorId in authors
            val sameSeries = candidate.seriesId in series
            val source = host(candidate.url)
            val sourceValue = if (source in knownHosts || PixivNovel.novelId(candidate.url) != null) 10 else 6
            val score = (60 * (matches.sumOf { it.weight } / denominator).coerceAtMost(1.0) +
                (if (sameAuthor) 20 else 0) + (if (sameSeries) 10 else 0) + sourceValue).roundToInt()
            if (score < 30) return@mapNotNull null
            Recommendation(key, candidate.title, candidate.url, source, tags.packTags(), matches.take(3).map { it.tag }.packTags(),
                candidate.authorName, sameAuthor, sameSeries, score, shownAt = now, batch = batch)
        }.sortedWith(compareByDescending<Recommendation> { it.score }.thenBy { it.title })
            .distinctBy { it.workKey }.take(10)
    }
}

internal enum class RecommendationNotice { SignIn, Limited, Incomplete }

internal class NovelRecommendations(
    private val context: Context,
    private val library: RecommendationLibrary,
    private val withPixivSession: suspend (suspend (PixivPageReader?) -> Unit) -> Unit =
        { action -> withPixivSearchSession(context, action) },
) {
    private val session = Mutex()
    private var previousRequest: Long? = null
    private var previousWasWeb = false

    private suspend fun paceRequest(web: Boolean) {
        val interval = if (web || previousWasWeb) 2_000L else 800L
        previousRequest?.let { last ->
            delay((interval - (android.os.SystemClock.elapsedRealtime() - last)).coerceAtLeast(0))
        }
        previousRequest = android.os.SystemClock.elapsedRealtime()
        previousWasWeb = web
    }

    suspend fun backfillPixivTags(onNotice: (RecommendationNotice) -> Unit) = session.withLock {
        val ids = library.pendingPixivTagIds()
        if (ids.isEmpty()) return@withLock
        try {
            withPixivSession { pixiv ->
                if (pixiv == null) {
                    onNotice(RecommendationNotice.SignIn)
                    return@withPixivSession
                }
                for (batch in ids.chunked(5)) {
                    try {
                        for (id in batch) {
                            paceRequest(web = false)
                            if (!backfillNovel(pixiv, id)) {
                                onNotice(RecommendationNotice.Incomplete)
                                return@withPixivSession
                            }
                        }
                    } finally {
                        library.refreshCurrent()
                    }
                }
            }
        } catch (failure: RecommendationHttpError) {
            onNotice(when (failure.status) {
                401, 403 -> RecommendationNotice.SignIn
                202, 429, 503 -> RecommendationNotice.Limited
                else -> RecommendationNotice.Incomplete
            })
        }
    }

    private suspend fun backfillNovel(pixiv: PixivPageReader, id: String): Boolean {
        val detail = try {
            pixiv.response("/ajax/novel/$id", reportStatus = true)?.optJSONObject("body")
        } catch (failure: RecommendationHttpError) {
            if (failure.status !in listOf(404, 410)) throw failure
            library.recordMetadata("pixiv:$id", emptyList(), null, null, tagsChecked = true)
            return true
        } ?: return false
        if (PixivNovel.validId(detail.optString("id")) != id) return false
        library.recordMetadata("pixiv:$id", PixivNovel.tags(detail),
            PixivNovel.validId(detail.optString("userId")), PixivNovel.authorName(detail), tagsChecked = true)
        return true
    }

    suspend fun search(
        bookmarks: List<Bookmark>,
        favorites: List<Bookmark>,
        queue: List<QueueRow>,
        catalogs: Map<String, PixivCatalog>,
        usedUrls: List<String>,
        onBatch: (Int, List<Recommendation>) -> Unit,
        onNotice: (RecommendationNotice) -> Unit,
    ) = session.withLock {
        val saved = (bookmarks + favorites).filterNot(Bookmark::isWebsite).distinctBy { Bookmark.workKey(it.id, it.url) }
        if (saved.isEmpty()) return@withLock
        var works = library.refresh(bookmarks, queue)
        var interests = library.readInterests()
        var top = RecommendationRank.eligible(interests)
        val urls = ((bookmarks + favorites).mapNotNull(Bookmark::url) + queue.mapNotNull { it.sourceUrl })
            .filter(WebAddress::isAllowed)
        val hosts = (urls + usedUrls.filter(WebAddress::isAllowed)).map(RecommendationRank::host).toSet()
        val excluded = urls.map(RecommendationRank::key).toMutableSet()
        val now = System.currentTimeMillis()
        excluded += library.history().filter { RecommendationRank.recent(it, now) }.map { it.workKey }
        val series = saved.mapNotNull { it.pixivSeries()?.id }.toSet()
        var count = 0

        suspend fun <T> request(web: Boolean, block: suspend () -> T): T? {
            if (count >= 12) return null
            paceRequest(web)
            count++
            return try {
                block()
            } catch (failure: RecommendationHttpError) {
                if (failure.status in listOf(202, 429, 503) || (!web && failure.status in listOf(401, 403))) throw failure
                onNotice(RecommendationNotice.Incomplete)
                null
            } catch (_: IOException) {
                onNotice(RecommendationNotice.Incomplete)
                null
            }
        }

        suspend fun emit(batch: Int, candidates: List<NovelCandidate>) {
            interests = library.readInterests()
            val ranked = RecommendationRank.rank(candidates, interests, works.values.mapNotNull { it.authorId }.toSet(),
                series, hosts, excluded, now, batch)
            library.publish(ranked)
            excluded += ranked.map { it.workKey }
            onBatch(batch, ranked)
        }

        try {
            withPixivSession { pixiv ->
                if (pixiv == null) onNotice(RecommendationNotice.SignIn)
                suspend fun lookup(tags: List<String>, separator: String = " "): List<NovelCandidate> {
                    if (pixiv == null || tags.isEmpty()) return emptyList()
                    val word = searchEncode(tags.joinToString(separator))
                    val result = request(web = false) {
                        pixiv.response("/ajax/search/novels/$word?word=$word&order=date_d&mode=safe&s_mode=s_tag_full&p=1",
                            reportStatus = true)
                    }
                    return result?.optJSONObject("body")?.optJSONObject("novel")?.optJSONArray("data").toCandidates()
                }

                suspend fun refreshMetadata() {
                    if (pixiv == null) return
                    for (bookmark in saved.filter { item ->
                        val key = Bookmark.workKey(item.id, item.url)
                        PixivNovel.novelId(item.url) != null && works[key]?.authorId == null &&
                            works[key]?.pixivTagsChecked != true
                    }.take(2)) {
                        val id = PixivNovel.novelId(bookmark.url) ?: continue
                        val detail = request(web = false) { withTimeoutOrNull(4_000) { pixiv.response("/ajax/novel/$id", reportStatus = true) } }
                            ?.optJSONObject("body") ?: continue
                        if (PixivNovel.validId(detail.optString("id")) != id) continue
                        library.recordMetadata("pixiv:$id", PixivNovel.tags(detail),
                            PixivNovel.validId(detail.optString("userId")), PixivNovel.authorName(detail))
                    }
                    works = library.refresh(bookmarks, queue)
                    interests = library.readInterests()
                    top = RecommendationRank.eligible(interests)
                }

                val hydrateEarly = top.size < 3
                if (hydrateEarly) refreshMetadata()
                val first = top.take(3).map { interest ->
                    val terms = listOf(interest.tag) + InterestProfile.synonyms(interest.tag).takeLast(2)
                    if (terms.size > 1) terms.joinToString(" OR ", "(", ")") else interest.tag
                }
                val highest = lookup(first)
                val extra = if (first.size > 1 && highest.size < 10) {
                    withTimeoutOrNull(6_000) { lookup(first.take(1)) }.orEmpty()
                } else emptyList()
                emit(1, highest + extra)

                val related = top.drop(3).take(7).map { it.tag }
                val topics = related.chunked(4).map { group ->
                    group.flatMap { listOf(it) + InterestProfile.synonyms(it).take(1) }.distinct()
                }
                emit(2, topics.flatMap { lookup(it, " OR ") })

                val same = mutableListOf<NovelCandidate>()
                if (pixiv != null) {
                    if (!hydrateEarly) refreshMetadata()
                    for (author in works.values.mapNotNull { it.authorId }.distinct().take(1)) {
                        val response = request(web = false) {
                            pixiv.response("/ajax/user/$author/profile/top", reportStatus = true)
                        }?.optJSONObject("body")
                        val items = response?.optJSONArray("novels").toCandidates() +
                            response?.optJSONObject("novels").toCandidates()
                        same += items.map { it.copy(authorId = author) }
                    }
                }
                val missingSeries = series.firstOrNull { it !in catalogs }
                val fetchedSeries = if (missingSeries != null && pixiv != null) {
                    request(web = false) {
                        pixiv.response("/ajax/novel/series/$missingSeries/content_titles", reportStatus = true)
                    }?.optJSONArray("body")?.let {
                        PixivCatalog(missingSeries, saved.firstNotNullOfOrNull { bookmark ->
                            bookmark.pixivSeries()?.takeIf { it.id == missingSeries }?.title
                        }.orEmpty(), PixivNovel.catalog(it))
                    }
                } else null
                for (id in series) {
                    val catalog = catalogs[id] ?: fetchedSeries?.takeIf { it.id == id } ?: continue
                    val seriesAuthor = saved.firstNotNullOfOrNull { bookmark ->
                        if (bookmark.pixivSeries()?.id == id) works[Bookmark.workKey(bookmark.id, bookmark.url)]
                            ?.takeIf { it.authorId != null } else null
                    }
                    same += catalog.entries.filter { it.available }.map {
                        NovelCandidate(it.title, PixivNovel.url(it.id), InterestProfile.derive(it.title + " " + catalog.title),
                            authorId = seriesAuthor?.authorId, authorName = seriesAuthor?.authorName, seriesId = id)
                    }
                }
                emit(3, same)

                val exploration = top.drop(10).take(2).ifEmpty { top.take(2) }.map { it.tag }
                val webHits = mutableListOf<NovelCandidate>()
                if (exploration.isNotEmpty()) {
                    val query = exploration.joinToString(" OR ", "(", ")") + " 小说 在线阅读"
                    val userAgent = android.webkit.WebSettings.getDefaultUserAgent(context)
                    val sites = hosts.filter { it != "pixiv.net" }.sorted().take(2)
                    for (term in sites.map { "$query site:$it" } + query) {
                        val results = request(web = true) { searchNovelPages(term, userAgent) }.orEmpty()
                        webHits += results.filter { hit ->
                            PixivNovel.novelId(hit.url) != null ||
                                listOf("小说", "小說", "小説", "novel", "fiction", "同人").any {
                                    (hit.title + hit.snippet).contains(it, ignoreCase = true)
                                }
                        }.map { hit ->
                            val evidence = (hit.title + " " + hit.snippet).lowercase(Locale.ROOT)
                            val found = top.filter { interest ->
                                (listOf(interest.tag) + InterestProfile.synonyms(interest.tag)).any(evidence::contains)
                            }.map { it.tag }
                            NovelCandidate(hit.title, hit.url, found + InterestProfile.derive(hit.title, hit.snippet))
                        }
                    }
                }
                emit(4, lookup(exploration) + webHits)
            }
        } catch (failure: RecommendationHttpError) {
            onNotice(if (failure.status in listOf(401, 403)) RecommendationNotice.SignIn else RecommendationNotice.Limited)
        }
    }

    private fun JSONArray?.toCandidates(): List<NovelCandidate> =
        if (this == null) emptyList() else (0 until minOf(length(), 40)).mapNotNull { optJSONObject(it)?.toCandidate() }

    private fun JSONObject?.toCandidates(): List<NovelCandidate> =
        this?.keys()?.asSequence()?.take(40)?.mapNotNull { optJSONObject(it)?.toCandidate() }?.toList().orEmpty()

    private fun JSONObject.toCandidate(): NovelCandidate? {
        val id = PixivNovel.validId(optString("id")) ?: return null
        val title = optString("title").trim().take(250).ifBlank { return null }
        val official = PixivNovel.tags(this)
        val automatic = InterestProfile.derive(title + " " + optString("seriesTitle"))
        return NovelCandidate(title, PixivNovel.url(id), official + automatic,
            PixivNovel.validId(optString("userId")), PixivNovel.authorName(this),
            PixivNovel.validId(optString("seriesId")))
    }
}
