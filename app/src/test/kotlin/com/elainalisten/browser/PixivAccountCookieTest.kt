package com.elainalisten.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PixivAccountCookieTest {
    @Test
    fun parsesLoginCookie() {
        assertEquals("12345678", pixivAccountIdFromCookie("PHPSESSID=12345678_abc"))
    }

    @Test
    fun parsesLoginCookieAfterOtherCookies() {
        assertEquals("12345678", pixivAccountIdFromCookie("locale=ja; PHPSESSID=12345678_abc; theme=dark"))
    }

    @Test
    fun rejectsGuestCookie() {
        assertNull(pixivAccountIdFromCookie("PHPSESSID=0123456789abcdef0123456789abcdef"))
    }

    @Test
    fun rejectsMissingCookie() {
        assertNull(pixivAccountIdFromCookie(null))
        assertNull(pixivAccountIdFromCookie("otherPHPSESSID=12345678_abc"))
    }

    @Test
    fun rejectsValueWithoutUnderscore() {
        assertNull(pixivAccountIdFromCookie("PHPSESSID=12345678"))
    }

    @Test
    fun rejectsInvalidId() {
        assertNull(pixivAccountIdFromCookie("PHPSESSID=0_abc"))
        assertNull(pixivAccountIdFromCookie("PHPSESSID=0123_abc"))
        assertNull(pixivAccountIdFromCookie("PHPSESSID=12a3_abc"))
        assertNull(pixivAccountIdFromCookie("PHPSESSID=12345678901234567_abc"))
    }

    @Test
    fun rejectsEmptyValueOrSessionSuffix() {
        assertNull(pixivAccountIdFromCookie("PHPSESSID="))
        assertNull(pixivAccountIdFromCookie("PHPSESSID=12345678_"))
    }

    @Test
    fun rejectsDuplicateSessionCookies() {
        assertNull(pixivAccountIdFromCookie("PHPSESSID=12345678_abc; PHPSESSID=87654321_def"))
        assertNull(pixivAccountIdFromCookie("PHPSESSID=; PHPSESSID=12345678_abc"))
    }
}
