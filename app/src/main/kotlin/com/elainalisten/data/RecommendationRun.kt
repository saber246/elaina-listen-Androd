package com.elainalisten.data

import com.elainalisten.browser.RecommendationHttpError
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal enum class RecommendationOrigin { Pixiv, Web }
internal enum class RecommendationNotice { SignIn, Limited, Incomplete, Timeout, VerificationFailed, Budget, NoResults }
internal enum class RequestKind { Query, Metadata, Probe }
internal enum class RecommendationRejection {
    ForeignSource, Duplicate, Directory, Unreadable, NoNovelEvidence, InvalidMetadata, Excluded, Blocked, BelowThreshold, BatchLimit,
}
internal data class RecommendationIssue(val origin: RecommendationOrigin?, val notice: RecommendationNotice)
internal data class RecommendationBudget(val queries: Int = 0, val metadata: Int = 0, val probes: Int = 0) {
    val total: Int get() = queries + metadata + probes
}
internal data class RecommendationSourceReport(
    val recalled: Int = 0,
    val probed: Int = 0,
    val verified: Int = 0,
    val ranked: Int = 0,
    val rejected: Map<RecommendationRejection, Int> = emptyMap(),
    val queryHits: Map<String, Int> = emptyMap(),
)
internal data class RecommendationReport(
    val budget: RecommendationBudget = RecommendationBudget(),
    val sources: Map<RecommendationOrigin, RecommendationSourceReport> = emptyMap(),
    val notices: Set<RecommendationIssue> = emptySet(),
    val batch: Int = 1,
)
internal fun interface RecommendationSource {
    suspend fun search(batch: RecommendationBatch, lane: SourceRun)
}

internal class SourceRun(
    private val origin: RecommendationOrigin,
    private val ledger: RecommendationLedger,
    private val accept: suspend (List<NovelCandidate>) -> Unit,
) {
    suspend fun emit(candidates: List<NovelCandidate>) {
        if (candidates.isNotEmpty()) accept(candidates)
    }

    fun found(count: Int, term: String? = null) = ledger.update(origin) {
        it.copy(recalled = it.recalled + count,
            queryHits = if (term == null) it.queryHits else it.queryHits + (term to count))
    }

    fun verified() = ledger.update(origin) { it.copy(verified = it.verified + 1) }

    fun reject(reason: RecommendationRejection, count: Int = 1) {
        if (count <= 0) return
        ledger.update(origin) { it.copy(rejected = it.rejected.increment(reason, count)) }
        if (reason in setOf(RecommendationRejection.Directory, RecommendationRejection.Unreadable,
                RecommendationRejection.NoNovelEvidence)) {
            ledger.notice(origin, RecommendationNotice.VerificationFailed)
        }
    }

    fun notice(notice: RecommendationNotice) = ledger.notice(origin, notice)

    suspend fun <T : Any> request(kind: RequestKind, term: String? = null, block: suspend () -> T?): T? {
        if (!ledger.start(origin, kind)) return null
        if (kind == RequestKind.Query && term != null) found(0, term)
        return try {
            block().also { if (it == null) notice(RecommendationNotice.Incomplete) }
        } catch (failure: RecommendationHttpError) {
            val stop = failure.sourceNotice(origin)
            if (stop != null) throw failure
            notice(RecommendationNotice.Incomplete)
            null
        } catch (_: SocketTimeoutException) {
            notice(RecommendationNotice.Timeout)
            null
        } catch (_: IOException) {
            notice(RecommendationNotice.Incomplete)
            null
        }
    }
}

internal fun RecommendationHttpError.sourceNotice(origin: RecommendationOrigin): RecommendationNotice? = when {
    origin == RecommendationOrigin.Pixiv && status in setOf(401, 403) -> RecommendationNotice.SignIn
    status in setOf(202, 429, 503) -> RecommendationNotice.Limited
    else -> null
}

private fun Map<RecommendationRejection, Int>.increment(reason: RecommendationRejection, count: Int = 1) =
    this + (reason to (getOrDefault(reason, 0) + count))

internal class RecommendationLedger(private val onUpdate: (RecommendationReport) -> Unit) {
    private var budget = RecommendationBudget()
    private val sources = RecommendationOrigin.entries.associateWith { RecommendationSourceReport() }.toMutableMap()
    private val assessments = mutableMapOf<Int, RecommendationSelection>()
    private val notices = mutableSetOf<RecommendationIssue>()
    private var batch = 1

    @Synchronized fun begin(number: Int) {
        batch = number
        publish()
    }

    @Synchronized fun notice(origin: RecommendationOrigin?, notice: RecommendationNotice) {
        if (notices.add(RecommendationIssue(origin, notice))) publish()
    }

    @Synchronized fun update(origin: RecommendationOrigin, change: (RecommendationSourceReport) -> RecommendationSourceReport) {
        sources[origin] = change(sources.getValue(origin))
        publish()
    }

