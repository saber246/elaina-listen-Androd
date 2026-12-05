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
    fun manualOverridesPreserveExistingNamesAndBlockLateAutomaticTags() {
        val legacyName = "旧版留下的一条很长的自定义小说标签"
        val work = WorkTags("one", "科幻\n奇幻", "悬疑", legacyName + "\n時間迴圈\n时间循环")
        val migrated = work.withTagOverrides()
        assertEquals(work.tags(), migrated.tags())
        val edited = migrated.editTags(listOf("惊悚"), listOf("時間迴圈")).copy(
            pixiv = "科幻\n奇幻\n推理", auto = "悬疑\n時間迴圈")
        assertEquals(setOf(legacyName, "时间循环", "惊悚", "推理"), edited.tags().toSet())
        assertEquals(null, InterestProfile.manualInput("十三个字的标签不应被偷偷截断"))
        assertEquals("𠮷".repeat(12), InterestProfile.manualInput("𠮷".repeat(12)))
        assertEquals(null, InterestProfile.manualInput("𠮷".repeat(13)))
        assertEquals("短", InterestProfile.manualInput("短"))
        assertEquals("时间循环", InterestProfile.normalize("時間迴圈"))
        assertEquals("克苏鲁", InterestProfile.normalize("克蘇魯"))
        assertEquals("灾后重建", InterestProfile.normalize("災後重建"))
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
