package com.elainalisten.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.PixivCatalog
import com.elainalisten.tts.AzureDownloads
import com.elainalisten.tts.DownloadEstimate
import com.elainalisten.tts.DownloadItem
import com.elainalisten.tts.Voice

@Composable
internal fun ArticleDownloadDialog(
    downloads: AzureDownloads,
    article: ReadableArticle,
    preferredVoice: Voice,
    length: Int,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
) {
    val context = LocalContext.current
    val items by downloads.items.collectAsStateWithLifecycle()
    val series by downloads.series.collectAsStateWithLifecycle()
    val busy = items.any(DownloadItem::downloading) || series?.running == true
    val estimate by produceState<DownloadEstimate?>(null, article, length) {
        value = downloads.estimate(article, length)
    }
    var voice by remember(article) { mutableStateOf(preferredVoice.takeUnless { it.isOffline } ?: Voice.AzureXiaoxiao) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.download_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(article.title, style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Voice.entries.filterNot(Voice::isOffline).forEach { option ->
                        FilterChip(selected = voice == option, onClick = { voice = option },
                            label = { Text(stringResource(option.label)) })
                    }
                }
                val result = estimate
                if (result == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    val duration = if (result.seconds >= 60) {
                        stringResource(R.string.download_minutes, (result.seconds + 59) / 60)
                    } else stringResource(R.string.download_seconds, result.seconds)
                    Text(stringResource(R.string.download_estimate, Formatter.formatShortFileSize(context, result.bytes),
                        duration, result.parts))
                    Text(stringResource(R.string.download_estimate_note), style = MaterialTheme.typography.bodySmall)
                }
                if (busy) Text(stringResource(R.string.download_busy))
            }
        },
        confirmButton = {
            Button(
                modifier = Modifier.testTag("confirm-article-download"),
                enabled = !busy && (estimate?.parts ?: 0) > 0,
                onClick = {
                    downloads.start(article, voice, length)
                    onStart()
                },
            ) { Text(stringResource(R.string.article_download)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } },
    )
}

@Composable
internal fun SeriesDownloadDialog(
    downloads: AzureDownloads, catalog: PixivCatalog, onDismiss: () -> Unit, onStart: (Voice) -> Unit,
) {
    val items by downloads.items.collectAsStateWithLifecycle()
    val series by downloads.series.collectAsStateWithLifecycle()
    val busy = items.any(DownloadItem::downloading) || series?.running == true
    var voice by remember(catalog.id) { mutableStateOf(Voice.AzureXiaoxiao) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_download_series)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(catalog.title, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.library_series_download_confirm, catalog.entries.distinctBy { it.id }.size))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Voice.entries.filterNot(Voice::isOffline).forEach { option ->
                        FilterChip(voice == option, { voice = option }, label = { Text(stringResource(option.label)) })
                    }
                }
                if (busy) Text(stringResource(R.string.download_busy))
            }
        },
        confirmButton = {
            Button(onClick = { onStart(voice) }, enabled = !busy && catalog.entries.isNotEmpty(),
                modifier = Modifier.testTag("confirm-series-download")) {
                Text(stringResource(R.string.library_download_series))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } },
    )
}

