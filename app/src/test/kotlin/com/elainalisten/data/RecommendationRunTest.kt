package com.elainalisten.data

import com.elainalisten.article.PageSnapshot
import com.elainalisten.browser.RecommendationHttpError
import com.elainalisten.browser.WebNovelHit
import com.elainalisten.browser.verifyNovelPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationRunTest {
    private val interests = listOf(InterestTag("悬疑", 1.0))
    private val url = "https://fiction.test/chapter/1"
    private val directory = "https://fiction.test/catalog"
    private val story = """
        <article class="chapter-content"><h1>悬疑故事 第一章</h1>
        <p>她推开了那扇许久没有人打开的门。院子很暗，屋里却亮着一盏灯。她站在门槛外，屏住呼吸，仔细分辨脚步声。</p>
        <p>脚步停了下来。有人把钥匙轻轻放在桌上，压着嗓子问她什么时候回来的。她没有回答，伸手拿起了桌上的那封信。</p>
        <p>风吹动了窗帘，她顺着光看过去，只见对面房间的门半开着。那里有一双湿漉漉的鞋，鞋边的泥还是新鲜的。</p></article>
    """.trimIndent()

    @Test
    fun pixivForbiddenStillReturnsVerifiedOffsiteNovelAndExcludesDirectoryAndPixivLinks() = runBlocking {
        val engine = RecommendationRun(
            pixiv = RecommendationSource { _, lane ->
                lane.request(RequestKind.Query, "悬疑") { throw RecommendationHttpError(403) }
            },
            web = WebRecommendationSource(
                discover = { listOf(WebNovelHit("目录", directory, "悬疑小说"),
                    WebNovelHit("故事", "https://www.pixiv.net/novel/show.php?id=3", "悬疑"),
                    WebNovelHit("无关搜索标题", url, "搜索摘要的伪证据")) },
                verify = { address ->
                    val html = if (address == url) story else
                        "<main><h1>章节目录</h1><a href='/chapter/1'>第一章</a>$story</main>"
                    verifyNovelPage(PageSnapshot(address, "", html))
                },
            ),
        )
        val batches = mutableMapOf<Int, List<Recommendation>>()
        var report = RecommendationReport()
        engine.search(listOf(RecommendationBatch(1, web = "悬疑 小说", probes = 2)),
            ::rank, { index, rows -> batches[index] = rows }, { report = it })
        assertEquals(listOf(url), batches.getValue(1).map { it.url })
        assertTrue(report.notices.contains(RecommendationIssue(RecommendationOrigin.Pixiv, RecommendationNotice.SignIn)))
        val web = report.sources.getValue(RecommendationOrigin.Web)
        assertEquals(3, web.recalled)
        assertEquals(2, web.probed)
        assertEquals(1, web.verified)
        assertEquals(1, web.ranked)
        assertEquals(1, web.rejected[RecommendationRejection.ForeignSource])
        assertEquals(1, web.rejected[RecommendationRejection.Directory])
    }

    @Test
    fun slowSourceDoesNotBlockFastResultsAndCancellationKeepsPublishedBatch() = runBlocking {
        val arrived = CompletableDeferred<List<Recommendation>>()
        val cancelled = CompletableDeferred<Unit>()
        val engine = RecommendationRun(
            pixiv = RecommendationSource { _, _ -> try { awaitCancellation() } finally { cancelled.complete(Unit) } },
            web = RecommendationSource { _, lane -> lane.emit(listOf(candidate(1))) },
        )
        val job = launch {
            engine.search(listOf(RecommendationBatch(1)), ::rank,
                { _, rows -> if (rows.isNotEmpty()) arrived.complete(rows) }, {})
        }
        assertEquals(1, withTimeout(1_000) { arrived.await() }.size)
        assertFalse(cancelled.isCompleted)
        job.cancel()
        withTimeout(1_000) { job.join(); cancelled.await() }
    }

    @Test
    fun batchDeadlineRetainsFastResultsAndMarksOnlyUnfinishedSource() = runBlocking {
        var report = RecommendationReport()
        var results = emptyList<Recommendation>()
        RecommendationRun(
            pixiv = RecommendationSource { _, _ -> awaitCancellation() },
            web = RecommendationSource { _, lane -> lane.emit(listOf(candidate(1))) },
            batchTimeoutMs = 150,
        ).search(listOf(RecommendationBatch(1)), ::rank, { _, rows -> results = rows }, { report = it })
        assertEquals(listOf(candidate(1).url), results.map { it.url })
        assertTrue(report.notices.contains(RecommendationIssue(RecommendationOrigin.Pixiv, RecommendationNotice.Timeout)))
        assertFalse(report.notices.contains(RecommendationIssue(RecommendationOrigin.Web, RecommendationNotice.Timeout)))
    }

    @Test
    fun slowOffsiteProbeDoesNotHideAnotherSitesVerifiedResult() = runBlocking {
        val surfaced = CompletableDeferred<String>()
        val web = WebRecommendationSource(
            discover = { listOf(WebNovelHit("慢站", "https://slow.test/chapter", ""), WebNovelHit("小说", url, "")) },
            verify = { address ->
                if (address == url) verifyNovelPage(PageSnapshot(url, "", story)) else awaitCancellation()
            },
        )
        val job = launch {
            RecommendationRun(RecommendationSource { _, _ -> }, web).search(
                listOf(RecommendationBatch(1, web = "悬疑 小说", probes = 2)), ::rank,
                { _, rows -> rows.firstOrNull()?.let { surfaced.complete(it.url) } }, {},
            )
        }
        try {
            assertEquals(url, withTimeout(1_000) { surfaced.await() })
        } finally {
            job.cancel()
        }
    }

    @Test
    fun twelfthRequestReportsBudgetAndPixivCannotUseWebReservation() = runBlocking {
        var report = RecommendationReport()
        RecommendationRun(
            pixiv = RecommendationSource { _, lane ->
                repeat(9) { lane.request(if (it == 0) RequestKind.Metadata else RequestKind.Query, "pixiv-$it") { Unit } }
            },
            web = RecommendationSource { _, lane ->
                repeat(2) { lane.request(RequestKind.Query, "web-$it") { Unit } }
                repeat(3) { lane.request(RequestKind.Probe) { Unit } }
            },
        ).search(listOf(RecommendationBatch(1)), ::rank, { _, _ -> }, { report = it })
        assertEquals(12, report.budget.total)
        assertEquals(8, report.budget.queries)
        assertEquals(1, report.budget.metadata)
        assertEquals(3, report.budget.probes)
        assertTrue(report.notices.contains(RecommendationIssue(null, RecommendationNotice.Budget)))
    }

    @Test
    fun fourthBatchUsesEligibleUniqueResultsFromFirstThree() = runBlocking {
        for (count in listOf(9, 10)) {
            val opened = mutableListOf<Int>()
            RecommendationRun(
                pixiv = RecommendationSource { batch, lane ->
                    opened += batch.number
                    if (batch.number == 1) lane.emit((1..count).map(::candidate) + candidate(1) +
                        candidate(100).copy(tags = listOf("无关")))
                },
                web = RecommendationSource { _, _ -> },
            ).search((1..4).map(::RecommendationBatch), ::rank, { _, _ -> }, {})
            assertEquals(if (count == 9) listOf(1, 2, 3, 4) else listOf(1, 2, 3), opened)
        }
    }

    @Test
    fun explorationRequiresTheSamePairInTwoDifferentSavedWorks() {
        val interests = listOf(InterestTag("悬疑", 1.0), InterestTag("奇幻", .8), InterestTag("科幻", .5))
        val first = WorkTags("pixiv:1", "悬疑\n密林", "", authorId = "5")
        val second = WorkTags("pixiv:2", "悬疑\n密林", "", authorId = "6")
        val works = listOf(first, second, WorkTags("pixiv:3", "武侠", ""))
        val plan = RecommendationPlan.build(interests, works, listOf("5", "6"), emptySet(), emptyMap(), null)
        assertEquals(listOf("悬疑", "奇幻"), plan.first().pixiv.filterIsInstance<PixivLookup.Tag>().map { it.word })
        assertEquals("密林", (plan.last().pixiv.single() as PixivLookup.Tag).word)
        assertEquals(4, plan.last().number)
        val unsupported = RecommendationPlan.build(interests, listOf(first, first, WorkTags("pixiv:3", "武侠", "")),
            emptyList(), emptySet(), emptyMap(), null)
        assertEquals(3, unsupported.last().number)
        val blocked = RecommendationPlan.build(interests + InterestTag("密林", 0.0, blocked = true),
            works, emptyList(), emptySet(), emptyMap(), null)
        assertEquals(3, blocked.last().number)
    }

    @Test
    fun oneOrTwoSavedWorksUseOneTagAndOneOffsiteQuery() {
        val interests = listOf(InterestTag("悬疑", 1.0), InterestTag("奇幻", .8), InterestTag("科幻", .5))
        val works = listOf(WorkTags("pixiv:1", "悬疑\n奇幻", ""), WorkTags("pixiv:2", "悬疑\n奇幻", ""))
        for (count in 1..2) {
            val plan = RecommendationPlan.build(interests, works.take(count), listOf("5", "6"), emptySet(), emptyMap(), "1")
            assertEquals(1, plan.flatMap { it.pixiv }.filterIsInstance<PixivLookup.Tag>().size)
            assertEquals(1, plan.count { it.web != null })
            assertTrue(plan.none { it.number == 4 })
        }
    }

    @Test
    fun configuredBatchLimitCapsOnlyDisplayedResults() {
        val selection = RecommendationRank.select((1..4).map(::candidate), interests, emptySet(), emptySet(),
            emptySet(), 0, 1, limit = 2)
        assertEquals(2, selection.rows.size)
        assertEquals(2, selection.rejected.count { it.second == RecommendationRejection.BatchLimit })
    }

    @Test
    fun fourthBatchCountsEligibleWorksBeforeTheDisplayLimit() = runBlocking {
        val opened = mutableListOf<Int>()
        val engine = RecommendationRun(RecommendationSource { batch, lane ->
            opened += batch.number
            if (batch.number == 1) lane.emit((1..10).map(::candidate))
        }, RecommendationSource { _, _ -> })
        engine.search((1..4).map(::RecommendationBatch), { batch, candidates, excluded ->
            RecommendationRank.select(candidates, interests, emptySet(), emptySet(), excluded, 0, batch, limit = 2)
        }, { _, _ -> }, {})
        assertEquals(listOf(1, 2, 3), opened)
    }

    @Test
    fun authorsAreSelectedBySavedEvidenceAndVerifiedIds() {
        val works = (1..8).map { WorkTags("pixiv:$it", "", "", authorId = "$it") } +
            WorkTags("pixiv:9", "", "", authorId = "8") +
            WorkTags("pixiv:10", "", "", authorId = "author-name") +
            WorkTags("external", "", "", authorId = "9")
        assertEquals(listOf("8", "7", "1", "2", "3"), RecommendationPlan.authors(works, setOf("pixiv:7")))
    }

    private fun candidate(i: Int) = NovelCandidate("悬疑故事 $i", "https://fiction.test/story/$i", listOf("悬疑"),
        verification = RecommendationVerification.ReadableWeb)

    private suspend fun rank(batch: Int, candidates: List<NovelCandidate>, excluded: Set<String>) =
        RecommendationRank.select(candidates, interests, emptySet(), emptySet(), excluded, 0, batch)
}
