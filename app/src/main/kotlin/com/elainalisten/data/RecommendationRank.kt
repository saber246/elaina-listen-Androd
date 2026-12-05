package com.elainalisten.data

import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.WebAddress
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt

internal enum class RecommendationVerification { Legacy, PixivListing, PixivSeries, ReadableWeb }
internal enum class RecallType { TAG_SEARCH, SAME_AUTHOR, SAME_SERIES, RELATED_TAG, EXPLORE }

internal data class NovelCandidate(
    val title: String,
    val url: String,
    val tags: List<String>,
    val authorId: String? = null,
    val authorName: String? = null,
    val seriesId: String? = null,
    val verification: RecommendationVerification = RecommendationVerification.PixivListing,
    val recalls: Set<RecallType> = emptySet(),
    val mirrorKey: String? = null,
) {
    val origin: RecommendationOrigin get() =
        if (verification == RecommendationVerification.ReadableWeb) RecommendationOrigin.Web else RecommendationOrigin.Pixiv
}

internal data class RecommendationSelection(
    val rows: List<Recommendation>,
    val ranked: List<NovelCandidate>,
    val rejected: List<Pair<NovelCandidate, RecommendationRejection>>,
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
        candidates: List<NovelCandidate>, interests: List<InterestTag>, authors: Set<String>, series: Set<String>,
        knownHosts: Set<String>, excluded: Set<String>, now: Long, batch: Int,
    ): List<Recommendation> = select(candidates, interests, authors, series, knownHosts, excluded, now, batch).rows

    fun select(
        candidates: List<NovelCandidate>, interests: List<InterestTag>, authors: Set<String>, series: Set<String>,
        knownHosts: Set<String>, excluded: Set<String>, now: Long, batch: Int,
    ): RecommendationSelection {
        val active = eligible(interests)
        val blocked = interests.filter { it.blocked || it.deleted }.map { it.tag }.toSet()
        val denominator = active.firstOrNull()?.weight?.times(1.5) ?: 1.0
        val rejected = mutableListOf<Pair<NovelCandidate, RecommendationRejection>>()
        val allowed = candidates.filter { WebAddress.isAllowed(it.url) && it.title.isNotBlank() }
        val unique = deduplicateCandidates(allowed, rejected)
        val scored = unique.mapNotNull { candidate ->
            val key = key(candidate.url)
            val tags = candidate.tags.map(InterestProfile::normalize).filter(String::isNotBlank).distinct()
            if (key in excluded || candidate.mirrorKey in excluded) {
                rejected += candidate to RecommendationRejection.Excluded
                return@mapNotNull null
            }
            if (tags.any { it in blocked }) {
                rejected += candidate to RecommendationRejection.Blocked
                return@mapNotNull null
            }
            val matches = active.filter { it.tag in tags }
            val sameAuthor = candidate.authorId in authors
            val sameSeries = candidate.seriesId in series
            val source = host(candidate.url)
            val sourceValue = if (source in knownHosts || PixivNovel.novelId(candidate.url) != null) 10 else 6
            val score = (60 * (matches.sumOf { it.weight } / denominator).coerceAtMost(1.0) +
                (if (sameAuthor) 20 else 0) + (if (sameSeries) 10 else 0) + sourceValue).roundToInt()
            if (score < 30) {
                rejected += candidate to RecommendationRejection.BelowThreshold
                return@mapNotNull null
            }
            candidate to Recommendation(key, candidate.title, candidate.url, source, tags.packTags(),
                matches.take(3).map { it.tag }.packTags(), candidate.authorName, sameAuthor, sameSeries, score,
                shownAt = now, batch = batch, verification = candidate.verification.name,
                recalls = candidate.recalls.map { it.name }.sorted().packTags(),
                authorId = candidate.authorId, mirrorKey = candidate.mirrorKey)
        }.sortedWith(compareByDescending<Pair<NovelCandidate, Recommendation>> { it.second.score }
            .thenBy { it.second.title }.thenBy { it.second.workKey })
        val ranked = scored.take(10)
        rejected += scored.drop(10).map { it.first to RecommendationRejection.BatchLimit }
        return RecommendationSelection(ranked.map { it.second }, ranked.map { it.first }, rejected)
    }
}