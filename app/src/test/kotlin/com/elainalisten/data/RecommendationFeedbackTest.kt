package com.elainalisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationFeedbackTest {
    private val work = NovelCandidate("故事", "https://www.pixiv.net/novel/show.php?id=11", listOf("奇幻"),
        authorId = "7", recalls = setOf(RecallType.TAG_SEARCH))
    private val interests = listOf(InterestTag("奇幻", .6, manual = true), InterestTag("言情", .8, manual = true))
    private val past = Recommendation("pixiv:20", "以前的故事", "https://www.pixiv.net/novel/show.php?id=20",
        "pixiv.net", "奇幻", "奇幻", "笔名", false, false, 40, shownAt = 0, batch = 1, feedbackRule = 1)

    @Test
    fun wantAndAuthorDismissApplyOnceAndDoNotEditProfileWeights() {
        val want = past.copy(status = "WANT", feedbackAt = 1)
        val dismiss = past.copy(status = "DISMISSED", feedbackAt = 1, authorId = "7")
        val base = RecommendationRank.score(work, interests, emptySet(), emptySet())
        val positive = RankingFeedback.from(listOf(want, want), 2)
        val raised = RecommendationRank.score(work, interests, emptySet(), emptySet(), positive)
        assertEquals(base.points + 5, raised.points)
        assertEquals("奇幻", raised.feedbackTag)
        val mixed = RankingFeedback.from(listOf(want, dismiss, dismiss), 2)
        val balanced = RecommendationRank.score(work, interests, emptySet(), emptySet(), mixed)
        assertEquals(base.points, balanced.points)
        assertTrue(balanced.feedbackAuthorPenalty)
        assertTrue(adjustInterests(interests, want, RecommendationFeedback.Want).isEmpty())
        assertTrue(adjustInterests(interests, dismiss, RecommendationFeedback.Dismiss).isEmpty())
        assertNull(RecommendationRank.score(work, interests, emptySet(), emptySet(),
            RankingFeedback.from(listOf(want), 92 * dayMs)).feedbackTag)
    }

    @Test
    fun dismissWithoutAuthorOnlyAdjustsUnprotectedAutomaticWeights() {
        val active = InterestTag("奇幻", .2)
        val updated = adjustInterests(listOf(active), past, RecommendationFeedback.Dismiss).single()
        assertEquals(-.1, updated.adjustment, .0001)
        assertEquals(.1, updated.weight, .0001)
        assertTrue(adjustInterests(listOf(active.copy(blocked = true)), past, RecommendationFeedback.Dismiss).isEmpty())
        assertTrue(adjustInterests(listOf(active.copy(deleted = true)), past, RecommendationFeedback.Dismiss).isEmpty())
        assertTrue(adjustInterests(interests, past, RecommendationFeedback.Dismiss).isEmpty())
    }
}