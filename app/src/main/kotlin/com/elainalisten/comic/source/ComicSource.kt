package com.elainalisten.comic.source

import com.elainalisten.comic.data.ComicChapter
import com.elainalisten.comic.data.ComicLibraryRepository
import com.elainalisten.comic.data.ComicPage
import com.elainalisten.comic.data.ComicWork
import java.io.IOException

internal class ComicSourceException(message: String) : IOException(message)

internal data class ComicImport(val work: ComicWork, val chapters: List<ComicChapter>, val pages: List<ComicPage>) {
    suspend fun save(library: ComicLibraryRepository) = library.save(work, chapters, pages)
}

internal interface ComicSource {
    fun identify(reference: String): String?
    suspend fun read(reference: String): ComicImport
}

internal fun singleChapter(work: ComicWork, references: List<ComicPage>): ComicImport {
    if (references.isEmpty()) throw ComicSourceException("没有找到可读图片")
    val chapter = ComicChapter(work.id, "main", work.title, 0, references.size, work.reference)
    return ComicImport(work, listOf(chapter), references)
}
