package com.elainalisten.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.Bookmark

@Composable
internal fun MyPage(
    books: List<Bookmark>,
    series: Int,
    queue: Int,
    downloads: Int,
    onNavigate: (Destination) -> Unit,
    onBook: (Bookmark) -> Unit,
) {
    val context = LocalContext.current
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    PageColumn {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CharacterArtwork(R.drawable.home_listening_art, Modifier.size(72.dp).clip(CircleShape))
            Column {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.about_version, version), style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            listOf(R.string.nav_bookmarks to books.size, R.string.my_series to series,
                R.string.nav_queue to queue, R.string.home_downloads to downloads).forEach { (label, count) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(count.toString(), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.my_shelf), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { onNavigate(Destination.Bookmarks) }) { Text(stringResource(R.string.my_all)) }
        }
        books.take(4).chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { book -> ShelfCard(book, Modifier.weight(1f)) { onBook(book) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Card(Modifier.fillMaxWidth(), colors = filledCardColors()) {
            listOf(
                Destination.Bookmarks to R.string.my_bookmarks, Destination.Queue to R.string.my_queue,
                Destination.Downloads to R.string.my_downloads, Destination.Favorites to R.string.my_favorites,
                Destination.Recommendations to R.string.recommend_shortcut, Destination.Interests to R.string.interest_title,
                Destination.Settings to R.string.nav_settings,
            ).forEach { (destination, label) -> PreferenceRow(destination.icon, label, onClick = { onNavigate(destination) }) }
        }
    }
}

@Composable
internal fun ShelfCard(book: Bookmark, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier, colors = filledCardColors()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CoverImage(book.coverUrl, book.coverAttemptedAt, Modifier.fillMaxWidth().height(128.dp))
            Text(book.displayName ?: book.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            BookmarkProgress(book)
        }
    }
}
