package com.elainalisten.data

import com.elainalisten.article.PixivNovel

internal sealed interface PixivLookup {
    data class Tag(val word: String, val type: RecallType) : PixivLookup
    data class Author(val id: String) : PixivLookup
    data class Series(val id: String) : PixivLookup
    data class Metadata(val id: String) : PixivLookup
}

internal data class RecommendationBatch(
    val number: Int,
    val pixiv: List<PixivLookup> = emptyList(),
    val web: String? = null,
    val probes: Int = 0,
    val cached: List<NovelCandidate> = emptyList(),
)

internal object RecommendationPlan {
    fun authors(works: Collection<WorkTags>, liked: Set<String>): List<String> =
        works.filter { it.workKey.startsWith("pixiv:") }.mapNotNull { work ->
            PixivNovel.validId(work.authorId)?.let { it to if (work.workKey in liked) 2 else 1 }
        }.groupBy({ it.first }, { it.second }).entries
            .sortedWith(compareByDescending<Map.Entry<String, List<Int>>> { it.value.sum() }
                .thenByDescending { it.value.size }.thenBy { it.key })
            .take(5).map { it.key }

    fun build(
        interests: List<InterestTag>,
        works: Collection<WorkTags>,
        authors: List<String>,
        series: Set<String>,
        catalogs: Map<String, PixivCatalog>,
        pendingId: String?,
    ): List<RecommendationBatch> {
        val tags = RecommendationRank.eligible(interests).map(InterestTag::tag)
        val primary = tags.take(2)
        val related = tags.drop(2).take(1)
        val exploration = exploration(tags, primary + related, works,
            interests.filter { it.blocked || it.deleted }.map { it.tag }.toSet())
        val capacity = 7 - primary.size - related.size - if (exploration == null) 0 else 1
        val metadata = listOfNotNull(pendingId?.let(PixivLookup::Metadata))
        val connections = buildList {
            authors.firstOrNull()?.let { add(PixivLookup.Author(it)) }
            series.firstOrNull { it !in catalogs }?.let { add(PixivLookup.Series(it)) }
            addAll(authors.drop(1).map(PixivLookup::Author))
        }.take(capacity - metadata.size) + metadata
        val cached = series.flatMap { id -> catalogs[id]?.recommendationCandidates().orEmpty() }
        return listOfNotNull(
            RecommendationBatch(1, primary.map { PixivLookup.Tag(it, RecallType.TAG_SEARCH) },
                primary.firstOrNull()?.let(::webQuery), probes = 2),
            RecommendationBatch(2, related.map { PixivLookup.Tag(it, RecallType.RELATED_TAG) },
                tags.getOrNull(1)?.let(::webQuery), probes = 1),
            RecommendationBatch(3, connections, cached = cached),
            exploration?.let { RecommendationBatch(4, listOf(PixivLookup.Tag(it, RecallType.EXPLORE))) },
        )
    }

    private fun webQuery(tag: String): String = "$tag 小说 正文 在线阅读"

    private fun exploration(
        interests: List<String>, used: List<String>, works: Collection<WorkTags>, suppressed: Set<String>,
    ): String? {
        val pairs = mutableMapOf<Pair<String, String>, Int>()
        val anchors = interests.take(5)
        for (work in works.distinctBy { it.workKey }) {
            val tags = work.tags().distinct()
            for (anchor in tags.filter { it in anchors }) {
                for (term in tags.filter { it != anchor && it !in used && it !in suppressed }) {
                    val pair = anchor to term
                    pairs[pair] = pairs.getOrDefault(pair, 0) + 1
                }
            }
        }
        return pairs.entries.filter { it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<Pair<String, String>, Int>> { it.value }
                .thenBy { anchors.indexOf(it.key.first) }.thenBy { it.key.second })
            .firstOrNull()?.key?.second
    }
}

internal fun PixivCatalog.recommendationCandidates() = entries.filter { it.available }.map {
    NovelCandidate(it.title, PixivNovel.url(it.id), emptyList(), seriesId = id,
        verification = RecommendationVerification.PixivSeries, recalls = setOf(RecallType.SAME_SERIES))
}