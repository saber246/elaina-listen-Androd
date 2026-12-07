package com.elainalisten.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.PixivCatalog
import com.elainalisten.data.WorkProgress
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
                    HelpButton(stringResource(R.string.download_estimate_note))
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
    catalogs: Map<String, PixivCatalog>,
    progress: Map<String, WorkProgress>,
    onPlay: (id: String, resume: Boolean) -> Unit,
    onOriginal: (String) -> Unit,
) {
    val context = LocalContext.current
    val items by downloads.items.collectAsStateWithLifecycle()
    val storageError by downloads.storageError.collectAsStateWithLifecycle()
    val series by downloads.series.collectAsStateWithLifecycle()
    val busy = items.any(DownloadItem::downloading) || series?.running == true
    var deleting by remember { mutableStateOf<DownloadItem?>(null) }
    var confirmRetry by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val catalogEpisodes = remember(catalogs) {
        catalogs.values.flatMap { catalog ->
            catalog.entries.map { it.id to PixivSeries(catalog.id, catalog.title, null, it.number) }
        }.toMap()
    }
    val memberships = remember(items, catalogEpisodes) {
        items.associate { item ->
            item.id to (catalogEpisodes[PixivNovel.novelId(item.sourceUrl)] ?: item.series)
        }
    }
    val groups = items.groupBy { memberships[it.id]?.id }
    val entries = remember(items, memberships) {
        val seenSeries = mutableSetOf<String>()
        items.filter { download -> memberships[download.id]?.let { seenSeries.add(it.id) } ?: true }
    }
    val lastPage = (entries.size - 1).coerceAtLeast(0) / downloadPageSize
    val pageIndex = page.coerceIn(0, lastPage)
    val shownEntries = entries.drop(pageIndex * downloadPageSize).take(downloadPageSize)
    LaunchedEffect(pageIndex) {
        page = pageIndex
        list.scrollToItem(0)
    }
    val downloadCard: @Composable (DownloadItem, PixivSeries?) -> Unit = { item, episode ->
        val resumeChapter = progress[item.workKey]?.takeIf {
            !it.completed && it.paragraph in 0 until item.paragraphCounts.getOrElse(it.chapter) { 0 } &&
                (it.chapter > 0 || it.paragraph > 0 || it.part > 0 || it.offsetMs > 0 || it.positionMs > 0)
        }?.chapter
        val primary = { if (item.complete) onPlay(item.id, resumeChapter != null) else onOriginal(item.id) }
        val details: @Composable () -> Unit = {
            DownloadDetails(item, busy, series?.running == true, resumeChapter,
                onPlay = primary, onRestart = { onPlay(item.id, false) }, onOriginal = { onOriginal(item.id) },
                onCancel = { downloads.cancel(item.id) }, onResume = { downloads.resume(item.id) },
                onDelete = { deleting = item })
        }
        val number = episode?.number
        val count = item.characterCount?.toLong()
        if (episode == null) {
            LibraryCard(item.title, count, null, null, primary, savedSource = item.sourceUrl,
                details = { Column(Modifier.padding(horizontal = 14.dp)) { details() } }, menu = {})
        } else {
            val title = if (number == null) item.title else stringResource(R.string.series_episode_title, number, item.title)
            LibraryEpisodeCard(title, count, primary, details = details, menu = {})
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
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
                Card(Modifier.fillMaxWidth().testTag("series-audio-progress"), colors = filledCardColors()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(state.title, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.library_series_download_progress,
                            state.total, state.completed, state.skipped, state.failed.size))
                        state.current?.let { Text(stringResource(R.string.library_series_download_current, it.number, it.title)) }
                        if (state.running) {
                            val processed = state.completed + state.skipped + state.failed.size
                            LinearProgressIndicator(progress = { processed.toFloat() / state.total }, Modifier.fillMaxWidth().height(2.dp), drawStopIndicator = {})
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
        for (download in shownEntries) {
            val episode = memberships[download.id]
            if (episode == null) {
                item(key = download.id) { downloadCard(download, null) }
                continue
            }
            val chapters = groups[episode.id].orEmpty()
                .sortedBy { memberships[it.id]?.number ?: Int.MAX_VALUE }
            val open = episode.id in expanded
            item(key = "download-series-${episode.id}") {
                val cover = chapters.firstOrNull { it.sourceUrl != null }
                val works = chapters.distinctBy { PixivNovel.novelId(it.sourceUrl) ?: it.id }
                LibraryCard(episode.title, works.sumOf { it.characterCount?.toLong() ?: 0L }, null, null,
                    onClick = {
                        expanded = ArrayList(if (open) expanded - episode.id else expanded + episode.id)
                    }, savedSource = cover?.sourceUrl,
                    seriesDetails = stringResource(R.string.series_saved_episode_count, works.size),
                    status = stringResource(R.string.download_series_complete, chapters.count(DownloadItem::complete), chapters.size),
                    menu = {})
            }
            if (open) {
                items(chapters, key = DownloadItem::id) { downloadCard(it, memberships[it.id]) }
            }
        }
        if (entries.isNotEmpty()) item {
            PagePager(pageIndex, lastPage + 1) { page = it }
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
        ConfirmRemoval(R.string.download_delete, stringResource(R.string.download_delete_message, item.title),
            onDismiss = { deleting = null }) {
            downloads.delete(item.id)
            deleting = null
        }
    }
}

private const val downloadPageSize = 10

@Composable
private fun DownloadDetails(
    item: DownloadItem, busy: Boolean, seriesRunning: Boolean, resumeChapter: Int?,
    onPlay: () -> Unit, onRestart: () -> Unit, onOriginal: () -> Unit,
    onCancel: () -> Unit, onResume: () -> Unit, onDelete: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.padding(top = 6.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
            LinearProgressIndicator(progress = { item.ready.toFloat() / item.total.coerceAtLeast(1) },
                Modifier.fillMaxWidth().height(2.dp), drawStopIndicator = {})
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
                item.complete -> Button(onClick = onPlay, modifier = Modifier.testTag("download-play-${item.id}")) {
                    Text(if (resumeChapter == null) stringResource(R.string.download_play)
                        else stringResource(R.string.download_play_continue, resumeChapter + 1))
                }
                item.downloading -> TextButton(onClick = onCancel, enabled = !seriesRunning) {
                    Text(stringResource(R.string.download_cancel))
                }
                else -> Button(onClick = onResume, enabled = !busy) {
                    Text(stringResource(R.string.download_resume))
                }
            }
            if (item.complete && resumeChapter != null) {
                TextButton(onClick = onRestart) { Text(stringResource(R.string.download_play_restart)) }
            }
            TextButton(onClick = onOriginal) { Text(stringResource(R.string.read_original)) }
            TextButton(onClick = onDelete, enabled = !item.downloading) {
                Text(stringResource(R.string.download_delete))
            }
        }
    }
}
