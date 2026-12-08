package com.elainalisten

import com.elainalisten.comic.source.ComicSourceException
import com.elainalisten.comic.source.EhComicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EhComicSourceTest {
    private val gallery = "https://e-hentai.org/g/123/aaaaaa/"
    private val first = "https://e-hentai.org/s/bbbbbb/123-1"
    private val second = "https://e-hentai.org/s/cccccc/123-2"

    @Test fun importsOrderedPagesFromSameGalleryOnly() = runBlocking {
        val source = EhComicSource { url ->
            when (url) {
                gallery -> """
                    <h1 id="gn">Fixture</h1>
                    <table id="gdd"><tr><td class="gdt2">2 pages</td></tr></table>
                    <div id="gdt"><a href="$second">2</a><a href="https://example.com/s/dddddd/123-1">outside</a></div>
                """.trimIndent()
                "$gallery?p=1" -> """<div id="gdt"><a href="$first">1</a></div>"""
                else -> null
            }
        }
        assertNull(source.identify("https://e-hentai.org.example.com/g/123/aaaaaa/"))
        val imported = source.read(gallery)
        assertEquals("eh:123", imported.work.id)
        assertEquals(1, imported.work.rating)
        assertEquals(listOf(first, second), imported.pages.map { it.reference })
    }

    @Test fun verificationAndCancellationStopBeforeImport() = runBlocking {
        val challenge = EhComicSource { "<html><title>Verification</title></html>" }
        assertTrue(runCatching { challenge.read(gallery) }.exceptionOrNull() is ComicSourceException)
        val cancelled = EhComicSource { throw CancellationException("cancelled") }
        assertTrue(runCatching { cancelled.read(gallery) }.exceptionOrNull() is CancellationException)
    }
}
