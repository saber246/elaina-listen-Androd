package com.elainalisten.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elainalisten.ElainaApplication
import com.elainalisten.R
import com.elainalisten.playback.ReadingFiles
import com.elainalisten.tts.AzureAudioCache
import com.elainalisten.ui.theme.themedFilterChipColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(coil.annotation.ExperimentalCoilApi::class)
@Composable
internal fun StoragePage(onVoices: () -> Unit, onDownloads: () -> Unit, onComics: () -> Unit) {
    val context = LocalContext.current.applicationContext as ElainaApplication
    val cache = remember(context) { AzureAudioCache(context) }
    val scope = rememberCoroutineScope()
    var storage by remember { mutableStateOf<AppStorage?>(null) }
    var released by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var limit by remember(cache) { mutableIntStateOf(cache.limitMb) }
    val comicStorage by androidx.compose.runtime.produceState(0L to 0L, context) {
        value = context.comicImages.usage()
    }
    LaunchedEffect(context) { storage = withContext(Dispatchers.IO) { appStorage(context) } }
    val audio = storage?.audio
    val colors = MaterialTheme.colorScheme
    PageColumn {
        StorageGroup(R.string.storage_overview) {
            Text(storage?.let { stringResource(R.string.storage_total, (it.total + comicStorage.first + comicStorage.second) / 1_000_000.0) } ?: "—",
                style = MaterialTheme.typography.headlineMedium)
            val segments = listOf(
                Triple(R.string.storage_preserved_voice, audio?.voicePackBytes ?: 0, colors.primary),
                Triple(R.string.storage_preserved_downloads, audio?.offlineDownloadBytes ?: 0, colors.secondary),
                Triple(R.string.storage_azure, audio?.azureCacheBytes ?: 0, colors.tertiary),
                Triple(R.string.storage_translation, audio?.translationCacheBytes ?: 0, colors.inversePrimary),
                Triple(R.string.storage_cover_label, storage?.covers ?: 0, colors.outline),
                Triple(R.string.storage_session_label,
                    (audio?.currentSessionBytes ?: 0) + (audio?.oldSessionBytes ?: 0), colors.error),
                Triple(R.string.storage_comic_cache, comicStorage.first, colors.primaryContainer),
                Triple(R.string.storage_comic_downloads, comicStorage.second, colors.secondaryContainer),
            )
            Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(16.dp))
                .background(colors.surfaceContainerHighest)) {
                segments.filter { it.second > 0 }.forEach { (_, size, color) ->
                    Box(Modifier.weight(size.toFloat()).fillMaxHeight().background(color))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                segments.forEach { (label, _, color) ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(color, androidx.compose.foundation.shape.CircleShape))
                        Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        StorageGroup(R.string.storage_cleanable) {
            Text(stringResource(R.string.storage_sessions,
                ((audio?.currentSessionBytes ?: 0) + (audio?.oldSessionBytes ?: 0)) / 1_000_000.0))
            Text(stringResource(R.string.cache_azure_audio, (audio?.azureCacheBytes ?: 0) / 1_000_000.0))
            Text(stringResource(R.string.cache_translation_audio, (audio?.translationCacheBytes ?: 0) / 1_000_000.0))
            Text(stringResource(R.string.storage_covers, (storage?.covers ?: 0) / 1_000_000.0))
            HelpButton(stringResource(R.string.cache_exclusions))
            Button(onClick = {
                busy = true
                scope.launch {
                    try {
                        val (removed, remaining) = withContext(Dispatchers.IO) {
                            val covers = context.coverImages.loader.diskCache
                            val before = covers?.size ?: 0L
                            covers?.clear()
                            val coverRemoved = (before - (covers?.size ?: 0L)).coerceAtLeast(0L)
                            (ReadingFiles.clear(context) + coverRemoved) to appStorage(context)
                        }
                        released = removed
                        storage = remaining
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy, modifier = Modifier.testTag("clear-reading-cache")) {
                Text(stringResource(R.string.cache_clear))
            }
            released?.let { Text(stringResource(R.string.cache_released, it / 1_000_000.0)) }
        }
        StorageGroup(R.string.storage_retained) {
            PreferenceRow(R.drawable.ic_headphones, R.string.storage_preserved_voice,
                value = stringResource(R.string.storage_total, (audio?.voicePackBytes ?: 0) / 1_000_000.0),
                onClick = onVoices)
            PreferenceRow(R.drawable.ic_download, R.string.storage_preserved_downloads,
                value = stringResource(R.string.storage_total, (audio?.offlineDownloadBytes ?: 0) / 1_000_000.0),
                onClick = onDownloads)
        }
        StorageGroup(R.string.comic_management) {
            PreferenceRow(R.drawable.ic_article, R.string.storage_comic_cache,
                value = stringResource(R.string.storage_total, comicStorage.first / 1_000_000.0), onClick = onComics)
            PreferenceRow(R.drawable.ic_download, R.string.storage_comic_downloads,
                value = stringResource(R.string.storage_total, comicStorage.second / 1_000_000.0), onClick = onComics)
        }
        StorageGroup(R.string.cache_limit) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(50, 100, 200, 500).forEach { megabytes ->
                    FilterChip(limit == megabytes, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                storage = withContext(Dispatchers.IO) {
                                    cache.setLimitMb(megabytes)
                                    appStorage(context)
                                }
                                limit = megabytes
                            } finally {
                                busy = false
                            }
                        }
                    }, enabled = !busy, colors = themedFilterChipColors(),
                        label = { Text(stringResource(R.string.cache_megabytes, megabytes)) })
                }
            }
        }
    }
}

@Composable
private fun StorageGroup(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = filledCardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
