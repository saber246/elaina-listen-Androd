package com.elainalisten.comic.data

internal class ComicLibraryRepository(internal val dao: ComicDao) {
    val works = dao.works()
    val recent = dao.recent()
    val downloads = dao.downloads()

    suspend fun save(work: ComicWork, chapters: List<ComicChapter>, pages: List<ComicPage>) {
        require(work.id == "${work.source}:${work.sourceId}")
        require(chapters.all { it.workId == work.id })
        val byChapter = pages.groupBy(ComicPage::chapterId)
        require(pages.all { it.workId == work.id } && byChapter.keys.all { id -> chapters.any { it.chapterId == id } })
        require(chapters.all { chapter ->
            val ordinals = byChapter[chapter.chapterId].orEmpty().map(ComicPage::page).sorted()
            ordinals == (0 until chapter.pageCount).toList()
        })
        dao.merge(work, chapters, pages)
    }

    suspend fun saveProgress(progress: ComicProgress) {
        require(progress.fraction in 0f..1f)
        dao.putProgress(progress)
    }
}
