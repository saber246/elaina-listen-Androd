package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.Bookmark

@Composable
internal fun FavoritesPage(
    bookmarks: List<Bookmark>,
    onResume: (Bookmark) -> Unit,
    onOpenOriginal: (Bookmark) -> Unit,
    onUnlike: (Bookmark) -> Unit,
) {
    val favorites = remember(bookmarks) {
        bookmarks.filter { !it.isWebsite && it.likedAt != null }.sortedByDescending(Bookmark::likedAt)
    }
    LazyColumn(Modifier.fillMaxSize().testTag("favorites-list"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (favorites.isEmpty()) item { Text(stringResource(R.string.favorites_empty)) }
        items(favorites, key = Bookmark::id) { bookmark ->
            LibraryCard(bookmark.displayName ?: bookmark.title, bookmark.characterCount?.toLong(),
                bookmark.coverUrl, bookmark.coverAttemptedAt, onClick = { onResume(bookmark) },
                modifier = Modifier.testTag("favorite-card-${bookmark.id}"), savedSource = bookmark.url) {
                LibraryCardMenu("favorite-actions-${bookmark.id}",
                    LibraryMenuAction(R.string.read_original, onClick = { onOpenOriginal(bookmark) }),
                    LibraryMenuAction(R.string.favorites_remove, onClick = { onUnlike(bookmark) }),
                )
            }
        }
    }
}
