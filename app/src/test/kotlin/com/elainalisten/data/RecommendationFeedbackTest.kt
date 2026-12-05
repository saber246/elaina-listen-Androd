package com.elainalisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationFeedbackTest {
    private val candidate = NovelCandidate("故事", "https://www.pixiv.net/novel/show.php?id=11", listOf("奇幻"),
        recalls = setOf(RecallType.TAG_SEARCH))
    private val interests = listOf(InterestTag("奇幻", .6, manual = true), InterestTag("言情", .8, manual = true))

    @Test
    fun feedbackChangesNextRankAndPreservesUserEditedStatus() {
        fun rank(rows: List<InterestTag>) = RecommendationRank.select(listOf(candidate), rows, emptySet(), emptySet(),
            emptySet(), 0, 1).rows.single()
        val before = rank(interests)
        val wanted = adjustInterests(interests, before, RecommendationFeedback.Want).single()
        assertEquals(.65, wanted.weight, .0001)
        assertTrue(wanted.manual)
        val dismissed = adjustInterests(interests, before, RecommendationFeedback.Dismiss).single()
        assertEquals(.5, dismissed.weight, .0001)
        assertTrue(rank(listOf(wanted, interests.last())).score > before.score)
        assertTrue(rank(listOf(dismissed, interests.last())).score < before.score)
    }

    @Test
    fun blockedTagsSuppressMatchingCandidatesAndIgnoreFeedback() {
        val blocked = interests.first().copy(blocked = true)
        assertTrue(RecommendationRank.select(listOf(candidate), listOf(blocked), emptySet(), emptySet(),
            emptySet(), 0, 1).rows.isEmpty())
        val result = Recommendation("pixiv:11", candidate.title, candidate.url, "pixiv.net", "奇幻", "奇幻",
            null, false, false, 40, shownAt = 0, batch = 1)
        assertTrue(adjustInterests(listOf(blocked), result, RecommendationFeedback.Want).isEmpty())
        val revised = adjustInterests(listOf(InterestTag("奇幻", .2)), result, RecommendationFeedback.Dismiss).single()
        assertEquals(-.1, revised.adjustment, .0001)
    }
}
