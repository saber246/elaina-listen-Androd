package com.elainalisten.browser

import com.elainalisten.article.ArticleExtractor
import com.elainalisten.article.PageSnapshot
import com.elainalisten.data.NovelCandidate
import com.elainalisten.data.NovelTags
import com.elainalisten.data.InterestProfile
import com.elainalisten.data.RecommendationRejection
import com.elainalisten.data.RecommendationVerification
import com.elainalisten.data.TagEvidence
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import org.jsoup.Jsoup

internal sealed interface WebNovelEvidence {
    data class Verified(val candidate: NovelCandidate) : WebNovelEvidence
    data class Rejected(val reason: RecommendationRejection) : WebNovelEvidence
}

private val directoryTitle = Regex(
    "^(?:目录|目錄|章节列表|章節列表|搜索结果|搜尋結果|搜索小说|广告|廣告|advertisement|search results|table of contents)" +
        "|(?:目录|目錄|章节列表|章節列表|搜索结果|搜尋結果|table of contents)\\s*$", RegexOption.IGNORE_CASE,
)
private val chapterHeading = Regex(
    "第[零〇一二三四五六七八九十百千万两0-9０-９]+[章节節回話话卷]|序章|楔子|番外|chapter\\s+[0-9]+",
    RegexOption.IGNORE_CASE,
)
private val chapterLink = Regex("^(?:第.+[章节節回話话卷]|chapter\\s+[0-9]+).*", RegexOption.IGNORE_CASE)
private val promotion = Regex("广告|廣告|立即下载|立即下載|下载后阅读|下載後閱讀|扫码阅读|掃碼閱讀|购买会员|購買會員|subscribe to read", RegexOption.IGNORE_CASE)
private val spaces = Regex("[\\s\\p{Z}]+")

internal fun verifyNovelPage(page: PageSnapshot): WebNovelEvidence {
    val document = Jsoup.parse(page.html, page.url)
    val heading = document.selectFirst("main h1, article h1, h1")?.text().orEmpty()
    val title = document.title().ifBlank { page.title }
    val linkedChapters = document.select("main a[href], article a[href], [id*=chapter] a[href]")
        .count { chapterLink.matches(it.text()) }
    val publisherMarksNovel = document.selectFirst(
        "[itemtype$=/Book], [itemtype$=/Chapter], [itemtype$=/Novel], meta[property=og:type][content=book]",
    ) != null
    val hasReadingContainer = document.selectFirst(
        "#chapter-content, .chapter-content, #chapterContent, #readcontent, #readText, .read-content, .novel-content, [itemprop=articleBody]",
    ) != null
    if (directoryTitle.containsMatchIn(heading) || directoryTitle.containsMatchIn(title) ||
        (linkedChapters >= 5 && !hasReadingContainer && !chapterHeading.containsMatchIn(heading))) {
        return WebNovelEvidence.Rejected(RecommendationRejection.Directory)
    }
    val article = ArticleExtractor.extract(page.copy(title = title), "")
        ?: return WebNovelEvidence.Rejected(RecommendationRejection.Unreadable)
    val paragraphs = article.chapters.flatMap { it.paragraphs }.filter { it.length >= 25 && !promotion.containsMatchIn(it) }
    val prose = paragraphs.sumOf { line -> line.count(Char::isLetterOrDigit) }
    val sentences = paragraphs.sumOf { line -> line.count { it in "。！？.!?" } }
    val chapter = chapterHeading.containsMatchIn(heading) || chapterHeading.containsMatchIn(title)
    if ((!publisherMarksNovel && !hasReadingContainer && !chapter) || prose < 90 || sentences < 4 ||
        paragraphs.sumOf(String::length) * 2 < article.characterCount || article.title.isBlank()) {
        return WebNovelEvidence.Rejected(RecommendationRejection.NoNovelEvidence)
    }
    val author = document.selectFirst("meta[name=author], meta[property=book:author], [itemprop=author] [itemprop=name], [itemprop=author]")
        ?.let { it.attr("content").ifBlank { it.text() } }?.trim()?.takeIf { it.length in 1..100 && !it.contains("://") }
    val mirrorKey = author?.let {
        // Matching the complete extracted prose also prevents merging individual chapters of one book.
        val text = listOf(article.title, it, article.chapters.flatMap { chapter -> chapter.paragraphs }.joinToString(""))
            .joinToString("\n") { field ->
                Normalizer.normalize(field, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(spaces, "")
            }
        "mirror:" + MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { byte -> "%02x".format(byte) }
    }
    val publisherTags = document.select("meta[property=article:tag], main a[rel=tag], article a[rel=tag]")
        .map { it.attr("content").ifBlank { it.text() } }
    val tags = NovelTags.evidence(article.title, article) +
        InterestProfile.clean(publisherTags).associateWith { TagEvidence.Official }
    return WebNovelEvidence.Verified(NovelCandidate(article.title, page.url, tags.keys.toList(),
        authorName = author, verification = RecommendationVerification.ReadableWeb, mirrorKey = mirrorKey, tagEvidence = tags))
}
