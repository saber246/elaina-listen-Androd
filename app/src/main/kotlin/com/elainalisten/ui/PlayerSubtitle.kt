package com.elainalisten.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.playback.SubtitleColor
import com.elainalisten.playback.SubtitleSettings
import kotlin.math.roundToInt

@Composable
internal fun SubtitleSettingsContent(
    settings: SubtitleSettings,
    onLocked: (Boolean) -> Unit,
    onSize: (Int) -> Unit,
    onColor: (SubtitleColor) -> Unit,
) {
    Text(stringResource(R.string.player_subtitle_settings), style = MaterialTheme.typography.titleMedium)
    val sizeLabel = stringResource(R.string.player_subtitle_size, settings.size)
    Text(sizeLabel)
    val sizes = SubtitleSettings.sizes
    Slider(
        value = settings.size.toFloat(),
        onValueChange = { onSize(it.roundToInt()) },
        valueRange = sizes.first.toFloat()..sizes.last.toFloat(),
        steps = sizes.last - sizes.first - 1,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = sizeLabel },
    )
    Text(stringResource(R.string.player_subtitle_color))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (color in SubtitleColor.entries) {
            FilterChip(
                selected = settings.color == color,
                onClick = { onColor(color) },
                label = { Text(stringResource(color.label)) },
                leadingIcon = {
                    Box(Modifier.size(16.dp).background(Color(color.argb), CircleShape)
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                },
            )
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.player_subtitle_locked), Modifier.weight(1f))
        Switch(settings.locked, onLocked, modifier = Modifier.testTag("subtitles-locked"))
    }
}
