package com.elainalisten.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.playback.ReadingState
import com.elainalisten.ui.theme.themeGold

@Composable
internal fun MiniPlayer(
    state: ReadingState,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    onQueue: () -> Unit,
    coverUrl: String? = null,
    coverAttemptedAt: Long? = null,
) {
    val article = state.article ?: return
    val progress = if (state.readyDurationMs > 0) {
        (state.positionMs.toFloat() / state.readyDurationMs).coerceIn(0f, 1f)
    } else 0f
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().height(56.dp).testTag("mini-player"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CoverImage(coverUrl, coverAttemptedAt, Modifier.size(40.dp), article.sourceUrl)
                Column(Modifier.weight(1f)) {
                    Text(article.title, style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(article.chapters.getOrNull(state.chapterIndex)?.title.orEmpty(),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state.problem != null) {
                    Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.error, CircleShape))
                }
                IconButton(onClick = if (state.problem != null) onOpen else onToggle) {
                    Icon(painterResource(if (state.playRequested) R.drawable.ic_pause else R.drawable.ic_play),
                        stringResource(if (state.playRequested) R.string.player_pause else R.string.player_play))
                }
                IconButton(onClick = onQueue) {
                    Icon(painterResource(R.drawable.ic_queue), stringResource(R.string.nav_queue))
                }
            }
            LinearProgressIndicator(progress = { progress },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
                color = themeGold, drawStopIndicator = {})
        }
    }
}
