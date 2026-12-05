package com.elainalisten.ai

import org.junit.Assert.*
import org.junit.Test

class ContinuationTest {
    @Test fun cursorContextIsBoundedAndInsertionKeepsBothSides() {
        val draft = "甲".repeat(6000) + "甲乙" + "丙丁" + "丁".repeat(2000)
        val request = Continuation(draft, 6002, "转折")
        assertEquals(4000, request.before.length)
        assertEquals(800, request.after.length)
        assertTrue(request.before.endsWith("甲乙"))
        assertTrue(request.after.startsWith("丙丁"))
        assertEquals(draft.substring(0, 6002) + "新段" + draft.substring(6002), request.insert("新段"))
        assertEquals(draft, request.original)
    }

    @Test fun chapterEndWorksAndUnpairedSurrogatesAreAvoided() {
        val end = Continuation("甲", 1, "")
        assertEquals("", end.after)
        assertEquals("甲乙", end.insert("乙"))
        assertEquals("🦊", Continuation("🦊", 1, "").before)
    }
}
