package com.elainalisten.data

import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.WebAddress
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt

internal enum class RecommendationVerification { Legacy, PixivListing, PixivSeries, ReadableWeb }
internal enum class RecallType(val points: Int) {
    TAG_SEARCH(10), SAME_AUTHOR(8), SAME_SERIES(8), RELATED_TAG(6), EXPLORE(3),
}
internal enum class TagEvidence(val confidence: Double) { Title(.5), Body(.75), Official(1.0), Manual(1.0) }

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
    val tagEvidence: Map<String, TagEvidence> = emptyMap(),
) {
    val origin: RecommendationOrigin get() =
        if (verification == RecommendationVerification.ReadableWeb) RecommendationOrigin.Web else RecommendationOrigin.Pixiv

    fun evidence(): Map<String, TagEvidence> = tags.mapNotNull { tag ->
        val source = tagEvidence[tag] ?: TagEvidence.Official
        val normalized = InterestProfile.normalize(tag)
        normalized.takeIf(String::isNotBlank)?.let { it to source }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, sources) -> sources.max() }
}

internal data class RecommendationSelection(
    val rows: List<Recommendation>,
    val ranked: List<NovelCandidate>,
    val rejected: List<Pair<NovelCandidate, RecommendationRejection>>,
    val eligible: List<Recommendation>,
)

internal data class RecommendationScore(
    val points: Int,
    val matches: List<Pair<InterestTag, TagEvidence>>,
    val sameAuthor: Boolean,
    val sameSeries: Boolean,
    val recalls: Set<RecallType>,
    val feedbackTag: String?,
    val feedbackAuthorPenalty: Boolean,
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

    fun eligible(tags: List<InterestTag>): List<InterestTag> {
        val suppressed = InterestProfile.suppressedTags(tags)
        return tags.filter { !it.deleted && !it.blocked && InterestProfile.normalize(it.tag) !in suppressed &&
            it.weight.isFinite() && it.weight >= .15 }
            .sortedWith(compareByDescending<InterestTag> { it.weight }.thenBy { it.tag }).take(20)
    }

    fun recent(previous: Recommendation, now: Long): Boolean =
        (previous.status == "DISMISSED" && now - (previous.feedbackAt ?: previous.shownAt) < 90 * dayMs) ||
            now - previous.shownAt < 30 * dayMs

    fun score(
        candidate: NovelCandidate, interests: List<InterestTag>, authors: Set<String>, series: Set<String>,
        feedback: RankingFeedback = RankingFeedback(),
    ): RecommendationScore = scoreWithProfile(candidate, eligible(interests).take(5), authors, series, feedback)

    private fun scoreWithProfile(
        candidate: NovelCandidate, profile: List<InterestTag>, authors: Set<String>, series: Set<String>, feedback: RankingFeedback,
    ): RecommendationScore {
        val tags = candidate.evidence()
        val matches = profile.distinctBy { InterestProfile.normalize(it.tag) }.mapNotNull { interest ->
            tags[InterestProfile.normalize(interest.tag)]?.let { interest to it }
        }
        val denominator = profile.sumOf { it.weight }
        val numerator = matches.sumOf { (interest, evidence) -> interest.weight * evidence.confidence }
        val tagPoints = if (denominator <= 0.0) 0.0 else 60 * (numerator / denominator).coerceIn(0.0, 1.0)
        val pixiv = PixivNovel.novelId(candidate.url) != null
        val sameAuthor = pixiv && PixivNovel.validId(candidate.authorId)?.let(authors::contains) == true
        val sameSeries = pixiv && PixivNovel.validId(candidate.seriesId)?.let(series::contains) == true
        val recalls = buildSet {
            if (sameAuthor) add(RecallType.SAME_AUTHOR)
            if (sameSeries) add(RecallType.SAME_SERIES)
            if (matches.isNotEmpty()) {
                if (RecallType.TAG_SEARCH in candidate.recalls) add(RecallType.TAG_SEARCH)
                if (RecallType.RELATED_TAG in candidate.recalls) add(RecallType.RELATED_TAG)
            }
            if (RecallType.EXPLORE in candidate.recalls) add(RecallType.EXPLORE)
        }
        val feedbackTag = tags.keys.firstOrNull(feedback.likedTags::contains)
        val authorPenalty = pixiv && PixivNovel.validId(candidate.authorId)?.let(feedback.dismissedAuthors::contains) == true
        val points = (tagPoints + (if (sameAuthor) 20 else 0) + (if (sameSeries) 10 else 0) +
            (recalls.maxOfOrNull { it.points } ?: 0) + (if (feedbackTag != null) 5 else 0) -
            (if (authorPenalty) 5 else 0)).roundToInt().coerceIn(0, 100)
        return RecommendationScore(points, matches, sameAuthor, sameSeries, recalls, feedbackTag, authorPenalty)
    }

    fun select(
        candidates: List<NovelCandidate>, interests: List<InterestTag>, authors: Set<String>, series: Set<String>,
        excluded: Set<String>, now: Long, batch: Int,
        limit: Int = defaultRecommendationLimit, feedback: RankingFeedback = RankingFeedback(),
    ): RecommendationSelection {
        val profile = eligible(interests).take(5)
        val blocked = InterestProfile.suppressedTags(interests)
        val rejected = mutableListOf<Pair<NovelCandidate, RecommendationRejection>>()
        val allowed = candidates.filter { WebAddress.isAllowed(it.url) && it.title.isNotBlank() }
        val unique = deduplicateCandidates(allowed, rejected)
        val scored = unique.mapNotNull { candidate ->
            val key = key(candidate.url)
            val tags = candidate.evidence().keys
            if (key in excluded || candidate.mirrorKey in excluded) {
                rejected += candidate to RecommendationRejection.Excluded
                return@mapNotNull null
            }
            if (tags.any { it in blocked }) {
                rejected += candidate to RecommendationRejection.Blocked
                return@mapNotNull null
            }
            val score = scoreWithProfile(candidate, profile, authors, series, feedback)
            if (score.points < 30 && !score.sameSeries) {
                rejected += candidate to RecommendationRejection.BelowThreshold
                return@mapNotNull null
            }
            val matches = score.matches.take(3)
            candidate to Recommendation(key, candidate.title, candidate.url, host(candidate.url), tags.packTags(),
                matches.map { it.first.tag }.packTags(), candidate.authorName, score.sameAuthor, score.sameSeries,
                score.points, shownAt = now, batch = batch, verification = candidate.verification.name,
                recalls = score.recalls.map { it.name }.sorted().packTags(),
                authorId = PixivNovel.validId(candidate.authorId).takeIf { candidate.origin == RecommendationOrigin.Pixiv },
                mirrorKey = candidate.mirrorKey,
                tagProvenance = matches.map { (interest, evidence) -> "${evidence.name}\t${interest.tag}" }.packTags(),
                feedbackTag = score.feedbackTag, feedbackAuthorPenalty = score.feedbackAuthorPenalty)
        }.sortedWith(compareByDescending<Pair<NovelCandidate, Recommendation>> { it.second.score }
            .thenBy { it.second.title }.thenBy { it.second.workKey })
        val count = limit.coerceIn(recommendationLimits)
        val ranked = scored.take(count)
        rejected += scored.drop(count).map { it.first to RecommendationRejection.BatchLimit }
        return RecommendationSelection(ranked.map { it.second }, ranked.map { it.first }, rejected, scored.map { it.second })
    }
}
