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
        val lightweight = works.size <= 2
        val tags = RecommendationRank.eligible(interests).map(InterestTag::tag).distinctBy(InterestProfile::normalize)
        val primary = tags.take(if (lightweight) 1 else 2)
        val related = if (lightweight) emptyList() else tags.drop(2).take(1)
        val exploration = if (lightweight) null else exploration(tags, primary + related, works,
            InterestProfile.suppressedTags(interests))
        val capacity = 7 - primary.size - related.size - if (exploration == null) 0 else 1
        val metadata = listOfNotNull(pendingId?.let(PixivLookup::Metadata))
        val connections = buildList {
            val missingSeries = series.firstOrNull { it !in catalogs }?.let(PixivLookup::Series)
            val author = authors.firstOrNull()?.let(PixivLookup::Author)
            if (lightweight) {
                (missingSeries ?: author)?.let(::add)
                return@buildList
            }
            author?.let(::add)
            missingSeries?.let(::add)
            addAll(authors.drop(1).map(PixivLookup::Author))
        }.take(capacity - metadata.size) + metadata
        val cached = series.flatMap { id -> catalogs[id]?.recommendationCandidates().orEmpty() }
        return listOfNotNull(
            RecommendationBatch(1, primary.map { PixivLookup.Tag(it, RecallType.TAG_SEARCH) },
                primary.firstOrNull()?.let(::webQuery), probes = 2),
            if (lightweight) null else RecommendationBatch(2, related.map { PixivLookup.Tag(it, RecallType.RELATED_TAG) },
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
        val anchors = interests.take(5).map(InterestProfile::normalize)
        val searched = used.map(InterestProfile::normalize).toSet()
        for (work in works.distinctBy { it.workKey }) {
            val tags = work.tags().map(InterestProfile::normalize).distinct()
            for (anchor in tags.filter { it in anchors && it !in suppressed }) {
                for (term in tags.filter { it != anchor && it !in searched && it !in suppressed }) {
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
