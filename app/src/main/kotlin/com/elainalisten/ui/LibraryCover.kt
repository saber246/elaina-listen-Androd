package com.elainalisten.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.elainalisten.ElainaApplication
import com.elainalisten.R

@Composable
internal fun CoverImage(url: String?, attemptedAt: Long?, modifier: Modifier = Modifier, savedSource: String? = null) {
    val images = (LocalContext.current.applicationContext as ElainaApplication).coverImages
    val request = if (savedSource == null) {
        remember(images, url, attemptedAt) { images.request(url, attemptedAt).build() }
    } else {
        val revision by images.savedRevision.collectAsState()
        remember(images, savedSource, revision) {
            images.request(null, null).data(images.savedCover(savedSource)).build()
        }
    }
    Surface(modifier, shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_article), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            AsyncImage(model = request, imageLoader = images.loader, contentDescription = null,
                modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
internal fun LibraryCard(
    title: String,
    count: Long?,
    coverUrl: String?,
    coverAttemptedAt: Long?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    seriesDetails: String? = null,
    savedSource: String? = null,
    status: String? = null,
    details: @Composable () -> Unit = {},
    menu: @Composable () -> Unit,
) {
    OutlinedCard(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 10.dp, end = 48.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverImage(coverUrl, coverAttemptedAt, Modifier.size(96.dp, 128.dp).testTag("library-cover"), savedSource)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        seriesDetails?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(characterCountLabel(count), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (status != null) Text(status, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.align(Alignment.TopEnd)) { menu() }
        }
        details()
    }
}

@Composable
internal fun LibraryEpisodeCard(
    title: String,
    count: Long?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    details: @Composable () -> Unit = {},
    menu: @Composable () -> Unit,
) {
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp).then(modifier)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(characterCountLabel(count), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                details()
            }
            menu()
        }
    }
}

internal class LibraryMenuAction(@param:StringRes val label: Int, val enabled: Boolean = true, val onClick: () -> Unit)

@Composable
internal fun LibraryCardMenu(
    tag: String,
    vararg actions: LibraryMenuAction,
    enabled: Boolean = true,
    @StringRes label: Int = R.string.bookmark_actions,
) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Icon(painterResource(R.drawable.ic_more), stringResource(label))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        actions.forEach { action ->
            DropdownMenuItem(text = { Text(stringResource(action.label)) }, enabled = action.enabled, onClick = {
                open = false
                action.onClick()
            })
        }
    }
}
