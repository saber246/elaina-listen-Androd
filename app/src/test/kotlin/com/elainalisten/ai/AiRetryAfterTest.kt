package com.elainalisten.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiRetryAfterTest {
    @Test
    fun acceptsDelaySecondsIncludingZero() {
        assertEquals(7_000L, retryAfterMillis(" 7 ", nowMillis = 0))
        assertEquals(0L, retryAfterMillis("0", nowMillis = 0))
    }

    @Test
    fun acceptsHttpDateAndClampsPastDates() {
        val date = "Thu, 1 Jan 1970 00:00:10 GMT"
        assertEquals(8_000L, retryAfterMillis(date, nowMillis = 2_000))
        assertEquals(0L, retryAfterMillis(date, nowMillis = 12_000))
    }

    @Test
    fun invalidOrAbsentValueUsesDefaultDelay() {
        assertNull(retryAfterMillis("soon"))
        assertNull(retryAfterMillis(null))
    }
}
