package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.WebAddress
import com.elainalisten.data.PixivCatalog
import com.elainalisten.playback.ReadingViewModel
import kotlinx.coroutines.launch

@Composable
internal fun QueuePage(
    reading: ReadingViewModel, catalogs: Map<String, PixivCatalog>, onPlayer: () -> Unit, onFailure: () -> Unit,
) {
    val entries by reading.queue.collectAsStateWithLifecycle()
    LaunchedEffect(entries.map { it.id }.toSet()) { reading.backfillLibraryCovers() }
    val seriesSizes = remember(catalogs) {
        buildMap {
            for (catalog in catalogs.values) {
                for (episode in catalog.entries) put(episode.id, catalog.entries.size)
            }
        }
    }
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }

    fun play(id: String?) {
        if (opening) return
        opening = true
        reading.playQueued(id) { success ->
            scope.launch {
                opening = false
                if (success) onPlayer() else onFailure()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (opening) {
            Text(stringResource(R.string.queue_opening), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (entries.isEmpty()) {
                item { Text(stringResource(R.string.queue_empty), style = MaterialTheme.typography.bodyLarge) }
            } else {
                item {
                    val unknown = entries.count { it.characterCount == null }
                    val total = characterCountLabel(entries.sumOf { it.characterCount?.toLong() ?: 0L })
                    val summary = if (unknown == 0) stringResource(R.string.queue_character_summary, entries.size, total)
                        else stringResource(R.string.queue_character_partial, entries.size, total, unknown)
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (entries.any { !it.completed }) {
                item {
                    Button(onClick = { play(null) }, enabled = !opening, modifier = Modifier.testTag("resume-queue")) {
                        Text(stringResource(R.string.queue_resume))
                    }
                }
            }
            itemsIndexed(entries, key = { _, item -> item.id }) { index, entry ->
                val seriesDetails = seriesSizes[PixivNovel.novelId(entry.sourceUrl)]
                    ?.let { stringResource(R.string.series_episode_count, it) }
                LibraryCard(entry.title, entry.characterCount?.toLong(), entry.coverUrl, entry.coverAttemptedAt,
                    onClick = { play(entry.id) }, modifier = Modifier.testTag("queue-${entry.id}"), enabled = !opening,
                    seriesDetails = seriesDetails, savedSource = entry.sourceUrl) {
                    LibraryCardMenu("queue-actions-${entry.id}",
                        LibraryMenuAction(R.string.bookmarks_resume, enabled = !opening) { play(entry.id) },
                        LibraryMenuAction(R.string.queue_move_up, enabled = index > 0) { reading.moveQueueEntry(entry.id, -1) },
                        LibraryMenuAction(R.string.queue_move_down, enabled = index < entries.lastIndex) { reading.moveQueueEntry(entry.id, 1) },
                        LibraryMenuAction(R.string.queue_remove) { reading.removeQueueEntry(entry.id) },
                        LibraryMenuAction(R.string.cover_refresh, enabled = entry.sourceUrl?.let(WebAddress::isAllowed) == true) {
                            entry.sourceUrl?.let(reading::refreshLibraryCover)
                        }, label = R.string.queue_actions)
                }
            }
        }
    }
}
