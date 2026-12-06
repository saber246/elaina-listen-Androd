package com.elainalisten.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.data.Bookmark
import com.elainalisten.data.PixivCatalog
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivEntry
import com.elainalisten.data.WorkProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.elainalisten.playback.ReadingViewModel

@Composable
internal fun BookmarksPage(
    reading: ReadingViewModel,
    catalogs: Map<String, PixivCatalog>,
    queuedWorks: Set<String>,
    likedWorks: Set<String>,
    onOpenPlayer: () -> Unit,
    onShowFailures: (String) -> Unit,
    onAddQueue: (Bookmark) -> Unit,
    onEditTags: (Bookmark) -> Unit,
    onSetLiked: (Bookmark, Boolean) -> Unit,
    onDownload: (Bookmark) -> Unit,
    onQueueSeries: (PixivCatalog) -> Unit,
    onLikeSeries: (PixivCatalog) -> Unit,
    onDownloadSeries: (PixivCatalog) -> Unit,
) {
    val allBookmarks by reading.bookmarks.collectAsStateWithLifecycle()
    val bookmarks = allBookmarks.filterNot(Bookmark::isWebsite)
    val workProgress by reading.workProgress.collectAsStateWithLifecycle()
    LaunchedEffect(reading) { reading.backfillLibraryCovers() }
    var expanded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    var removing by remember { mutableStateOf<Bookmark?>(null) }
    var removingSeries by remember { mutableStateOf<Pair<PixivCatalog, List<String>>?>(null) }
    var renaming by remember { mutableStateOf<Bookmark?>(null) }
    val legacy by produceState(emptyMap<String, PixivCatalog>(), bookmarks, catalogs) {
        value = withContext(Dispatchers.Default) { legacyCatalogs(bookmarks, catalogs) }
    }
    val episodes = remember(catalogs, legacy) {
        (legacy.keys + catalogs.keys).flatMap { id ->
            val catalog = catalogs[id] ?: legacy.getValue(id)
            val entries = (catalog.entries + legacy[id]?.entries.orEmpty()).distinctBy(PixivEntry::id)
            entries.map { it.id to (catalog to it.number) }
        }.toMap()
    }
    val groups = bookmarks.groupBy { episodes[PixivNovel.novelId(it.url)]?.first?.id }
    val entries = buildList {
        val seenSeries = mutableSetOf<String>()
        // Bookmarks arrive newest first, so each series takes its newest bookmark's place.
        for (bookmark in bookmarks) {
            val catalog = episodes[PixivNovel.novelId(bookmark.url)]?.first
            if (catalog == null) add(BookmarkListEntry.Single(bookmark))
            else if (seenSeries.add(catalog.id)) add(BookmarkListEntry.Series(catalog))
        }
        for (catalog in catalogs.values) {
            if (catalog.failed.isNotEmpty() && catalog.id !in seenSeries) add(BookmarkListEntry.Series(catalog))
        }
    }
    val lastPage = (entries.size - 1).coerceAtLeast(0) / bookmarkPageSize
    val pageIndex = page.coerceIn(0, lastPage)
    val shownEntries = entries.take((pageIndex + 1) * bookmarkPageSize)
    LaunchedEffect(pageIndex) { page = pageIndex }

    fun resume(bookmark: Bookmark) {
        if (reading.restoreBookmark(bookmark)) onOpenPlayer()
    }

    val card: @Composable (Bookmark, Int?) -> Unit = { bookmark, number ->
        val key = Bookmark.workKey(bookmark.id, bookmark.url)
        val liked = key in likedWorks
        BookmarkCard(bookmark, number, key in queuedWorks, liked, workProgress[key],
            onResume = { resume(bookmark) },
            onRename = { renaming = bookmark },
            onQueue = { onAddQueue(bookmark) }, onRemove = { removing = bookmark },
            onEditTags = { onEditTags(bookmark) },
            onToggleLike = { onSetLiked(bookmark, !liked) }, onDownload = { onDownload(bookmark) })
    }

    LazyColumn(
        Modifier.fillMaxSize().testTag("bookmark-list"),
        state = list,
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (entries.isEmpty()) item {
            CharacterArtwork(R.drawable.bookmarks_empty_art, Modifier.size(88.dp))
            Text(stringResource(R.string.bookmarks_empty))
        }
        for ((index, entry) in shownEntries.withIndex()) {
            if (index > 0 && index % bookmarkPageSize == 0) {
                item(key = "pagination-" + index) {
                    androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                }
            }
            val catalog = when (entry) {
                is BookmarkListEntry.Single -> {
                    item(key = entry.bookmark.id) { card(entry.bookmark, null) }
                    continue
                }
                is BookmarkListEntry.Series -> entry.catalog
            }
            val all = groups[catalog.id].orEmpty().distinctBy { PixivNovel.novelId(it.url) }
                .sortedBy { episodes[PixivNovel.novelId(it.url)]?.second }
            val seriesIds = groups[catalog.id].orEmpty().map(Bookmark::id)
            val chapterProgress = catalog.entries.filter(PixivEntry::available)
                .map { it.number to workProgress["pixiv:${it.id}"] }
            val heard = chapterProgress.filter { it.second != null }.maxByOrNull { it.second!!.heardAt }?.first
            val cover = all.firstOrNull { it.coverUrl != null } ?: all.firstOrNull()
            val open = catalog.id in expanded
            val toggle = { expanded = ArrayList(if (open) expanded - catalog.id else expanded + catalog.id) }
            item(key = "series-${catalog.id}") {
                val total = all.sumOf { it.characterCount?.toLong() ?: 0L }
                    .takeIf { all.any { it.characterCount != null } }
                val seriesDetails = if (catalog.id in catalogs) R.string.series_episode_count else R.string.series_saved_episode_count
                val failureAction = if (catalog.failed.isEmpty()) emptyArray() else arrayOf(
                    LibraryMenuAction(R.string.series_show_failures) { onShowFailures(catalog.id) },
                )
                LibraryCard(catalog.title, total, cover?.coverUrl, cover?.coverAttemptedAt,
                    onClick = { if (all.isNotEmpty()) toggle() else onShowFailures(catalog.id) },
                    modifier = Modifier.testTag("bookmark-series-${catalog.id}"),
                    seriesDetails = stringResource(seriesDetails, catalog.entries.size), savedSource = cover?.url,
                    status = stringResource(when {
                        heard == null -> R.string.favorites_unlistened
                        chapterProgress.all { it.second?.completed == true } -> R.string.favorites_listened
                        else -> R.string.library_unfinished
                    }) + (heard?.let { " · " + stringResource(R.string.library_series_latest, it) } ?: "")) {
                    LibraryCardMenu("bookmark-series-actions-${catalog.id}",
                        LibraryMenuAction(R.string.library_queue_series, enabled = catalog.entries.isNotEmpty()) { onQueueSeries(catalog) },
                        LibraryMenuAction(R.string.bookmarks_remove) { removingSeries = catalog to seriesIds },
                        LibraryMenuAction(R.string.library_like_series, enabled = catalog.entries.isNotEmpty()) { onLikeSeries(catalog) },
                        LibraryMenuAction(R.string.library_download_series, enabled = catalog.entries.isNotEmpty()) { onDownloadSeries(catalog) },
                        *failureAction)
                }
            }
            if (open) {
                items(all, key = Bookmark::id) { episode -> card(episode, episodes[PixivNovel.novelId(episode.url)]?.second) }
            }
        }
        if (pageIndex < lastPage) {
            item(key = "pagination") {
                androidx.compose.foundation.layout.Spacer(Modifier.testTag("bookmark-pagination").height(8.dp))
                LaunchedEffect(pageIndex) {
                    androidx.compose.runtime.snapshotFlow {
                        !list.canScrollForward && list.layoutInfo.visibleItemsInfo.any { it.key == "pagination" }
                    }.collect { atEnd -> if (atEnd) page = pageIndex + 1 }
                }
            }
        }
    }
    renaming?.let { bookmark ->
        RenameBookmarkDialog(bookmark, onDismiss = { renaming = null }) { name ->
            reading.renameBookmark(bookmark.id, name)
            renaming = null
        }
    }
    removing?.let { bookmark ->
        ConfirmRemoval(R.string.bookmarks_remove, bookmark.title, onDismiss = { removing = null }) {
            reading.deleteBookmark(bookmark.id)
            removing = null
        }
    }
    removingSeries?.let { (catalog, ids) ->
        ConfirmRemoval(R.string.bookmarks_remove, stringResource(R.string.library_remove_series_message, catalog.title),
            onDismiss = { removingSeries = null }) {
            reading.removeSavedSeries(catalog.id, ids)
            removingSeries = null
        }
    }
}

