package com.elainalisten.ui

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.elainalisten.ui.theme.themeGold
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.data.Bookmark
import com.elainalisten.data.LibraryCover
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.playback.ReadingProblem
import com.elainalisten.playback.ReadingState
import com.elainalisten.playback.ReadingViewModel
import com.elainalisten.tts.AzureSpeechException
import com.elainalisten.tts.MatchaSentenceFailure
import com.elainalisten.tts.Voice
import com.elainalisten.ui.theme.themedFilterChipColors
import com.elainalisten.ui.theme.themedOutlinedButtonColors
import kotlin.math.ceil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerPage(
    reading: ReadingViewModel,
    onOpenBrowser: () -> Unit,
    onReadOriginal: () -> Unit,
    onOpenQueue: () -> Unit,
    libraryActions: @Composable (ReadableArticle, String) -> ArticleLibraryActions,
    onOpenAzure: () -> Unit,
) {
    val state by reading.state.collectAsStateWithLifecycle()
    val subtitles by reading.subtitles.collectAsStateWithLifecycle()
    val article = state.article
    if (article == null) {
        val resume by reading.resume.collectAsStateWithLifecycle()
        PageColumn {
            Text(stringResource(R.string.player_empty), style = MaterialTheme.typography.bodyLarge)
            resume?.let { draft ->
                Button(onClick = { reading.restoreResume(draft, onOpenQueue) }) {
                    Text(stringResource(R.string.resume_last_reading))
                }
            }
            Button(onClick = onOpenBrowser) { Text(stringResource(R.string.home_browse_action)) }
        }
        return
    }

    val bookmarks by reading.bookmarks.collectAsStateWithLifecycle()
    val queue by reading.queue.collectAsStateWithLifecycle()
    val work = Bookmark.workKey(state.bookmarkId?.takeIf { state.translationId == null } ?: Bookmark.idFor(article), article.sourceUrl)
    val saved = bookmarks.firstOrNull { !it.isWebsite && Bookmark.workKey(it.id, it.url) == work }
    val queued = queue.firstOrNull { it.id == state.queueEntryId || Bookmark.workKey(it.id, it.sourceUrl) == work }
    val storedCover = if (queued?.coverUrl != null && (saved?.coverUrl == null || state.queueEntryId == queued.id)) {
        LibraryCover(queued.coverUrl, queued.coverAttemptedAt)
    } else saved?.coverUrl?.let { LibraryCover(it, saved.coverAttemptedAt) }
    val source = article.sourceUrl.takeIf { saved?.coverAttemptedAt == null && queued?.coverAttemptedAt == null }
    val preview by produceState<Pair<String, LibraryCover?>?>(null, source, storedCover) {
        value = source?.takeIf { storedCover == null }?.let { it to reading.previewCover(it) }
    }
    val cover = storedCover ?: preview?.takeIf { it.first == source }?.second
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var chaptersOpen by rememberSaveable(state.bookmarkId) { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val chapter = article.chapters[state.chapterIndex]
    val primary = when (state.problem) {
        ReadingProblem.NextPage, ReadingProblem.PixivSeries -> onOpenBrowser
        ReadingProblem.Queue -> onOpenQueue
        else -> reading::togglePlayback
    }
    val scroll = rememberScrollState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(R.string.player_seek_unavailable)
    val muted by reading.muted.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = landscape || maxHeight < 620.dp
        val coverModifier = Modifier.size(200.dp, 267.dp)
        CoverImage(cover?.coverUrl, cover?.coverAttemptedAt, Modifier.matchParentSize().blur(28.dp))
        Box(Modifier.matchParentSize().background(
            Brush.verticalGradient(listOf(colors.background.copy(alpha = 0.70f), colors.background))))
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).testTag("player-details-scroll")
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CoverImage(cover?.coverUrl, cover?.coverAttemptedAt, coverModifier.testTag("player-cover"))
                if (article.incomplete) {
                    Text(stringResource(R.string.pixiv_partial), color = colors.error)
                } else {
                    val actions = libraryActions(article, work)
                    Row(horizontalArrangement = Arrangement.Center) {
                        listOfNotNull(actions.save, actions.queue, actions.seriesSave, actions.seriesQueue).forEach { action ->
                            IconButton(onClick = action.onClick, enabled = action.enabled) {
                                Icon(painterResource(if (action.added) R.drawable.ic_check else action.icon),
                                    stringResource(action.currentLabel),
                                    tint = if (action.added) themeGold else colors.onSurfaceVariant)
                            }
                        }
                    }
                }
                Text(article.title, style = MaterialTheme.typography.headlineSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(article.sourceUrl?.let { Uri.parse(it).host } ?: stringResource(R.string.bookmark_local),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.player_chapter_label, state.chapterIndex + 1, chapter.title),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.translationId != null) Text(stringResource(R.string.full_translation_listening))
                PlaybackStatus(state)
                PlaybackDock(state, primary, reading::seekTo, reading::seekBy,
                    onUnavailable = { scope.launch { snackbar.showSnackbar(unavailable) } },
                    onChapter = reading::selectChapter, compact = compact)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                    PlayerAction(R.drawable.ic_queue, R.string.player_chapter, Modifier.weight(1f).testTag("player-chapters")) {
                        chaptersOpen = true
                    }
                    PlayerAction(R.drawable.ic_speed, R.string.player_speed_action, Modifier.weight(1f)) { sheet = "speed" }
                    PlayerAction(R.drawable.ic_headphones, R.string.player_voice, Modifier.weight(1f)) { sheet = "voice" }
                    PlayerAction(R.drawable.ic_subtitles, R.string.player_subtitle_settings,
                        Modifier.weight(1f).testTag("player-subtitle-settings")) { sheet = "subtitles" }
                    PlayerAction(R.drawable.ic_clock, R.string.sleep_title, Modifier.weight(1f)) { sheet = "timer" }
                    PlayerAction(R.drawable.ic_article, R.string.read_original, Modifier.weight(1f).testTag("player-original"), onReadOriginal)
                    PlayerAction(R.drawable.ic_more, R.string.player_more, Modifier.weight(1f)) { sheet = "more" }
                }
            }
        }
        if (subtitles.enabled) PlayerSubtitle(state.subtitle, subtitles.locked, Modifier.matchParentSize())
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    sheet?.let { active ->
        ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (active) {
                    "speed" -> {
                        val speedDescription = stringResource(R.string.player_speed_description)
                        Text(stringResource(R.string.player_speed, state.speed), style = MaterialTheme.typography.titleMedium)
                        Slider(state.speed, reading::setSpeed, valueRange = 0.8f..2.5f, steps = 16,
                            modifier = Modifier.fillMaxWidth().testTag("player-speed")
                                .semantics { contentDescription = speedDescription })
                    }
                    "voice" -> {
                        Text(stringResource(R.string.player_voice), style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Voice.entries.filter { state.translationId == null || it.isOffline }.forEach { voice ->
                                FilterChip(state.voice == voice, { reading.selectVoice(voice) },
                                    label = { Text(stringResource(voice.label)) }, colors = themedFilterChipColors(),
                                    modifier = Modifier.testTag("player-voice-" + voice.id))
                            }
                        }
                    }
                    "subtitles" -> SubtitleSettingsContent(subtitles, reading::setSubtitlesEnabled, reading::setSubtitlesLocked)
                    "timer" -> SleepTimerCard(reading)
                    "more" -> {
                        TextButton(onClick = { sheet = null; onOpenQueue() }) { Text(stringResource(R.string.nav_queue)) }
                        TextButton(onClick = reading::toggleMuted) {
                            Text(stringResource(if (muted) R.string.playback_unmute else R.string.playback_mute))
                        }
                        if (state.azureProblem == AzureSpeechException.Reason.Credentials) {
                            TextButton(onClick = { sheet = null; onOpenAzure() }) { Text(stringResource(R.string.azure_title)) }
                        }
                    }
                }
            }
        }
    }
    if (chaptersOpen) {
        ChapterPicker(
            chapters = article.chapters,
            onlyChapter = state.translationChapter,
            onDismiss = { chaptersOpen = false },
            onSelect = {
                chaptersOpen = false
                reading.selectChapter(it)
            },
        )
    }
}

