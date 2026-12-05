package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.Bookmark
import com.elainalisten.data.WorkProgress

@Composable
internal fun FavoritesPage(
    favorites: List<Bookmark>,
    progress: Map<String, WorkProgress>,
    onResume: (Bookmark) -> Unit,
    onOpenOriginal: (Bookmark) -> Unit,
    onUnlike: (Bookmark) -> Unit,
    onDownload: (Bookmark) -> Unit = {},
    onRecommendations: (() -> Unit)? = null,
) {
    LazyColumn(Modifier.fillMaxSize().testTag("favorites-list"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (onRecommendations != null) item(key = "favorite-recommendations") {
            androidx.compose.material3.TextButton(onClick = onRecommendations,
                modifier = Modifier.testTag("favorite-recommendations")) { Text(stringResource(R.string.recommend_shortcut)) }
        }
        if (favorites.isEmpty()) item { Text(stringResource(R.string.favorites_empty)) }
        items(favorites, key = Bookmark::id) { bookmark ->
            LibraryCard(bookmark.displayName ?: bookmark.title, bookmark.characterCount?.toLong(),
                bookmark.coverUrl, bookmark.coverAttemptedAt, onClick = { onResume(bookmark) },
                modifier = Modifier.testTag("favorite-card-${bookmark.id}"), savedSource = bookmark.url,
                status = listeningStatus(progress[Bookmark.workKey(bookmark.id, bookmark.url)])) {
                LibraryCardMenu("favorite-actions-${bookmark.id}",
                    LibraryMenuAction(R.string.library_download_audio, onClick = { onDownload(bookmark) }),
                    LibraryMenuAction(R.string.read_original, onClick = { onOpenOriginal(bookmark) }),
                    LibraryMenuAction(R.string.favorites_remove, onClick = { onUnlike(bookmark) }),
                )
            }
        }
    }
}

@Composable
internal fun listeningStatus(progress: WorkProgress?): String = stringResource(when {
    progress == null -> R.string.favorites_unlistened
    progress.completed -> R.string.favorites_listened
    else -> R.string.library_unfinished
})