private const val bookmarkPageSize = 10

private sealed interface BookmarkListEntry {
    data class Single(val bookmark: Bookmark) : BookmarkListEntry
    data class Series(val catalog: PixivCatalog) : BookmarkListEntry
}

@Composable
private fun BookmarkCard(
    bookmark: Bookmark, number: Int?, queued: Boolean, liked: Boolean, progress: WorkProgress?, onResume: () -> Unit,
    onRename: () -> Unit, onQueue: () -> Unit, onRemove: () -> Unit,
    onEditTags: () -> Unit, onToggleLike: () -> Unit, onDownload: () -> Unit,
) {
    val title = bookmark.displayName ?: if (number == null) bookmark.title
        else stringResource(R.string.series_episode_title, number, bookmark.title)
    val count = bookmark.characterCount?.toLong()
    val card = Modifier.testTag("bookmark-card-${bookmark.id}")
    val menu: @Composable () -> Unit = {
        LibraryCardMenu("bookmark-actions-${bookmark.id}",
            LibraryMenuAction(R.string.library_download_audio, onClick = onDownload),
            LibraryMenuAction(if (queued) R.string.queue_remove else R.string.queue_add, onClick = onQueue),
            LibraryMenuAction(R.string.bookmark_rename, onClick = onRename),
            LibraryMenuAction(R.string.work_tag_edit, onClick = onEditTags),
            LibraryMenuAction(if (liked) R.string.favorites_remove else R.string.favorites_add,
                onClick = onToggleLike),
            LibraryMenuAction(R.string.bookmarks_remove, onClick = onRemove),
        )
    }
    if (number == null) {
        LibraryCard(title, count, bookmark.coverUrl, bookmark.coverAttemptedAt, onClick = onResume,
            modifier = card, savedSource = bookmark.url, status = listeningStatus(progress), progress = { BookmarkProgress(bookmark) }, menu = menu)
    } else {
        LibraryEpisodeCard(title, count, onResume, card,
            details = { Text(listeningStatus(progress), style = MaterialTheme.typography.bodySmall) }, menu = menu)
    }
}

