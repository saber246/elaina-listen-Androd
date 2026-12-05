package com.elainalisten.data

internal fun deduplicateCandidates(
    candidates: List<NovelCandidate>,
    rejected: MutableList<Pair<NovelCandidate, RecommendationRejection>>,
): List<NovelCandidate> {
    fun merge(group: List<NovelCandidate>): NovelCandidate {
        val first = group.first()
        rejected += group.drop(1).map { it to RecommendationRejection.Duplicate }
        val evidence = group.flatMap { it.evidence().entries }.groupBy({ it.key }, { it.value })
            .mapValues { (_, sources) -> sources.max() }
        return first.copy(
            tags = evidence.keys.toList(),
            tagEvidence = evidence,
            authorId = group.mapNotNull { it.authorId }.distinct().singleOrNull(),
            authorName = group.mapNotNull { it.authorName }.distinct().singleOrNull(),
            seriesId = group.mapNotNull { it.seriesId }.distinct().singleOrNull(),
            recalls = group.flatMap { it.recalls }.toSet(),
            mirrorKey = group.mapNotNull { it.mirrorKey }.distinct().singleOrNull(),
        )
    }
    val byUrl = candidates.groupBy { RecommendationRank.key(it.url) }.values.map(::merge)
    return byUrl.groupBy { it.mirrorKey ?: RecommendationRank.key(it.url) }.values.map(::merge)
}
