package com.elainalisten.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.playback.SubtitleSettings
import kotlin.math.roundToInt

@Composable
internal fun PlayerSubtitle(text: String?, locked: Boolean, modifier: Modifier = Modifier) {
    var horizontal by rememberSaveable { mutableFloatStateOf(0.5f) }
    var vertical by rememberSaveable { mutableFloatStateOf(0.80f) }
    if (text.isNullOrBlank()) return
    BoxWithConstraints(modifier) {
        val width = minOf(maxWidth * 0.86f, 480.dp)
        var height by remember { mutableIntStateOf(0) }
        val (horizontalRoom, verticalRoom) = with(LocalDensity.current) {
            (maxWidth - width).toPx().coerceAtLeast(0f) to (maxHeight.toPx() - height).coerceAtLeast(0f)
        }
        val drag = if (locked) Modifier else Modifier.pointerInput(horizontalRoom, verticalRoom) {
            detectDragGestures { change, delta ->
                change.consume()
                if (horizontalRoom > 0) horizontal = (horizontal + delta.x / horizontalRoom).coerceIn(0f, 1f)
                if (verticalRoom > 0) vertical = (vertical + delta.y / verticalRoom).coerceIn(0f, 1f)
            }
        }
        Surface(
            Modifier.offset { IntOffset((horizontal * horizontalRoom).roundToInt(), (vertical * verticalRoom).roundToInt()) }
                .width(width).onSizeChanged { height = it.height }.then(drag).testTag("player-subtitle"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (locked) Icon(painterResource(R.drawable.ic_lock), stringResource(R.string.player_subtitle_locked_accessibility),
                    Modifier.size(24.dp))
                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun SubtitleSettingsContent(
    settings: SubtitleSettings, onEnabled: (Boolean) -> Unit, onLocked: (Boolean) -> Unit,
) {
    Text(stringResource(R.string.player_subtitle_settings), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.player_subtitle_enabled), Modifier.weight(1f))
        Switch(settings.enabled, onEnabled, modifier = Modifier.testTag("subtitles-enabled"))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.player_subtitle_locked), Modifier.weight(1f))
        Switch(settings.locked, onLocked, modifier = Modifier.testTag("subtitles-locked"))
    }
}