    @Synchronized fun start(origin: RecommendationOrigin, kind: RequestKind): Boolean {
        require(if (origin == RecommendationOrigin.Pixiv) kind != RequestKind.Probe else kind != RequestKind.Metadata)
        if (budget.total >= 12) return false
        val requests = counts.getValue(origin)
        val limit = when (origin) {
            RecommendationOrigin.Pixiv -> 7
            RecommendationOrigin.Web -> if (kind == RequestKind.Query) 2 else 3
        }
        val used = if (origin == RecommendationOrigin.Pixiv) requests.values.sum() else requests.getOrDefault(kind, 0)
        if (used >= limit || (origin == RecommendationOrigin.Pixiv && kind == RequestKind.Metadata &&
                requests.getOrDefault(kind, 0) >= 1)) {
            notice(origin, RecommendationNotice.Budget)
            return false
        }
        requests[kind] = requests.getOrDefault(kind, 0) + 1
        budget = when (kind) {
            RequestKind.Query -> budget.copy(queries = budget.queries + 1)
            RequestKind.Metadata -> budget.copy(metadata = budget.metadata + 1)
            RequestKind.Probe -> budget.copy(probes = budget.probes + 1)
        }
        if (budget.total == 12) notices += RecommendationIssue(null, RecommendationNotice.Budget)
        if (kind == RequestKind.Probe) {
            update(origin) { it.copy(probed = it.probed + 1) }
        } else {
            publish()
        }
        return true
    }

    private val counts = RecommendationOrigin.entries.associateWith { mutableMapOf<RequestKind, Int>() }

    @Synchronized fun assess(batch: Int, selection: RecommendationSelection) {
        assessments[batch] = selection
        publish()
    }

    @Synchronized fun complete(empty: Boolean) {
        if (empty && notices.isEmpty()) notice(null, RecommendationNotice.NoResults)
    }

    private fun publish() {
        val stats = sources.mapValues { (origin, source) ->
            var rejected = source.rejected
            var ranked = 0
            for (selection in assessments.values) {
                ranked += selection.ranked.count { it.origin == origin }
                for ((candidate, reason) in selection.rejected) {
                    if (candidate.origin == origin) rejected = rejected.increment(reason)
                }
            }
            source.copy(ranked = ranked, rejected = rejected)
        }
        onUpdate(RecommendationReport(budget, stats, notices.toSet(), batch))
    }
}

internal class RecommendationRun(
    private val pixiv: RecommendationSource,
    private val web: RecommendationSource,
    private val batchTimeoutMs: Long = 15_000,
) {
    suspend fun search(
        plans: List<RecommendationBatch>,
        select: suspend (Int, List<NovelCandidate>, Set<String>) -> RecommendationSelection,
        onBatch: (Int, List<Recommendation>) -> Unit,
        onUpdate: (RecommendationReport) -> Unit,
        keep: suspend (List<Recommendation>) -> List<Recommendation> = { it },
    ) {
        val ledger = RecommendationLedger(onUpdate)
        val stopped = ConcurrentHashMap.newKeySet<RecommendationOrigin>()
        val previous = mutableListOf<Recommendation>()
        val eligible = mutableListOf<Recommendation>()
        for (plan in plans) {
            // Recheck current filters before deciding whether to explore.
            if (plan.number == 4 && keep(eligible).distinctBy { it.mirrorKey ?: it.workKey }.size >= 10) break
            ledger.begin(plan.number)
            val candidates = plan.cached.toMutableList()
            val expected = mapOf(RecommendationOrigin.Pixiv to pixiv, RecommendationOrigin.Web to web)
                .filterKeys { it !in stopped }
            val finished = ConcurrentHashMap.newKeySet<RecommendationOrigin>()
            val lock = Mutex()
            var rows = emptyList<Recommendation>()
            var passed = emptyList<Recommendation>()
            val excluded = previous.flatMap { listOfNotNull(it.workKey, it.mirrorKey) }.toSet()
            suspend fun assess() {
                val selection = select(plan.number, candidates, excluded)
                rows = selection.rows
                passed = selection.eligible
                ledger.assess(plan.number, selection)
                onBatch(plan.number, rows)
            }
            val completed = withTimeoutOrNull(batchTimeoutMs) {
                coroutineScope {
                    if (candidates.isNotEmpty()) {
                        val cached = SourceRun(RecommendationOrigin.Pixiv, ledger) {}
                        cached.found(candidates.size)
                        assess()
                    }
                    expected.forEach { (origin, source) ->
                        launch {
                            val lane = SourceRun(origin, ledger) { additions ->
                                lock.withLock {
                                    candidates += additions
                                    assess()
                                }
                            }
                            try {
                                source.search(plan, lane)
                            } catch (failure: RecommendationHttpError) {
                                val notice = failure.sourceNotice(origin) ?: RecommendationNotice.Incomplete
                                ledger.notice(origin, notice)
                                if (notice == RecommendationNotice.SignIn || notice == RecommendationNotice.Limited) stopped += origin
                            } catch (_: SocketTimeoutException) {
                                ledger.notice(origin, RecommendationNotice.Timeout)
                            } catch (_: IOException) {
                                ledger.notice(origin, RecommendationNotice.Incomplete)
                            }
                            finished += origin
                        }
                    }
                }
                true
            }
            if (completed == null) (expected.keys - finished).forEach { ledger.notice(it, RecommendationNotice.Timeout) }
            onBatch(plan.number, rows)
            previous += rows
            eligible += passed
        }
        ledger.complete(keep(previous).isEmpty())
    }
}
