package com.elainalisten.data

import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.PixivPageReader
import com.elainalisten.browser.RecommendationHttpError
import com.elainalisten.browser.WebAddress
import com.elainalisten.browser.WebNovelEvidence
import com.elainalisten.browser.WebNovelHit
import com.elainalisten.browser.searchEncode
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal class WebRecommendationSource(
    private val discover: suspend (String) -> List<WebNovelHit>,
    private val verify: suspend (String) -> WebNovelEvidence,
) : RecommendationSource {
    private val checked = mutableSetOf<String>()

    override suspend fun search(batch: RecommendationBatch, lane: SourceRun) {
        val query = batch.web ?: return
        val hits = lane.request(RequestKind.Query, query) { discover(query) } ?: return
        lane.found(hits.size, query)
        val probes = mutableListOf<String>()
        for (hit in hits) {
            if (!WebAddress.isAllowed(hit.url) || PixivNovel.isOrigin(hit.url)) {
                lane.reject(RecommendationRejection.ForeignSource)
                continue
            }
            val key = RecommendationRank.key(hit.url)
            if (key in checked) {
                lane.reject(RecommendationRejection.Duplicate)
                continue
            }
            if (probes.size >= batch.probes) {
                lane.reject(RecommendationRejection.BatchLimit)
                continue
            }
            checked += key
            probes += hit.url
        }
        val recall = if (batch.number == 1) RecallType.TAG_SEARCH else RecallType.RELATED_TAG
        coroutineScope {
            probes.forEach { url ->
                launch {
                    when (val evidence = lane.request(RequestKind.Probe) { verify(url) }) {
                        is WebNovelEvidence.Verified -> {
                            lane.verified()
                            lane.emit(listOf(evidence.candidate.copy(recalls = setOf(recall))))
                        }
                        is WebNovelEvidence.Rejected -> lane.reject(evidence.reason)
                        null -> lane.reject(RecommendationRejection.Unreadable)
                    }
                }
            }
        }
    }
}

internal class PixivRecommendationSource(
    private val withSession: suspend (suspend (PixivPageReader?) -> Unit) -> Unit,
    private val saveMetadata: suspend (String, PixivMetadata?) -> Unit,
) : RecommendationSource {
    private var previousRequestNs = 0L

    private suspend fun pace() {
        val elapsed = (System.nanoTime() - previousRequestNs) / 1_000_000
        delay((800 - elapsed).coerceAtLeast(0))
        previousRequestNs = System.nanoTime()
    }

    override suspend fun search(batch: RecommendationBatch, lane: SourceRun) {
        if (batch.pixiv.isEmpty()) return
        withSession { reader ->
            if (reader == null) throw RecommendationHttpError(401)
            for (lookup in batch.pixiv) {
                pace()
                when (lookup) {
                    is PixivLookup.Tag -> {
                        val word = searchEncode(lookup.word)
                        val rows = lane.request(RequestKind.Query, lookup.word) {
                            reader.response("/ajax/search/novels/$word?word=$word&order=date_d&mode=safe&s_mode=s_tag_full&p=1",
                                reportStatus = true)?.optJSONObject("body")?.optJSONObject("novel")?.optJSONArray("data")
                        } ?: continue
                        val candidates = rows.records().mapNotNull { it.candidate(lookup.type) }
                        val matches = if (lookup.type == RecallType.EXPLORE) {
                            val tag = InterestProfile.normalize(lookup.word)
                            candidates.filter { tag in it.evidence() }
                        } else candidates
                        lane.found(rows.length(), lookup.word)
                        lane.reject(RecommendationRejection.BatchLimit, rows.length() - maxPixivListings)
                        lane.reject(RecommendationRejection.InvalidMetadata, minOf(rows.length(), maxPixivListings) - candidates.size)
                        lane.reject(RecommendationRejection.BelowThreshold, candidates.size - matches.size)
                        lane.emit(matches)
                    }
                    is PixivLookup.Author -> {
                        val label = "作者 ${lookup.id}"
                        val novels = lane.request(RequestKind.Query, label) {
                            reader.response("/ajax/user/${lookup.id}/profile/top", reportStatus = true)
                                ?.optJSONObject("body")?.opt("novels")
                        } ?: continue
                        val candidates = when (novels) {
                            is JSONArray -> novels.records().mapNotNull { it.candidate(RecallType.SAME_AUTHOR, lookup.id) }
                            is JSONObject -> novels.keys().asSequence().take(maxPixivListings).mapNotNull {
                                novels.optJSONObject(it)?.candidate(RecallType.SAME_AUTHOR, lookup.id, it)
                            }.toList()
                            else -> emptyList()
                        }
                        val raw = when (novels) {
                            is JSONArray -> novels.length()
                            is JSONObject -> novels.length()
                            else -> 0
                        }
                        lane.found(raw, label)
                        lane.reject(RecommendationRejection.BatchLimit, raw - maxPixivListings)
                        lane.reject(RecommendationRejection.InvalidMetadata, minOf(raw, maxPixivListings) - candidates.size)
                        lane.emit(candidates)
                    }
                    is PixivLookup.Series -> {
                        val label = "系列 ${lookup.id}"
                        val rows = lane.request(RequestKind.Query, label) {
                            reader.response("/ajax/novel/series/${lookup.id}/content_titles", reportStatus = true)
                                ?.optJSONArray("body")
                        } ?: continue
                        val candidates = PixivCatalog(lookup.id, "", PixivNovel.catalog(rows)).recommendationCandidates()
                        lane.found(rows.length(), label)
                        lane.reject(RecommendationRejection.InvalidMetadata, rows.length() - candidates.size)
                        lane.emit(candidates)
                    }
                    is PixivLookup.Metadata -> {
                        val detail = lane.request(RequestKind.Metadata) { reader.readPixivMetadata(lookup.id) }
                        saveMetadata(lookup.id, detail)
                    }
                }
            }
        }
    }

    private fun JSONArray.records() = (0 until minOf(length(), maxPixivListings)).mapNotNull(::optJSONObject)

    private fun JSONObject.candidate(type: RecallType, author: String? = null, fallbackId: String? = null): NovelCandidate? {
        val id = PixivNovel.validId(optString("id")) ?: PixivNovel.validId(fallbackId) ?: return null
        val title = optString("title").trim().take(250).ifBlank { return null }
        if (!optBoolean("available", true)) return null
        val verifiedAuthor = PixivNovel.validId(optString("userId"))
        if (author != null && verifiedAuthor != null && author != verifiedAuthor) return null
        val tags = NovelTags.evidence(title) + InterestProfile.clean(PixivNovel.tags(this)).associateWith { TagEvidence.Official }
        return NovelCandidate(title, PixivNovel.url(id), tags.keys.toList(),
            verifiedAuthor ?: author, PixivNovel.authorName(this), PixivNovel.validId(optString("seriesId")),
            recalls = setOf(type), tagEvidence = tags)
    }
}

private const val maxPixivListings = 40

internal data class PixivMetadata(val tags: List<String>, val authorId: String?, val authorName: String?)

internal suspend fun PixivPageReader.readPixivMetadata(id: String): PixivMetadata? {
    val detail = try {
        response("/ajax/novel/$id", reportStatus = true)?.optJSONObject("body")
    } catch (failure: RecommendationHttpError) {
        if (failure.status !in setOf(404, 410)) throw failure
        return PixivMetadata(emptyList(), null, null)
    } ?: return null
    if (PixivNovel.validId(detail.optString("id")) != id) return null
    return PixivMetadata(PixivNovel.tags(detail), PixivNovel.validId(detail.optString("userId")), PixivNovel.authorName(detail))
}
