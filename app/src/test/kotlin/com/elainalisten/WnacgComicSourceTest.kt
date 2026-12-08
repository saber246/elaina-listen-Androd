package com.elainalisten

import com.elainalisten.comic.source.ComicSourceException
import com.elainalisten.comic.source.WnacgComicSource
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WnacgComicSourceTest {
    private val root = "https://www.wnacg.com"
    private val index = "$root/photos-index-aid-123.html"
    private val gallery = "$root/photos-gallery-aid-123.html"

    @Test fun identifiesSupportedLinksAndImportsSingleChapter() = runBlocking {
        val source = WnacgComicSource { url ->
            when (url) {
                index -> """<h2>Fixture</h2><div class="uwuinfo"><p>Author</p></div>
                    <div class="uwthumb"><img src="//img.wnacg.com/cover.jpg"></div>"""
                gallery -> """<script>var pages = ["//img.wnacg.com/2.JPG?x=1", "//img.wnacg.com/1.png"];</script>"""
                else -> null
            }
        }
        assertEquals("123", source.identify("https://wn01.cfd/photos-list-page-2-aid-123.html"))
        assertEquals("123", source.identify("$root/photos-slide-aid-123-sid-8.html"))
        assertNull(source.identify("https://wnacg.com.example.org/photos-index-aid-123.html"))
        val result = source.read(gallery)
        assertEquals("wnacg:123", result.work.id)
        assertEquals(index, result.work.reference)
        assertEquals("Author", result.work.author)
        assertEquals("https://img.wnacg.com/cover.jpg", result.work.cover)
        assertEquals(1, result.work.rating)
        assertEquals(listOf(0, 1), result.pages.map { it.page })
        assertEquals(listOf("https://img.wnacg.com/2.JPG?x=1", "https://img.wnacg.com/1.png"),
            result.pages.map { it.reference })
    }

    @Test fun importsAndDeduplicatesPaginatedChapters() = runBlocking {
        val source = WnacgComicSource { url ->
            when (url) {
                index -> """<h2>Collection</h2><div class="uwconn"><label>章節：</label></div>
                    <div class="sr_compact"><a class="tagshow" data-chid="5">First</a></div>
                    <div class="f_left paginator"><a href="/photos-index-aid-123-page-2.html">2</a></div>"""
                "$root/photos-index-aid-123-page-2.html" -> """<div class="sr_compact">
                    <a class="tagshow" data-chid="5">Repeated</a><a class="tagshow" data-chid="7">Second</a></div>"""
                "$root/photos-gallery-aid-5.html", "$root/photos-gallery-aid-7.html" -> """ "//img.wn01.cfd/1.webp" """
                else -> null
            }
        }
        val result = source.read(index)
        assertEquals(listOf("5", "7"), result.chapters.map { it.chapterId })
        assertEquals(listOf("First", "Second"), result.chapters.map { it.title })
        assertEquals(listOf(0, 0), result.pages.map { it.page })
    }

    @Test fun rejectsMissingTitleOversizedGalleryAndUnexpectedImageHosts() = runBlocking {
        val challenge = WnacgComicSource { "<title>Verification</title>" }
        val oversized = WnacgComicSource { url ->
            if (url == index) "<h2>Fixture</h2>" else "\"//img.wnacg.com/1.jpg\" ".repeat(2001)
        }
        val cancelled = WnacgComicSource { throw CancellationException("cancelled") }
        assertTrue(runCatching { challenge.read(index) }.exceptionOrNull() is ComicSourceException)
        assertTrue(runCatching { oversized.read(index) }.exceptionOrNull() is ComicSourceException)
        assertTrue(runCatching { cancelled.read(index) }.exceptionOrNull() is CancellationException)
        assertTrue(WnacgComicSource.isImage(URI("https://img.wn01.cfd/1.gif")))
        assertFalse(WnacgComicSource.isImage(URI("https://wnacg.com.example.org/1.jpg")))
        assertFalse(WnacgComicSource.isImage(URI("http://img.wnacg.com/1.jpg")))
        assertFalse(WnacgComicSource.isImage(URI("https://img.wnacg.com/1.php?name=.jpg")))
    }
}
