package com.elainalisten.data

internal enum class RecommendationFeedback(val status: String, val delta: Double) {
    Want("WANT", .05),
    Dismiss("DISMISSED", -.1),
}

internal fun adjustInterests(
    current: List<InterestTag>,
    result: Recommendation,
    feedback: RecommendationFeedback,
): List<InterestTag> {
    val tags = result.matches.unpackTags().ifEmpty { result.tags.unpackTags().take(3) }
    val indexed = current.associateBy { it.tag }
    return tags.distinct().mapNotNull { tag ->
        val previous = indexed[tag] ?: InterestTag(tag, 0.0)
        if (previous.deleted || previous.blocked) return@mapNotNull null
        previous.copy(
            weight = (previous.weight + feedback.delta).coerceIn(0.0, 1.0),
            adjustment = if (previous.manual) previous.adjustment
                else (previous.adjustment + feedback.delta).coerceIn(-1.0, 1.0),
        )
    }
}