@Composable
private fun PlayerAction(icon: Int, label: Int, modifier: Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(24.dp))
    }
}

@Composable
private fun PlaybackStatus(state: ReadingState) {
    val colors = MaterialTheme.colorScheme
    val problem = when (state.problem) {
        ReadingProblem.Synthesis -> if (state.azureConsecutiveFailure) R.string.azure_consecutive_failure
            else state.azureProblem?.message
            ?: if (state.matchaEngineFailed) R.string.matcha_engine_failed else R.string.player_error_synthesis
        ReadingProblem.NextPage -> R.string.auto_failed
        ReadingProblem.Playback -> R.string.player_error_playback
        ReadingProblem.Queue -> R.string.queue_failed
        ReadingProblem.PixivSeries -> R.string.pixiv_series_failed
        null -> null
    }
    if (problem != null) {
        Text(stringResource(problem), color = colors.error)
        if (state.problem == ReadingProblem.Synthesis) {
            state.azureHttpStatus?.let { Text(stringResource(R.string.azure_test_http_error, it), color = colors.error) }
            val detail = state.azureFailureDetail?.message
            if (detail != null && detail != problem) Text(stringResource(detail), color = colors.error)
        }
        return
    }
    if (state.turningPage) Text(stringResource(R.string.auto_waiting), style = MaterialTheme.typography.bodyMedium)
    state.azureSkipNotice?.let { notice ->
        val error = notice.error
        val reason = if (error.httpStatus != null) stringResource(R.string.azure_test_http_error, error.httpStatus)
            else stringResource(error.detail?.message ?: error.reason.message)
        Text(stringResource(R.string.azure_skipped_segment, notice.part, reason), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }
    state.matchaNotice?.let { notice ->
        val message = when (notice.reason) {
            MatchaSentenceFailure.EmptyAudio -> R.string.matcha_skipped_sentence
            MatchaSentenceFailure.Generation -> R.string.matcha_skipped_generation
        }
        Text(stringResource(message, notice.paragraph, notice.sentence), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }
    if (state.navigationCancelled) Text(stringResource(R.string.auto_cancelled), style = MaterialTheme.typography.bodyMedium)
    if (state.generating) {
        val description = stringResource(R.string.player_rendering, state.readyParts, state.totalParts)
        CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = description },
            color = themeGold, strokeWidth = 2.dp)
    }
}

internal val AzureSpeechException.Detail.message: Int
    get() = when (this) {
        AzureSpeechException.Detail.Timeout -> R.string.azure_playback_timeout
        AzureSpeechException.Detail.Connection -> R.string.azure_playback_connection
        AzureSpeechException.Detail.InvalidAudio -> R.string.azure_playback_invalid_audio
        AzureSpeechException.Detail.Tls -> R.string.azure_playback_tls
    }

@Composable
private fun ChapterPicker(chapters: List<Chapter>, onlyChapter: Int?, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.player_chapter)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                itemsIndexed(chapters) { index, chapter ->
                    if (onlyChapter != null && index != onlyChapter) return@itemsIndexed
                    TextButton(
                        onClick = { onSelect(index) },
                        modifier = Modifier.fillMaxWidth().testTag("chapter-picker-$index"),
                    ) {
                        Text(stringResource(R.string.player_chapter_label, index + 1, chapter.title))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } },
    )
}
