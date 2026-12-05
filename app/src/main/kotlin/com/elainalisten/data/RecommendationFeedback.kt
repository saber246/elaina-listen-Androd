package com.elainalisten.data

import com.elainalisten.article.PixivNovel

internal enum class RecommendationFeedback(val status: String) {
    Want("WANT"), Dismiss("DISMISSED"),
}

internal data class RankingFeedback(
    val likedTags: Set<String> = emptySet(),
    val dismissedAuthors: Set<String> = emptySet(),
) {
    companion object {
        fun from(history: List<Recommendation>, now: Long): RankingFeedback {
            val recent = history.filter {
                it.feedbackRule == 1 && it.feedbackAt?.let { time -> now - time in 0 until 90 * dayMs } == true
            }
            return RankingFeedback(
                recent.filter { it.status == RecommendationFeedback.Want.status }
                    .flatMap { it.feedbackTags() }.map(InterestProfile::normalize).toSet(),
                recent.filter { it.status == RecommendationFeedback.Dismiss.status }
                    .mapNotNull { PixivNovel.validId(it.authorId) }.toSet(),
            )
        }
    }
}

private fun Recommendation.feedbackTags() = matches.unpackTags().ifEmpty { tags.unpackTags().take(3) }.distinct()

internal fun adjustInterests(
    current: List<InterestTag>,
    result: Recommendation,
    feedback: RecommendationFeedback,
): List<InterestTag> {
    if (feedback != RecommendationFeedback.Dismiss || PixivNovel.validId(result.authorId) != null) return emptyList()
    val indexed = current.associateBy { it.tag }
    val suppressed = InterestProfile.suppressedTags(current)
    return result.feedbackTags().mapNotNull { tag ->
        val previous = indexed[tag] ?: InterestTag(tag, 0.0)
        if (previous.manual || InterestProfile.normalize(tag) in suppressed) return@mapNotNull null
        previous.copy(
            weight = (previous.weight - .1).coerceIn(0.0, 1.0),
            adjustment = (previous.adjustment - .1).coerceIn(-1.0, 1.0),
        )
    }
}