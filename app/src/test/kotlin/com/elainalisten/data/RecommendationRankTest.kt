package com.elainalisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationRankTest {
    private val url = "https://www.pixiv.net/novel/show.php?id=11"

    @Test
    fun exactlyThirtyIsRankedAndTwentyNineIsNot() {
        val interests = listOf(InterestTag("悬疑", 1.0), InterestTag("奇幻", .95), InterestTag("推理", .9),
            InterestTag("校园", .15))
        val accepted = NovelCandidate("故事一", url, listOf("悬疑"), recalls = setOf(RecallType.TAG_SEARCH))
        val rejected = accepted.copy(url = "https://fiction.test/story", tags = listOf("奇幻"))
        assertEquals(30, RecommendationRank.score(accepted, interests, emptySet(), emptySet()).points)
        assertEquals(29, RecommendationRank.score(rejected, interests, emptySet(), emptySet()).points)
        assertEquals(listOf(url), select(listOf(accepted, rejected), interests).rows.map { it.url })
    }

    @Test
    fun onlyStrongestFiveWithEligibleWeightsCanContribute() {
        val interests = listOf(InterestTag("悬疑", 1.0), InterestTag("奇幻", .9), InterestTag("推理", .8),
            InterestTag("校园", .7), InterestTag("历史", .6), InterestTag("武侠", .5), InterestTag("仙侠", .149))
        val weak = NovelCandidate("故事", url, listOf("武侠", "仙侠"), recalls = setOf(RecallType.TAG_SEARCH))
        assertEquals(0, RecommendationRank.score(weak, interests, emptySet(), emptySet()).points)
        assertTrue(select(listOf(weak), interests).rows.isEmpty())
        val all = weak.copy(tags = interests.map { it.tag })
        val row = select(listOf(all), interests).rows.single()
        assertEquals(70, row.score)
        assertEquals(listOf("悬疑", "奇幻", "推理"), row.matches.unpackTags())
    }

    @Test
    fun verifiedAuthorAloneIsTwentyEightAndVerifiedSeriesAloneIsEighteen() {
        val author = NovelCandidate("故事", url, emptyList(), "7", "同一个笔名", recalls = setOf(RecallType.SAME_AUTHOR))
        val missingId = author.copy(authorId = null)
        val episode = author.copy(authorId = null, seriesId = "5", recalls = setOf(RecallType.SAME_SERIES))
        assertEquals(28, RecommendationRank.score(author, emptyList(), setOf("7"), setOf("5")).points)
        assertEquals(28, RecommendationRank.score(author.copy(recalls = setOf(RecallType.TAG_SEARCH)),
            emptyList(), setOf("7"), setOf("5")).points)
        assertEquals(0, RecommendationRank.score(missingId, emptyList(), setOf("7"), setOf("5")).points)
        assertTrue(select(listOf(author, missingId), emptyList(), setOf("7"), setOf("5")).rows.isEmpty())
        val ranked = select(listOf(episode), emptyList(), setOf("7"), setOf("5")).rows.single()
        assertEquals(18, ranked.score)
        assertFalse(ranked.sameAuthor)
        assertTrue(ranked.sameSeries)
        assertEquals("", ranked.matches)
    }

    @Test
    fun duplicatesCombineEvidenceAndAwardOnlyTheStrongestRecallBonus() {
        val author = NovelCandidate("故事", url, listOf("魔法"), "7", "笔名", "5",
            recalls = setOf(RecallType.SAME_AUTHOR, RecallType.RELATED_TAG))
        val search = author.copy(recalls = setOf(RecallType.TAG_SEARCH, RecallType.SAME_SERIES))
        val row = select(listOf(author, search, search), listOf(InterestTag("奇幻", 1.0)), setOf("7"), setOf("5")).rows.single()
        assertEquals(100, row.score)
        assertEquals(4, row.recalls.unpackTags().size)
        assertEquals(listOf("奇幻"), row.matches.unpackTags())
    }

    @Test
    fun confidenceIsDiscountedAndManualEvidenceTakesPriority() {
        val candidate = NovelCandidate("故事", url, listOf("悬疑"), recalls = setOf(RecallType.TAG_SEARCH),
            tagEvidence = mapOf("悬疑" to TagEvidence.Title))
        val interests = listOf(InterestTag("悬疑", 1.0))
        assertEquals(40, RecommendationRank.score(candidate, interests, emptySet(), emptySet()).points)
        val verified = candidate.copy(tagEvidence = mapOf("悬疑" to TagEvidence.Official))
        val manual = candidate.copy(tagEvidence = mapOf("悬疑" to TagEvidence.Manual))
        val row = select(listOf(candidate, verified, manual), interests).rows.single()
        assertEquals(70, row.score)
        assertEquals("Manual\t悬疑", row.tagProvenance)
    }

    @Test
    fun smallProfilesUseOnlyObservedWeightsAndNoTagsDoesNotFabricatePoints() {
        val one = WorkTags("pixiv:1", "悬疑", "", profileAddedAt = 0)
        val two = WorkTags("pixiv:2", "奇幻", "", profileAddedAt = 0)
        val candidate = NovelCandidate("故事", url, listOf("悬疑"), recalls = setOf(RecallType.TAG_SEARCH))
        assertEquals(70, select(listOf(candidate), InterestProfile.calculate(listOf(one.seed(false, false)), emptyList(), 0)).rows.single().score)
        assertEquals(40, select(listOf(candidate), InterestProfile.calculate(listOf(one.seed(false, false),
            two.seed(false, false)), emptyList(), 0)).rows.single().score)
        assertTrue(select(listOf(candidate), emptyList()).rows.isEmpty())
    }

    @Test
    fun sameTitleAndDifferentAuthorsRemainDistinctAcrossDomains() {
        val book = NovelCandidate("同名小说", "https://a.test/reading/1", listOf("悬疑"), authorName = "甲",
            verification = RecommendationVerification.ReadableWeb, mirrorKey = "mirror:first")
        val other = book.copy(url = "https://b.test/reading/1", authorName = "乙", mirrorKey = "mirror:other")
        val mirror = book.copy(url = "https://c.test/copy/1")
        val rows = select(listOf(book, other, mirror), listOf(InterestTag("悬疑", 1.0))).rows
        assertEquals(setOf("甲", "乙"), rows.map { it.authorName }.toSet())
        assertEquals(2, rows.size)
    }

    @Test
    fun keyDedupAndExclusionWindows() {
        assertEquals(RecommendationRank.key("https://foo.test/a?b=1"), RecommendationRank.key("https://www.foo.test/a/?utm_a=3&b=1#p"))
        val row = Recommendation("one", "title", "https://example.test", "example.test", "", "", null,
            false, false, 30, shownAt = 0, batch = 1)
        assertTrue(RecommendationRank.recent(row, 29 * dayMs))
        assertFalse(RecommendationRank.recent(row, 30 * dayMs))
        assertTrue(RecommendationRank.recent(row.copy(status = "DISMISSED", feedbackAt = dayMs), 90 * dayMs))
        assertFalse(RecommendationRank.recent(row.copy(status = "DISMISSED", feedbackAt = dayMs), 91 * dayMs))
    }

    private fun select(candidates: List<NovelCandidate>, interests: List<InterestTag>, authors: Set<String> = emptySet(),
                       series: Set<String> = emptySet()) =
        RecommendationRank.select(candidates, interests, authors, series, emptySet(), 0, 1)
}
