package com.elainalisten.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.border
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import com.elainalisten.ui.theme.themeGold
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.article.PixivNovel
import com.elainalisten.data.Bookmark
import com.elainalisten.data.PixivCatalog
import com.elainalisten.playback.ReadingViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
internal fun QueuePage(
    reading: ReadingViewModel, catalogs: Map<String, PixivCatalog>, onPlayer: () -> Unit, onFailure: () -> Unit,
    onDownload: (String) -> Unit,
) {
    val playback by reading.state.collectAsStateWithLifecycle()
    val entries by reading.queue.collectAsStateWithLifecycle()
    val progress by reading.workProgress.collectAsStateWithLifecycle()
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
    val list = rememberLazyListState()
    var dragged by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    var pointerY by remember { mutableFloatStateOf(0f) }
    val margin = with(LocalDensity.current) { 80.dp.toPx() }

    fun updateTarget() {
        target = list.layoutInfo.visibleItemsInfo.filter { it.key is String }
            .minByOrNull { abs(it.offset + it.size / 2f - pointerY) }?.key as? String
    }

    LaunchedEffect(dragged) {
        if (dragged == null) return@LaunchedEffect
        while (true) {
            val info = list.layoutInfo
            val distance = when {
                pointerY < info.viewportStartOffset + margin -> pointerY - info.viewportStartOffset - margin
                pointerY > info.viewportEndOffset - margin -> pointerY - info.viewportEndOffset + margin
                else -> 0f
            }
            if (distance != 0f) {
                list.scrollBy((distance / 5f).coerceIn(-40f, 40f))
                updateTarget()
            }
            delay(16)
        }
    }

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
            modifier = Modifier.weight(1f).testTag("listening-queue").pointerInput(list, opening) {
                if (!opening) detectQueueDrag(
                    findRow = { y ->
                        val coordinate = y + list.layoutInfo.viewportStartOffset
                        list.layoutInfo.visibleItemsInfo.firstOrNull {
                            coordinate >= it.offset && coordinate < it.offset + it.size
                        }?.key as? String
                    },
                    onStart = { id, y ->
                        pointerY = y + list.layoutInfo.viewportStartOffset
                        dragged = id
                        target = dragged
                    },
                    onMove = { y ->
                        pointerY = y + list.layoutInfo.viewportStartOffset
                        updateTarget()
                    },
                    onEnd = { dropped ->
                        val from = dragged
                        val to = target
                        if (dropped && from != null && to != null && from != to) reading.moveQueueEntry(from, to)
                        dragged = null
                        target = null
                    },
                )
            },
            state = list,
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
            items(entries, key = { it.id }) { entry ->
                val seriesDetails = seriesSizes[PixivNovel.novelId(entry.sourceUrl)]
                    ?.let { stringResource(R.string.series_episode_count, it) }
                val active = entry.id == playback.queueEntryId
                val colors = MaterialTheme.colorScheme
                Card(onClick = { play(entry.id) }, enabled = !opening,
                    modifier = Modifier.fillMaxWidth().testTag("queue-" + entry.id),
                    colors = CardDefaults.cardColors(containerColor = when {
                        active -> colors.primaryContainer
                        entry.id == target -> colors.surfaceContainerHighest
                        else -> colors.surfaceContainer
                    })) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (active && playback.generating) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = themeGold, strokeWidth = 2.dp)
                        } else {
                            val playing = active && playback.playing
                            val scale = if (playing) {
                                val animation = rememberInfiniteTransition(label = "queue playback")
                                val pulse by animation.animateFloat(0.8f, 1f,
                                    infiniteRepeatable(tween(380), RepeatMode.Reverse), label = "waveform")
                                pulse
                            } else 1f
                            Icon(painterResource(if (active) R.drawable.ic_player else R.drawable.ic_drag), null,
                                Modifier.size(24.dp).graphicsLayer { scaleY = scale },
                                tint = if (active) themeGold else colors.onSurfaceVariant)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(entry.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(seriesDetails ?: listeningStatus(progress[Bookmark.workKey(entry.id, entry.sourceUrl)]),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        LibraryCardMenu("queue-actions-" + entry.id,
                            LibraryMenuAction(R.string.library_download_audio) { onDownload(entry.id) },
                            LibraryMenuAction(R.string.bookmarks_resume, enabled = !opening) { play(entry.id) },
                            LibraryMenuAction(R.string.queue_remove) { reading.removeQueueEntry(entry.id) },
                            label = R.string.queue_actions)
                        IconButton(onClick = { reading.removeQueueEntry(entry.id) }) {
                            Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.queue_remove_action))
                        }
                    }
                }
            }
        }
    }
}

private suspend fun PointerInputScope.detectQueueDrag(
    findRow: (Float) -> String?,
    onStart: (String, Float) -> Unit,
    onMove: (Float) -> Unit,
    onEnd: (Boolean) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val row = findRow(down.position.y) ?: return@awaitEachGesture
        val cancelledBeforeHold = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            var movedOrReleased = false
            while (!movedOrReleased) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pointer = event.changes.firstOrNull { it.id == down.id }
                movedOrReleased = pointer == null || !pointer.pressed || event.changes.count { it.pressed } != 1 ||
                    (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop
            }
            true
        }
        if (cancelledBeforeHold == true) return@awaitEachGesture

        // Once the hold succeeds, take moves before the LazyColumn can interpret them as scrolling.
        onStart(row, down.position.y)
        var dropped = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.changes.any { it.id != down.id && it.pressed }) break
                pointer.consume()
                if (!pointer.pressed) {
                    dropped = true
                    break
                }
                onMove(pointer.position.y)
            }
        } finally {
            onEnd(dropped)
        }
    }
}
