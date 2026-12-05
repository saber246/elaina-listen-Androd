package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.Recommendation
import com.elainalisten.data.RecommendationNotice
import com.elainalisten.data.RecommendationOrigin
import com.elainalisten.data.RecommendationRejection
import com.elainalisten.data.RecommendationReport
import com.elainalisten.data.RecommendationVerification
import com.elainalisten.data.TagEvidence
import com.elainalisten.data.RecommendationFeedback
import com.elainalisten.data.unpackTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class RecommendationViewState {
    var running by mutableStateOf(false)
    var batches by mutableStateOf(emptyMap<Int, List<Recommendation>>())
    var notices by mutableStateOf(emptySet<RecommendationNotice>())
    var report by mutableStateOf(RecommendationReport())
    var hidden by mutableStateOf(emptySet<String>())
}

@Composable
internal fun RecommendationsPage(
    hasBookmarks: Boolean,
    blocked: Set<String>,
    onInterests: () -> Unit,
    onOpen: (String) -> Unit,
    onFeedback: suspend (String, RecommendationFeedback) -> Boolean = { _, _ -> false },
    onBlock: suspend (String) -> Unit = {},
    excluded: Set<String> = emptySet(),
    state: RecommendationViewState = remember { RecommendationViewState() },
    pendingPixivTags: Int = 0,
    backfill: suspend ((RecommendationNotice) -> Unit) -> Unit = {},
    search: suspend ((Int, List<Recommendation>) -> Unit, (RecommendationReport) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var pending by remember { mutableStateOf(emptySet<String>()) }
    var blockChoices by remember { mutableStateOf(emptyList<String>()) }
    var backfillJob by remember { mutableStateOf<Job?>(null) }
    var backfilling by remember { mutableStateOf(false) }
    var backfillNotice by remember { mutableStateOf<RecommendationNotice?>(null) }

    fun respond(result: Recommendation, feedback: RecommendationFeedback) {
        if (result.workKey in pending) return
        pending = pending + result.workKey
        scope.launch {
            try {
                if (onFeedback(result.workKey, feedback)) state.hidden = state.hidden + result.workKey
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.notices = state.notices + RecommendationNotice.Incomplete
            } finally {
                pending = pending - result.workKey
            }
        }
    }

    if (blockChoices.isNotEmpty()) {
        AlertDialog(onDismissRequest = { blockChoices = emptyList() },
            title = { Text(stringResource(R.string.interest_block)) },
            text = {
                FlowRow(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                    blockChoices.forEach { tag ->
                        TextButton(onClick = {
                            blockChoices = emptyList()
                            scope.launch {
                                try { onBlock(tag) } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    state.notices = state.notices + RecommendationNotice.Incomplete
                                }
                            }
                        }) { Text(tag) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { blockChoices = emptyList() }) { Text(stringResource(R.string.dismiss)) } })
    }

    fun start() {
        if (!hasBookmarks || state.running || backfilling) return
        state.running = true
        state.batches = emptyMap()
        state.notices = emptySet()
        state.report = RecommendationReport()
        state.hidden = emptySet()
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                search({ index, rows -> state.batches = state.batches + (index to rows) }, { state.report = it })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.notices = state.notices + RecommendationNotice.Incomplete
            } finally {
                state.running = false
            }
        }
    }
    fun startBackfill() {
        if (backfilling || state.running || pendingPixivTags == 0) return
        backfilling = true
        backfillNotice = null
        backfillJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                backfill { backfillNotice = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                backfillNotice = RecommendationNotice.Incomplete
            } finally {
                backfilling = false
            }
        }
    }

    val headings = listOf(R.string.recommend_batch_related, R.string.recommend_batch_topics,
        R.string.recommend_batch_connections, R.string.recommend_batch_explore)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FlowRow {
                Button(onClick = ::start, enabled = hasBookmarks && !state.running && !backfilling) {
                    Text(stringResource(R.string.recommend_search))
                }
                TextButton(onClick = onInterests) { Text(stringResource(R.string.interest_title)) }
                if (state.running) TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.recommend_cancel)) }
            }
            if (!hasBookmarks) Text(stringResource(R.string.recommend_empty_library))
            else if (state.running) Text(stringResource(R.string.recommend_running, state.report.batch))
            Text(stringResource(R.string.recommend_privacy), style = MaterialTheme.typography.bodySmall)
            state.notices.forEach { Text(stringResource(it.message())) }
            state.report.notices.forEach { issue ->
                val message = stringResource(issue.notice.message())
                val origin = issue.origin
                Text(if (origin == null || issue.notice == RecommendationNotice.SignIn) message
                    else stringResource(R.string.recommend_source_notice, stringResource(origin.label()), message))
            }
            if (state.report.sources.isNotEmpty()) RecommendationDiagnostics(state.report)
        }
        if (pendingPixivTags > 0 || backfilling || backfillNotice != null) item(key = "pixiv-tags") {
            Text(stringResource(if (backfilling) R.string.pixiv_tags_backfilling else R.string.pixiv_tags_pending,
                pendingPixivTags))
            Text(stringResource(R.string.pixiv_tags_privacy), style = MaterialTheme.typography.bodySmall)
            backfillNotice?.let { notice ->
                Text(stringResource(when (notice) {
                    RecommendationNotice.SignIn -> R.string.pixiv_tags_sign_in
                    RecommendationNotice.Limited -> R.string.pixiv_tags_limited
                    RecommendationNotice.Timeout -> R.string.recommend_timeout
                    else -> R.string.pixiv_tags_incomplete
                }))
            }
            if (backfilling) {
                TextButton(onClick = { backfillJob?.cancel() }) { Text(stringResource(R.string.pixiv_tags_pause)) }
            } else if (pendingPixivTags > 0) {
                TextButton(onClick = ::startBackfill, enabled = !state.running) {
                    Text(stringResource(R.string.pixiv_tags_backfill))
                }
            }
        }
        state.batches.toSortedMap().forEach { (index, results) ->
            val visible = results.filter { row ->
                row.workKey !in state.hidden && row.workKey !in excluded && row.tags.unpackTags().none { it in blocked }
            }
            item(key = "batch-$index") {
                Text(stringResource(headings[index - 1]), style = MaterialTheme.typography.titleMedium)
            }
            items(visible, key = Recommendation::workKey) { result ->
                OutlinedCard(onClick = { onOpen(result.url) }) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(result.title, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(when {
                            result.score >= 75 -> R.string.recommend_fit_high
                            result.score >= 50 -> R.string.recommend_fit_medium
                            else -> R.string.recommend_fit_low
                        }))
                        val tags = result.matches.unpackTags().take(3).joinToString("、")
                        if (tags.isNotBlank()) Text(stringResource(R.string.recommend_tags, tags))
                        val evidence = result.tagProvenance.unpackTags().mapNotNull { entry ->
                            val source = TagEvidence.entries.firstOrNull { it.name == entry.substringBefore('\t') }
                            val label = when (source) {
                                TagEvidence.Manual -> R.string.recommend_tag_manual
                                TagEvidence.Official -> R.string.recommend_tag_official
                                TagEvidence.Body -> R.string.recommend_tag_body
                                TagEvidence.Title -> R.string.recommend_tag_title
                                null -> return@mapNotNull null
                            }
                            stringResource(R.string.recommend_tag_evidence, entry.substringAfter('\t'), stringResource(label))
                        }.joinToString("、")
                        if (evidence.isNotBlank()) Text(evidence, style = MaterialTheme.typography.bodySmall)
                        if (result.sameAuthor) Text(stringResource(R.string.recommend_same_author))
                        if (result.sameSeries) Text(stringResource(R.string.recommend_same_series))
                        Text(stringResource(R.string.recommend_source, result.source))
                        if (result.verification == RecommendationVerification.ReadableWeb.name) {
                            Text(stringResource(R.string.recommend_verified))
                        }
                        FlowRow {
                            TextButton(enabled = result.workKey !in pending,
                                onClick = { respond(result, RecommendationFeedback.Want) }) {
                                Text(stringResource(R.string.recommend_want))
                            }
                            TextButton(enabled = result.workKey !in pending,
                                onClick = { respond(result, RecommendationFeedback.Dismiss) }) {
                                Text(stringResource(R.string.recommend_dismiss))
                            }
                            val labels = result.tags.unpackTags()
                            TextButton(onClick = { blockChoices = labels }, enabled = labels.isNotEmpty()) {
                                Text(stringResource(R.string.interest_block))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun RecommendationOrigin.label(): Int = when (this) {
    RecommendationOrigin.Pixiv -> R.string.recommend_origin_pixiv
    RecommendationOrigin.Web -> R.string.recommend_origin_web
}

private fun RecommendationNotice.message(): Int = when (this) {
    RecommendationNotice.SignIn -> R.string.recommend_sign_in
    RecommendationNotice.Limited -> R.string.recommend_limited
    RecommendationNotice.Incomplete -> R.string.recommend_incomplete
    RecommendationNotice.Timeout -> R.string.recommend_timeout
    RecommendationNotice.VerificationFailed -> R.string.recommend_verification_failed
    RecommendationNotice.Budget -> R.string.recommend_budget_reached
    RecommendationNotice.NoResults -> R.string.recommend_no_results
}

@Composable
private fun RecommendationDiagnostics(report: RecommendationReport) {
    var expanded by remember { mutableStateOf(false) }
    Text(stringResource(R.string.recommend_budget, report.budget.total, report.budget.queries,
        report.budget.metadata, report.budget.probes), style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.recommend_hide_details else R.string.recommend_show_details))
    }
    if (expanded) {
        report.sources.forEach { (origin, source) ->
            Text(stringResource(R.string.recommend_source_counts, stringResource(origin.label()), source.recalled,
                source.probed, source.verified, source.ranked))
            source.queryHits.forEach { (query, count) ->
                Text(stringResource(R.string.recommend_query_hits, query, count))
            }
            source.rejected.toSortedMap().forEach { (reason, count) ->
                val label = stringResource(when (reason) {
                    RecommendationRejection.ForeignSource -> R.string.recommend_reject_source
                    RecommendationRejection.Duplicate -> R.string.recommend_reject_duplicate
                    RecommendationRejection.Directory -> R.string.recommend_reject_directory
                    RecommendationRejection.Unreadable -> R.string.recommend_reject_unreadable
                    RecommendationRejection.NoNovelEvidence -> R.string.recommend_reject_evidence
                    RecommendationRejection.Excluded -> R.string.recommend_reject_excluded
                    RecommendationRejection.Blocked -> R.string.recommend_reject_blocked
                    RecommendationRejection.BelowThreshold -> R.string.recommend_reject_score
                    RecommendationRejection.BatchLimit -> R.string.recommend_reject_capacity
                })
                Text(stringResource(R.string.recommend_reject_count, label, count))
            }
        }
    }
}
