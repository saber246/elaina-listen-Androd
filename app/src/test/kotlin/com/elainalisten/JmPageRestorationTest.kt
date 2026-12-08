package com.elainalisten

import com.elainalisten.comic.image.JmPageRestoration
import com.elainalisten.comic.image.JmPageRestoration.Strip
import org.junit.Assert.assertEquals
import org.junit.Test

class JmPageRestorationTest {
    @Test fun fixedAndHashedCountersAcrossThresholds() {
        assertEquals(0, JmPageRestoration.count(220979, 220980, "00001"))
        assertEquals(10, JmPageRestoration.count(268849, 220980, "00001"))
        val digest = java.security.MessageDigest.getInstance("MD5")
        for ((chapter, modulo) in listOf(268850L to 10, 421925L to 10, 421926L to 8)) {
            val last = digest.digest("${chapter}00001".toByteArray()).last().toInt() and 15
            val expected = ("0123456789abcdef"[last].code % modulo) * 2 + 2
            assertEquals(expected, JmPageRestoration.count(chapter, 220980, "00001"))
        }
    }

    @Test fun reordersUnevenStripsWithoutDroppingEdgeRows() {
        assertEquals(listOf(Strip(6, 0, 4), Strip(3, 4, 3), Strip(0, 7, 3)), JmPageRestoration.strips(10, 3))
        assertEquals(listOf(Strip(4, 0, 2), Strip(2, 2, 2), Strip(0, 4, 2)), JmPageRestoration.strips(6, 3))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsImageShorterThanItsStripCount() {
        JmPageRestoration.strips(3, 10)
    }
}
