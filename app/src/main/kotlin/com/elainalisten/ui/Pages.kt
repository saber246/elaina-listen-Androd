package com.elainalisten.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.*
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import com.elainalisten.R
import com.elainalisten.playback.ReadingViewModel
import com.elainalisten.ui.theme.AppearancePreferences
import com.elainalisten.ui.theme.DarkMode
import com.elainalisten.ui.theme.ThemeColor
import com.elainalisten.ui.theme.themedFilterChipColors
import kotlin.math.roundToInt

import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun filledCardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

@Composable
internal fun PreferenceRow(
    icon: Int,
    title: Int,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    control: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().height(60.dp)
            .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp))
        Text(stringResource(title), Modifier.weight(1f), fontSize = 18.sp, lineHeight = 24.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        value?.let { Text(it, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        control?.invoke()
        if (onClick != null) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(24.dp))
    }
}

@Composable
internal fun PreferenceDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun HelpButton(message: String, modifier: Modifier = Modifier) {
    var showing by remember { mutableStateOf(false) }
    val label = stringResource(R.string.help_details)
    IconButton(onClick = { showing = true }, modifier = modifier.semantics { contentDescription = label }) {
        Text("?", fontSize = 20.sp, lineHeight = 20.sp, style = MaterialTheme.typography.titleMedium)
    }
    if (showing) AlertDialog(onDismissRequest = { showing = false },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = { showing = false }) { Text(stringResource(R.string.dismiss)) } })
}

@Composable
internal fun SettingsPage(
    onOpenStorage: () -> Unit,
    onOpenNovels: () -> Unit,
    onOpenComics: () -> Unit,
    onOpenVoices: () -> Unit,
    onOpenAzure: () -> Unit,
    onOpenAi: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenAbout: () -> Unit,
    reading: ReadingViewModel,
    appearance: AppearancePreferences,
) {
    val automatic by reading.automatic.collectAsStateWithLifecycle()
    val seriesAutomatic by reading.seriesAutomatic.collectAsStateWithLifecycle()
    val segmentLength by reading.segmentLength.collectAsStateWithLifecycle()
    val mixAudio by reading.mixAudio.collectAsStateWithLifecycle()
    val mode by appearance.darkMode.collectAsStateWithLifecycle()
    val accent by appearance.color.collectAsStateWithLifecycle()
    val browserDark by appearance.browserDark.collectAsStateWithLifecycle()
    val browserAdBlock by appearance.browserAdBlock.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val storage by produceState<AppStorage?>(null, context) {
        value = withContext(Dispatchers.IO) { appStorage(context) }
    }
    var themeOpen by remember { mutableStateOf(false) }
    var modeOpen by remember { mutableStateOf(false) }
    PageColumn {
        Text(stringResource(R.string.settings_appearance_group), style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = filledCardColors()) {
            PreferenceRow(R.drawable.ic_star, R.string.theme_color, stringResource(accent.label), { themeOpen = true })
            PreferenceDivider()
            PreferenceRow(R.drawable.ic_moon, R.string.theme_dark_mode, stringResource(mode.label), { modeOpen = true })
            PreferenceDivider()
            PreferenceRow(R.drawable.ic_browser, R.string.browser_follow_dark) {
                Switch(browserDark, appearance::setBrowserDark)
            }
            PreferenceDivider()
            PreferenceRow(R.drawable.ic_browser, R.string.browser_ad_block) {
                HelpButton(stringResource(R.string.browser_ad_block_hint), Modifier.size(24.dp))
                Switch(browserAdBlock, appearance::setBrowserAdBlock)
            }
        }
        Text(stringResource(R.string.nav_home), style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = filledCardColors()) {
            PreferenceRow(R.drawable.ic_player, R.string.auto_enabled) { Switch(automatic, reading::setAutomatic) }
            PreferenceDivider()
            PreferenceRow(R.drawable.ic_queue, R.string.pixiv_series_automatic) {
                Switch(seriesAutomatic, reading::setSeriesAutomatic)
            }
            PreferenceDivider()
            PreferenceRow(R.drawable.ic_player, R.string.playback_mix) { Switch(mixAudio, reading::setMixAudio) }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Text(stringResource(R.string.segment_length, segmentLength))
                Slider(segmentLength.toFloat(), { reading.setSegmentLength(it.roundToInt()) },
                    valueRange = 80f..200f, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("80")
                    Text("200")
                }
            }
        }
        Text(stringResource(R.string.settings_modules), style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = filledCardColors()) {
            PreferenceRow(Destination.NovelManagement.icon, Destination.NovelManagement.title, onClick = onOpenNovels)
            PreferenceDivider()
            PreferenceRow(Destination.ComicManagement.icon, Destination.ComicManagement.title, onClick = onOpenComics)
        }
        Text(stringResource(R.string.settings_other_group), style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = filledCardColors()) {
            PreferenceRow(R.drawable.ic_download, R.string.storage_title,
                storage?.let { stringResource(R.string.storage_total, it.total / 1_000_000.0) }, onOpenStorage)
            PreferenceDivider()
            PreferenceRow(Destination.Voices.icon, Destination.Voices.title, onClick = onOpenVoices)
            PreferenceDivider()
            PreferenceRow(Destination.Azure.icon, Destination.Azure.title, onClick = onOpenAzure)
            PreferenceDivider()
            PreferenceRow(Destination.AiSettings.icon, Destination.AiSettings.title, onClick = onOpenAi)
            PreferenceDivider()
            PreferenceRow(Destination.Mcp.icon, Destination.Mcp.title, onClick = onOpenMcp)
            PreferenceDivider()
            PreferenceRow(Destination.About.icon, Destination.About.title, onClick = onOpenAbout)
        }
    }
    if (themeOpen) AlertDialog(onDismissRequest = { themeOpen = false },
        title = { Text(stringResource(R.string.theme_color)) },
        text = { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeColor.entries.forEach { option ->
                FilterChip(accent == option, { appearance.setColor(option) }, colors = themedFilterChipColors(),
                    label = { Text(stringResource(option.label)) })
            }
        } },
        confirmButton = { TextButton(onClick = { themeOpen = false }) { Text(stringResource(R.string.dismiss)) } })
    if (modeOpen) AlertDialog(onDismissRequest = { modeOpen = false },
        title = { Text(stringResource(R.string.theme_dark_mode)) },
        text = { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DarkMode.entries.forEach { option ->
                FilterChip(mode == option, { appearance.setDarkMode(option) }, colors = themedFilterChipColors(),
                    label = { Text(stringResource(option.label)) })
            }
        } },
        confirmButton = { TextButton(onClick = { modeOpen = false }) { Text(stringResource(R.string.dismiss)) } })
}

@Composable
internal fun AboutPage() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val version = androidx.compose.runtime.remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    PageColumn {
        CharacterArtwork(R.drawable.home_listening_art, Modifier.align(Alignment.CenterHorizontally).size(132.dp))
        Text(stringResource(R.string.app_name), Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.about_version, version), Modifier.align(Alignment.CenterHorizontally),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PageColumn(
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
internal fun CharacterArtwork(@DrawableRes artwork: Int, modifier: Modifier) =
    Image(painterResource(artwork), contentDescription = null, modifier = modifier.clip(CircleShape),
        contentScale = ContentScale.Crop)
