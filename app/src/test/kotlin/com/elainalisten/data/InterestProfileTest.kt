package com.elainalisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterestProfileTest {
    @Test
    fun likingDoublesContributionAndRemovingLikeRestoresIt() {
        val ordinary = InterestProfile.Seed(listOf("科幻"), queued = true, addedAt = 100)
        val favorite = ordinary.copy(tags = listOf("奇幻"), liked = true)
        val adjusted = InterestProfile.calculate(listOf(ordinary, favorite), emptyList(), 100).associateBy { it.tag }
        assertEquals(1.0, adjusted.getValue("奇幻").weight, .0001)
        assertEquals(.5, adjusted.getValue("科幻").weight, .0001)
        val restored = InterestProfile.calculate(listOf(ordinary, favorite.copy(liked = false)), adjusted.values.toList(), 100)
        assertTrue(restored.all { it.weight == 1.0 })
    }

    @Test
    fun normalizationPriorityAndEmptyManualOverride() {
        assertEquals(listOf("言情", "sf"), InterestProfile.clean(listOf(" 戀 愛 ", "ＳＦ", "sf")))
        assertEquals(listOf("奇幻", "科幻"), WorkTags("work", "奇幻", "科幻").tags())
        assertEquals(emptyList<String>(), WorkTags("work", "奇幻", "科幻", "").tags())
        assertTrue("悬疑" in InterestProfile.derive("雨夜", "谜案终于破解。密室开门了。"))
    }

    @Test
    fun allWorksContributeAndSavedDateAndQueueChangeTheirWeights() {
        val now = 400 * dayMs
        val current = InterestProfile.Seed(listOf("奇幻"), queued = true, addedAt = now)
        val old = InterestProfile.Seed(listOf("科幻"), queued = false, addedAt = now - 180 * dayMs)
        val rows = InterestProfile.calculate(listOf(current, old), emptyList(), now).associateBy { it.tag }
        assertEquals(1.0, rows.getValue("奇幻").weight, 0.0001)
        assertEquals(.5 / 1.2, rows.getValue("科幻").weight, 0.0001)
        val manual = InterestTag("奇幻", .4, manual = true)
        val removed = InterestTag("科幻", 0.0, deleted = true)
        val revised = InterestProfile.calculate(listOf(current, old), listOf(manual, removed), now)
        assertEquals(manual, revised.first { it.tag == "奇幻" })
        assertTrue(revised.first { it.tag == "科幻" }.deleted)
        assertFalse(InterestProfile.calculate(emptyList(), emptyList(), now).isNotEmpty())
    }
}
