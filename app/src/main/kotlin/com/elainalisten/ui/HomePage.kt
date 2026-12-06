package com.elainalisten.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.Bookmark
import com.elainalisten.tts.SpeechText
import com.elainalisten.ui.theme.themeGold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun HomePage(
    bookmarkCount: Int,
    queueCount: Int,
    downloadCount: Int,
    favoriteCount: Int,
    recent: Bookmark?,
    recentItems: List<Bookmark>,
    recommendationState: RecommendationViewState,
    onBookmarks: () -> Unit,
    onQueue: () -> Unit,
    onDownloads: () -> Unit,
    onFavorites: () -> Unit,
    onRecommendations: () -> Unit,
    focusRecommendations: Boolean,
    onRecommendationsFocused: () -> Unit,
    onInput: () -> Unit,
    onRecent: (Bookmark) -> Unit,
    onResume: () -> Unit,
) {
    val recommendationCard = remember { BringIntoViewRequester() }
    LaunchedEffect(focusRecommendations) {
        if (focusRecommendations) {
            withFrameNanos { }
            recommendationCard.bringIntoView()
            onRecommendationsFocused()
        }
    }
    PageColumn {
        HomeInputButton(onInput)
        Text(stringResource(R.string.home_continue), style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth().testTag("home-recent"), shape = MaterialTheme.shapes.large,
            colors = filledCardColors()) {
            if (recent == null) {
                Text(stringResource(R.string.home_no_recent), Modifier.padding(16.dp))
            } else {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    CoverImage(recent.coverUrl, recent.coverAttemptedAt, Modifier.size(96.dp, 128.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(recent.displayName ?: recent.title, style = MaterialTheme.typography.titleLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        BookmarkProgress(recent)
                        FilledIconButton(onClick = onResume, modifier = Modifier.align(Alignment.End)) {
                            Icon(painterResource(R.drawable.ic_play), stringResource(R.string.bookmarks_resume))
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            HomeShortcut(Destination.Bookmarks.icon, R.string.nav_bookmarks, bookmarkCount, "home-bookmarks", onBookmarks)
            HomeShortcut(Destination.Queue.icon, R.string.nav_queue, queueCount, "home-queue", onQueue)
            HomeShortcut(Destination.Downloads.icon, R.string.home_downloads, downloadCount, "home-downloads", onDownloads)
            HomeShortcut(Destination.Favorites.icon, R.string.home_favorites, favoriteCount, "home-favorites", onFavorites)
        }
        Card(onClick = onRecommendations, modifier = Modifier.fillMaxWidth().bringIntoViewRequester(recommendationCard).testTag("home-recommendations"),
            colors = filledCardColors()) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_star), null)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.recommend_shortcut), style = MaterialTheme.typography.titleMedium)
                    val count = recommendationState.batches.values.sumOf { it.size }
                    Text(when {
                        recommendationState.running -> stringResource(R.string.recommend_running, recommendationState.batches.size + 1)
                        recommendationState.searched -> stringResource(R.string.home_recommend_count, count)
                        else -> stringResource(R.string.home_recommend_idle)
                    }, style = MaterialTheme.typography.bodySmall)
                }
                Icon(painterResource(R.drawable.ic_chevron), null)
            }
        }
        val history = listOfNotNull(recent) + recentItems
        if (history.isNotEmpty()) {
            Text(stringResource(R.string.home_recent), style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(history, key = { it.id }) { book ->
                    ShelfCard(book, Modifier.width(112.dp)) {
                        if (book.id == recent?.id) onResume() else onRecent(book)
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeInputButton(onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("home-input"), colors = filledCardColors()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_browser), null)
            Text(stringResource(R.string.home_input), color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeShortcut(icon: Int, title: Int, count: Int, tag: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
            Surface(onClick, Modifier.size(48.dp).testTag(tag), shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), stringResource(title), Modifier.size(24.dp))
                }
            }
        }
        Text(stringResource(title), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun BookmarkProgress(book: Bookmark) {
    val durations by produceState(emptyList<Long>(), book.article) {
        value = withContext(Dispatchers.Default) {
            runCatching { book.readArticle().chapters.map { it.paragraphs.sumOf(SpeechText::estimateMs) } }
                .getOrDefault(emptyList())
        }
    }
    val total = durations.sum()
    val fraction = when {
        book.completed -> 1f
        total <= 0 -> 0f
        else -> {
            val chapter = book.chapter.coerceIn(durations.indices)
            val elapsed = durations.take(chapter).sum() + book.positionMs.coerceIn(0, durations[chapter])
            (elapsed.toDouble() / total).toFloat().coerceIn(0f, 1f)
        }
    }
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(2.dp),
        color = themeGold, drawStopIndicator = {})
}
