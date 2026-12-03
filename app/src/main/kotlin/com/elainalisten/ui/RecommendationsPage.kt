package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.elainalisten.data.unpackTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun RecommendationsPage(
    hasBookmarks: Boolean,
    blocked: Set<String>,
    onInterests: () -> Unit,
    onOpen: (String) -> Unit,
    search: suspend ((Int, List<Recommendation>) -> Unit, (RecommendationNotice) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var running by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var batches by remember { mutableStateOf(emptyMap<Int, List<Recommendation>>()) }
    var notices by remember { mutableStateOf(emptySet<RecommendationNotice>()) }

    fun start() {
        if (!hasBookmarks || running) return
        running = true
        searched = true
        batches = emptyMap()
        notices = emptySet()
        job = scope.launch {
            try {
                search({ index, rows -> batches = batches + (index to rows) }, { notices = notices + it })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notices = notices + RecommendationNotice.Incomplete
            } finally {
                running = false
            }
        }
    }
    LaunchedEffect(hasBookmarks) { if (!searched && !running) start() }

    val headings = listOf(R.string.recommend_batch_related, R.string.recommend_batch_topics,
        R.string.recommend_batch_connections, R.string.recommend_batch_explore)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            FlowRow {
                Button(onClick = ::start, enabled = hasBookmarks && !running) { Text(stringResource(R.string.recommend_search)) }
                TextButton(onClick = onInterests) { Text(stringResource(R.string.interest_title)) }
                if (running) TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.recommend_cancel)) }
            }
            if (!hasBookmarks) Text(stringResource(R.string.recommend_empty_library))
            else if (running) Text(stringResource(R.string.recommend_running, (batches.size + 1).coerceAtMost(4)))
            Text(stringResource(R.string.recommend_privacy), style = MaterialTheme.typography.bodySmall)
            notices.forEach {
                Text(stringResource(when (it) {
                    RecommendationNotice.SignIn -> R.string.recommend_sign_in
                    RecommendationNotice.Limited -> R.string.recommend_limited
                    RecommendationNotice.Incomplete -> R.string.recommend_incomplete
                }))
            }
        }
        batches.toSortedMap().forEach { (index, results) ->
            val visible = results.filter { row -> row.tags.unpackTags().none { it in blocked } }
            item(key = "batch-$index") {
                Text(stringResource(headings[index - 1]), style = MaterialTheme.typography.titleMedium)
                if (visible.isEmpty()) Text(stringResource(R.string.recommend_no_results))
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
                        Text(stringResource(R.string.recommend_tags, tags.ifBlank { stringResource(R.string.recommend_no_match) }))
                        Text(stringResource(if (result.sameAuthor) R.string.recommend_same_author else R.string.recommend_other_author))
                        if (result.sameSeries) Text(stringResource(R.string.recommend_same_series))
                        Text(stringResource(R.string.recommend_source, result.source))
                    }
                }
            }
        }
    }
}