private fun legacyCatalogs(bookmarks: List<Bookmark>, catalogs: Map<String, PixivCatalog>): Map<String, PixivCatalog> {
    val known = catalogs.values.flatMap { it.entries.map(PixivEntry::id) }.toSet()
    return bookmarks.mapNotNull { bookmark ->
        val id = PixivNovel.novelId(bookmark.url)?.takeUnless(known::contains) ?: return@mapNotNull null
        val series = bookmark.pixivSeries() ?: return@mapNotNull null
        Triple(series, id, bookmark.title)
    }.groupBy { it.first.id }.mapValues { (id, records) ->
        val title = records.firstNotNullOfOrNull { it.first.title.takeIf(String::isNotBlank) } ?: "Pixiv $id"
        val entries = records.distinctBy { it.second }.sortedWith(compareBy({ it.first.number ?: Int.MAX_VALUE }, { it.second.toLong() }))
            .mapIndexed { index, (series, work, name) -> PixivEntry(work, name, series.number ?: index + 1) }
        PixivCatalog(id, title, entries)
    }
}

@Composable
private fun RenameBookmarkDialog(bookmark: Bookmark, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable(bookmark.id) { mutableStateOf(bookmark.displayName ?: bookmark.title) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.bookmark_rename)) },
        text = {
            OutlinedTextField(name, { name = it.take(200) }, label = { Text(stringResource(R.string.bookmark_display_name)) },
                singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.folder_save)) }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } })
}

@Composable
internal fun ConfirmRemoval(title: Int, message: String, onDismiss: () -> Unit, onRemove: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onRemove) { Text(stringResource(title)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } },
    )
}
