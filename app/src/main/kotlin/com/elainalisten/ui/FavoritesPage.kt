package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.Bookmark

@Composable
internal fun FavoritesPage(
    favorites: List<Bookmark>,
    onResume: (Bookmark) -> Unit,
    onOpenOriginal: (Bookmark) -> Unit,
    onUnlike: (Bookmark) -> Unit,
    onRecommendations: (() -> Unit)? = null,
) {
    LazyColumn(Modifier.fillMaxSize().testTag("favorites-list"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (onRecommendations != null) item(key = "favorite-recommendations") {
            TextButton(onClick = onRecommendations, modifier = Modifier.testTag("favorite-recommendations")) {
                Text(stringResource(R.string.recommend_shortcut))
            }
        }
        if (favorites.isEmpty()) item { Text(stringResource(R.string.favorites_empty)) }
        items(favorites, key = Bookmark::id) { bookmark ->
            LibraryCard(bookmark.displayName ?: bookmark.title, bookmark.characterCount?.toLong(),
                bookmark.coverUrl, bookmark.coverAttemptedAt, onClick = { onResume(bookmark) },
                modifier = Modifier.testTag("favorite-card-${bookmark.id}"), status = favoriteListeningStatus(bookmark)) {
                LibraryCardMenu("favorite-actions-${bookmark.id}",
                    LibraryMenuAction(R.string.read_original, onClick = { onOpenOriginal(bookmark) }),
                    LibraryMenuAction(R.string.favorites_remove, onClick = { onUnlike(bookmark) }),
                )
            }
        }
    }
}

@Composable
private fun favoriteListeningStatus(bookmark: Bookmark): String {
    if (bookmark.completed) return stringResource(R.string.favorites_listened)
    if (!bookmark.hasListeningProgress()) return stringResource(R.string.favorites_unlistened)
    val time = if (bookmark.positionMs < 60_000) stringResource(R.string.favorites_under_minute)
        else stringResource(R.string.favorites_listened_minutes, bookmark.positionMs / 60_000)
    return if (bookmark.chapter > 0) stringResource(R.string.favorites_chapter_progress, bookmark.chapter + 1, time) else time
}