@Composable
internal fun DownloadsPage(
    downloads: AzureDownloads,
    onPlay: (String) -> Unit,
    onOriginal: (String) -> Unit,
) {
    val context = LocalContext.current
    val items by downloads.items.collectAsStateWithLifecycle()
    val storageError by downloads.storageError.collectAsStateWithLifecycle()
    val series by downloads.series.collectAsStateWithLifecycle()
    val busy = items.any(DownloadItem::downloading) || series?.running == true
    var deleting by remember { mutableStateOf<DownloadItem?>(null) }
    var confirmRetry by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.download_total_storage,
                    Formatter.formatShortFileSize(context, items.sumOf(DownloadItem::bytes))),
                    style = MaterialTheme.typography.titleMedium)
                if (items.isEmpty()) Text(stringResource(R.string.download_empty))
                if (storageError) Text(stringResource(R.string.download_storage_error),
                    color = MaterialTheme.colorScheme.error)
            }
        }
        series?.let { state ->
            item(key = "series-audio-progress") {
                OutlinedCard(Modifier.fillMaxWidth().testTag("series-audio-progress")) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(state.title, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.library_series_download_progress,
                            state.total, state.completed, state.skipped, state.failed.size))
                        state.current?.let { Text(stringResource(R.string.library_series_download_current, it.number, it.title)) }
                        if (state.running) {
                            val processed = state.completed + state.skipped + state.failed.size
                            LinearProgressIndicator(progress = { processed.toFloat() / state.total }, Modifier.fillMaxWidth())
                            TextButton(onClick = downloads::cancelSeries) { Text(stringResource(R.string.download_cancel)) }
                        } else if (state.failed.isNotEmpty()) {
                            Text(state.failed.joinToString("、") { it.title }, maxLines = 3)
                            Button(onClick = { confirmRetry = true }, enabled = !busy) {
                                Text(stringResource(R.string.library_series_download_retry))
                            }
                        }
                    }
                }
            }
        }
        items(items, key = DownloadItem::id) { item ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.download_item_voice_size, stringResource(item.voice.label),
                        Formatter.formatShortFileSize(context, item.bytes)))
                    val status = when {
                        item.complete -> R.string.download_complete
                        item.downloading -> R.string.download_active
                        item.failure != null -> R.string.download_failed
                        else -> R.string.download_paused
                    }
                    Text(stringResource(status, item.ready, item.total))
                    if (item.downloading) {
                        LinearProgressIndicator(progress = { item.ready.toFloat() / item.total }, Modifier.fillMaxWidth())
                    }
                    item.failure?.let { failure ->
                        val speech = failure.speech
                        val reason = when {
                            speech == null -> stringResource(R.string.download_storage_error)
                            speech.httpStatus != null -> stringResource(R.string.azure_test_http_error, speech.httpStatus)
                            else -> stringResource(speech.detail?.message ?: speech.reason.message)
                        }
                        Text(reason, color = MaterialTheme.colorScheme.error)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            item.complete -> Button(onClick = { onPlay(item.id) }) {
                                Text(stringResource(R.string.download_play))
                            }
                            item.downloading -> TextButton(onClick = { downloads.cancel(item.id) }, enabled = series?.running != true) {
                                Text(stringResource(R.string.download_cancel))
                            }
                            else -> Button(onClick = { downloads.resume(item.id) }, enabled = !busy) {
                                Text(stringResource(R.string.download_resume))
                            }
                        }
                        TextButton(onClick = { onOriginal(item.id) }) { Text(stringResource(R.string.read_original)) }
                        TextButton(onClick = { deleting = item }, enabled = !item.downloading) {
                            Text(stringResource(R.string.download_delete))
                        }
                    }
                }
            }
        }
    }
    if (confirmRetry) {
        AlertDialog(
            onDismissRequest = { confirmRetry = false },
            title = { Text(stringResource(R.string.library_series_download_retry)) },
            text = { Text(stringResource(R.string.library_series_download_confirm, series?.failed?.size ?: 0)) },
            confirmButton = {
                Button(onClick = { confirmRetry = false; downloads.retrySeries() }, enabled = !busy) {
                    Text(stringResource(R.string.library_series_download_retry))
                }
            },
            dismissButton = { TextButton(onClick = { confirmRetry = false }) { Text(stringResource(R.string.dismiss)) } },
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.download_delete)) },
            text = { Text(stringResource(R.string.download_delete_message, item.title)) },
            confirmButton = {
                TextButton(onClick = {
                    downloads.delete(item.id)
                    deleting = null
                }) {
                    Text(stringResource(R.string.download_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.dismiss)) } },
        )
    }
}
