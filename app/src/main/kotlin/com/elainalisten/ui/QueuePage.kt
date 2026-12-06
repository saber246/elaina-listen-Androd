package com.elainalisten.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.data.Bookmark
import com.elainalisten.data.PixivCatalog
import com.elainalisten.playback.ReadingViewModel
import com.elainalisten.ui.theme.themeGold
import kotlinx.coroutines.launch

@Composable
internal fun QueuePage(
    reading: ReadingViewModel, @Suppress("UNUSED_PARAMETER") catalogs: Map<String, PixivCatalog>,
    onPlayer: () -> Unit, onFailure: () -> Unit,
    onDownload: (String) -> Unit,
) {
    val playback by reading.state.collectAsStateWithLifecycle()
    val entries by reading.queue.collectAsStateWithLifecycle()
    val progress by reading.workProgress.collectAsStateWithLifecycle()
    LaunchedEffect(entries.map { it.id }.toSet()) { reading.backfillLibraryCovers() }
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    var page by rememberSaveable { mutableIntStateOf(0) }
    val lastPage = (entries.size - 1).coerceAtLeast(0) / queuePageSize
    val pageIndex = page.coerceIn(0, lastPage)
    val shownEntries = entries.drop(pageIndex * queuePageSize).take(queuePageSize)
    var dragged by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    val edgeMargin = with(LocalDensity.current) { 80.dp.toPx() }

    fun rowAt(y: Float): String? = list.layoutInfo.visibleItemsInfo.firstOrNull {
        y >= it.offset && y < it.offset + it.size
    }?.key as? String

    LaunchedEffect(pageIndex) {
        page = pageIndex
        list.scrollToItem(0)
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
            modifier = Modifier.weight(1f).testTag("listening-queue").pointerInput(list, opening, edgeMargin) {
                var lastEdge = 0
                var edgeTarget: String? = null
                var movedAfterPageTurn = true

                fun edgeAt(y: Float): Int {
                    val margin = edgeMargin.coerceAtMost(size.height / 2f)
                    return when {
                        y < margin -> -1
                        y > size.height - margin -> 1
                        else -> 0
                    }
                }

                if (!opening) detectQueueDrag(
                    findRow = { y -> rowAt(y + list.layoutInfo.viewportStartOffset) },
                    onStart = { id, y ->
                        dragged = id
                        target = id
                        lastEdge = edgeAt(y)
                        edgeTarget = null
                        movedAfterPageTurn = true
                    },
                    onMove = move@{ position ->
                        if (position.x !in 0f..size.width.toFloat() || position.y !in 0f..size.height.toFloat()) {
                            lastEdge = 0
                            edgeTarget = null
                            target = null
                            return@move
                        }
                        movedAfterPageTurn = true
                        val edge = edgeAt(position.y)
                        val currentEntries = entries
                        val currentLastPage = (currentEntries.size - 1).coerceAtLeast(0) / queuePageSize
                        val currentPage = page.coerceIn(0, currentLastPage)
                        val nextPage = currentPage + edge
                        if (edge != lastEdge) {
                            lastEdge = edge
                            edgeTarget = null
                            if (edge != 0 && nextPage in 0..currentLastPage) {
                                val index = if (edge > 0) nextPage * queuePageSize
                                    else ((nextPage + 1) * queuePageSize - 1).coerceAtMost(currentEntries.lastIndex)
                                edgeTarget = currentEntries[index].id
                                target = edgeTarget
                                movedAfterPageTurn = false
                                page = nextPage
                                return@move
                            }
                        }
                        val first = currentPage * queuePageSize
                        val end = (first + queuePageSize).coerceAtMost(currentEntries.size)
                        target = edgeTarget ?: rowAt(position.y + list.layoutInfo.viewportStartOffset)
                            ?.takeIf { id -> currentEntries.subList(first, end).any { it.id == id } }
                    },
                    onEnd = { dropped ->
                        val from = dragged
                        val to = target
                        if (dropped && movedAfterPageTurn && from != null && to != null && from != to) {
                            reading.moveQueueEntry(from, to)
                        }
                        dragged = null
                        target = null
                    },
                )
            },
            state = list,
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
            items(shownEntries, key = { it.id }) { entry ->
                val active = entry.id == playback.queueEntryId
                val highlight = when {
                    entry.id == target && entry.id != dragged -> MaterialTheme.colorScheme.outline
                    active -> themeGold
                    else -> null
                }
                val cardModifier = Modifier.testTag("queue-" + entry.id)
                LibraryCard(
                    title = entry.title,
                    count = entry.characterCount?.toLong(),
                    coverUrl = entry.coverUrl,
                    coverAttemptedAt = entry.coverAttemptedAt,
                    onClick = { play(entry.id) },
                    modifier = if (highlight == null) cardModifier
                        else cardModifier.border(2.dp, highlight, CardDefaults.shape),
                    enabled = !opening,
                    savedSource = entry.sourceUrl,
                    status = listeningStatus(progress[Bookmark.workKey(entry.id, entry.sourceUrl)]),
                ) {
                    LibraryCardMenu("queue-actions-" + entry.id,
                        LibraryMenuAction(R.string.library_download_audio) { onDownload(entry.id) },
                        LibraryMenuAction(R.string.bookmarks_resume, enabled = !opening) { play(entry.id) },
                        LibraryMenuAction(R.string.queue_remove) { reading.removeQueueEntry(entry.id) },
                        label = R.string.queue_actions)
                }
            }
            if (entries.isNotEmpty()) item {
                PagePager(pageIndex, lastPage + 1) { page = it }
            }
        }
    }
}

private const val queuePageSize = 10

private suspend fun PointerInputScope.detectQueueDrag(
    findRow: (Float) -> String?,
    onStart: (String, Float) -> Unit,
    onMove: (Offset) -> Unit,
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
        var moved = false
        var dropped = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                if (pointer.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                pointer.consume()
                if (!pointer.pressed) {
                    dropped = moved && pointer.position.x in 0f..size.width.toFloat() &&
                        pointer.position.y in 0f..size.height.toFloat()
                    break
                }
                if (pointer.position != pointer.previousPosition) {
                    moved = true
                    onMove(pointer.position)
                }
            }
        } finally {
            onEnd(dropped)
        }
    }
}
