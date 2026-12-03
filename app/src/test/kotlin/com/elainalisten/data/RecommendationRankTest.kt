package com.elainalisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationRankTest {
    @Test
    fun rankingUsesAllFourFactorsAndCapsAtOneHundred() {
        val url = "https://www.pixiv.net/novel/show.php?id=11"
        val candidate = NovelCandidate("故事", url, listOf("奇幻", "魔法", "悬疑", "推理"), "7", "笔名", "5")
        val interests = listOf(InterestTag("奇幻", 1.0), InterestTag("悬疑", 1.0), InterestTag("推理", 1.0))
        val rows = RecommendationRank.rank(listOf(candidate, candidate), interests, setOf("7"), setOf("5"),
            emptySet(), emptySet(), 0L, 1)
        assertEquals(100, rows.single().score)
        assertEquals(3, rows.single().matches.unpackTags().size)
        assertTrue(rows.single().sameAuthor)
        assertTrue(RecommendationRank.rank(listOf(candidate.copy(tags = emptyList(), authorId = null, seriesId = null)),
            interests, setOf("7"), setOf("5"), emptySet(), emptySet(), 0, 1).isEmpty())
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
}
