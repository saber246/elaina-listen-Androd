package com.elainalisten.playback

import android.app.Application
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.withTransaction
import com.elainalisten.ElainaApplication
import com.elainalisten.R
import com.elainalisten.article.ArticleExtractor
import com.elainalisten.article.PageContent
import com.elainalisten.article.PixivEntry
import com.elainalisten.ai.FullTranslationPlan
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.ReadableArticle
import com.elainalisten.browser.WebAddress
import com.elainalisten.browser.readRecommendedPage
import com.elainalisten.browser.BrowserSession
import com.elainalisten.data.Bookmark
import com.elainalisten.data.LibraryCover
import com.elainalisten.data.PixivCatalog
import com.elainalisten.data.BookmarkFolder
import com.elainalisten.data.FavoriteWork
import com.elainalisten.data.WorkProgress
import com.elainalisten.data.QueueEntry
import com.elainalisten.data.RecommendationLibrary
import com.elainalisten.data.ReadingResume
import com.elainalisten.data.fetchOpenGraphCover
import com.elainalisten.tts.AppSpeech
import com.elainalisten.tts.AzureDownloads
import com.elainalisten.tts.AzurePartRecovery
import com.elainalisten.tts.AzureSpeechException
import com.elainalisten.tts.DownloadedArticle
import com.elainalisten.tts.MatchaEngineException
import com.elainalisten.tts.MatchaSentenceException
import com.elainalisten.tts.MatchaSentenceFailure
import com.elainalisten.tts.MatchaSpeech
import com.elainalisten.tts.SpeechAudio
import com.elainalisten.tts.SpeechSynthesis
import com.elainalisten.tts.SpeechText
import com.elainalisten.tts.Voice
import com.elainalisten.tts.AudioCacheTrack
import com.elainalisten.tts.SpeechAudioCache
import com.elainalisten.tts.VoicePreferences
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ReadingProblem { Synthesis, Playback, NextPage, Queue, PixivSeries }

internal data class SeriesImportProgress(val saved: Int, val total: Int, val added: Int)
internal data class MatchaNotice(val paragraph: Int, val sentence: Int, val reason: MatchaSentenceFailure)
internal data class AzureSkipNotice(val part: Int, val error: AzureSpeechException)
internal data class SubtitleSettings(val locked: Boolean, val size: Int, val color: SubtitleColor) {
    companion object {
        const val PREFS = "reading"
        const val LOCKED = "subtitles_locked"
        const val SIZE = "subtitles_size"
        const val COLOR = "subtitles_color"
        const val DEFAULT_SIZE = 20
        val sizes = 14..32

        fun read(prefs: android.content.SharedPreferences) = SubtitleSettings(
            prefs.getBoolean(LOCKED, false),
            prefs.getInt(SIZE, DEFAULT_SIZE).coerceIn(sizes),
            SubtitleColor.fromName(prefs.getString(COLOR, null)),
        )
    }
}

internal enum class SubtitleColor(val argb: Int, val label: Int) {
    White(0xFFFFFFFF.toInt(), R.string.player_subtitle_color_white),
    Yellow(0xFFFFF176.toInt(), R.string.player_subtitle_color_yellow),
    Cyan(0xFF80DEEA.toInt(), R.string.player_subtitle_color_cyan),
    Pink(0xFFF8BBD0.toInt(), R.string.player_subtitle_color_pink),
    Green(0xFFA5D6A7.toInt(), R.string.player_subtitle_color_green);

    companion object {
        fun fromName(name: String?) = entries.firstOrNull { it.name == name } ?: White
    }
}

internal data class ReadingState(
    val article: ReadableArticle? = null,
    val chapterIndex: Int = 0,
    val voice: Voice = Voice.default,
    val speed: Float = 1f,
    val playRequested: Boolean = false,
    val playing: Boolean = false,
    val generating: Boolean = false,
    val readyParts: Int = 0,
    val totalParts: Int = 0,
    val paragraphIndex: Int = 0,
    val sentenceRange: IntRange? = null,
    val sentenceProgress: Float? = null,
    val currentCharacter: Int? = null,
    val subtitleReadEnd: Int = 0,
    val subtitle: String? = null,
    val subtitleNext: String? = null,
    val translationId: String? = null,
    val translationChapter: Int? = null,
    val positionMs: Long = 0,
    val readyDurationMs: Long = 0,
    val estimatedTotalMs: Long = 0,
    val problem: ReadingProblem? = null,
    val turningPage: Boolean = false,
    val navigationCancelled: Boolean = false,
    val bookmarkId: String? = null,
    val queueEntryId: String? = null,
    val azureProblem: AzureSpeechException.Reason? = null,
    val azureHttpStatus: Int? = null,
    val azureFailureDetail: AzureSpeechException.Detail? = null,
    val azureSkipNotice: AzureSkipNotice? = null,
    val azureConsecutiveFailure: Boolean = false,
    val matchaNotice: MatchaNotice? = null,
    val matchaEngineFailed: Boolean = false,
)

@OptIn(UnstableApi::class)
internal class ReadingViewModel(private val application: Application) : AndroidViewModel(application) {
    private val browser get() = (application as ElainaApplication).browser
    val downloads get() = (application as ElainaApplication).downloads
    private val database = (application as ElainaApplication).database
    val recommendationLibrary = RecommendationLibrary(database)
    private val bookmarkDao = database.bookmarks()
    private val queueDao = database.queue()
    private val progressDao = database.progress()
    private val catalogDao = database.pixivCatalogs()
    private val bookmarkWrite = Mutex()
    private val coverLookup = Mutex()
    private var coverBackfill: Job? = null
    private val coverImages get() = (application as ElainaApplication).coverImages
    val bookmarks = bookmarkDao.observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val favorites = bookmarkDao.observeFavorites().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val workProgress = progressDao.observe().map { rows -> rows.associateBy(WorkProgress::workKey) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    private val settings = application.getSharedPreferences(SubtitleSettings.PREFS, android.content.Context.MODE_PRIVATE)
    private val mutableSubtitles = MutableStateFlow(SubtitleSettings.read(settings))
    val subtitles = mutableSubtitles.asStateFlow()
    private val subtitlePreferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == SubtitleSettings.LOCKED || key == SubtitleSettings.SIZE || key == SubtitleSettings.COLOR) {
            mutableSubtitles.value = SubtitleSettings.read(prefs)
        }
    }
    val folders = bookmarkDao.observeFolders().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val resume = bookmarkDao.observeResume().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val queue = queueDao.observe().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val catalogs = catalogDao.observe().map { rows -> rows.associate { it.id to it.decode() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    private val mutableSeriesImports = MutableStateFlow<Map<String, SeriesImportProgress>>(emptyMap())
    val seriesImports = mutableSeriesImports.asStateFlow()
    val queueCursor = queueDao.observeCursor().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var queueRequest: Job? = null
    private val mutableMix = MutableStateFlow(settings.getBoolean("mix_audio", false))
    val mixAudio = mutableMix.asStateFlow()
    private val mutableMuted = MutableStateFlow(settings.getBoolean("muted", false))
    val muted = mutableMuted.asStateFlow()
    private val mutableSegmentLength = MutableStateFlow(
        settings.getInt("segment_length", SpeechText.defaultSegmentLength).coerceIn(SpeechText.segmentLengths),
    )
    val segmentLength = mutableSegmentLength.asStateFlow()
    private val mutableAutomatic = MutableStateFlow(settings.getBoolean("automatic", true))
    val automatic = mutableAutomatic.asStateFlow()
    private val mutableSeriesAutomatic = MutableStateFlow(settings.getBoolean("pixiv_series_automatic", false))
    val seriesAutomatic = mutableSeriesAutomatic.asStateFlow()
    private val voicePreferences = VoicePreferences(application)
    private val mutableState = MutableStateFlow(ReadingState())
    val state = mutableState.asStateFlow()
    private val mutableSleepTimer = MutableStateFlow<SleepTimer?>(null)
    val sleepTimer = mutableSleepTimer.asStateFlow()
    private var sleepDeadlineMs = 0L
    private var sleepGain = 1f
    private var sleepAtChapterEnd = false
    private val mutablePreview = MutableStateFlow<ReadableArticle?>(null)
    val preview = mutablePreview.asStateFlow()

    private val audioManager = application.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
    private val player = ExoPlayer.Builder(application)
        .setAudioAttributes(attributes, !mixAudio.value)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(30_000)
        .build()
    private val removeCallListener: (() -> Unit)? =
        if (Build.VERSION.SDK_INT >= 31) registerCallListener() else null
    internal val mediaPlayer: Player get() = player
    private var pageTurn: Job? = null
    private var completed: Reading? = null
    private var readingTab: BrowserSession? = null
    private var followAllowed = true
    private val visitedPages = mutableSetOf<String>()
    private val spokenContent = mutableSetOf<String>()
    private var pagesRead = 0
    private var active: Reading? = null
    private var writer: Job? = null
    private val packets = mutableListOf<Packet>()

    init {
        settings.registerOnSharedPreferenceChangeListener(subtitlePreferenceListener)
        viewModelScope.launch(Dispatchers.IO) { backfillCharacterCounts() }
        player.volume = if (muted.value) 0f else 1f
        (application as ElainaApplication).tabs.onManualNavigation = navigation@{ changed ->
            if (changed !== readingTab) return@navigation
            followAllowed = false
            if (pageTurn?.isActive == true) {
                cancelPageTurn()
                player.pause()
                mutableState.update { it.copy(navigationCancelled = true) }
                refresh()
            }
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (!player.playWhenReady) cancelPageTurn()
                if (player.playWhenReady && player.playbackState == Player.STATE_ENDED &&
                    state.value.problem == ReadingProblem.Synthesis
                ) player.pause()
                refresh()
                if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) checkpoint()
            }

            override fun onPlayerError(error: PlaybackException) {
                player.pause()
                writer?.cancel()
                mutableState.update { it.copy(problem = ReadingProblem.Playback, generating = false) }
                refresh()
            }
        })
        viewModelScope.launch {
            while (true) {
                delay(250)
                updateSleepTimer()
                if (Build.VERSION.SDK_INT < 31 && player.playWhenReady && isCallMode(audioManager.mode)) pause()
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(if (player.isPlaying) 50 else 250)
                if (player.isPlaying) refresh()
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(2_000)
                if (player.isPlaying) checkpoint()
            }
        }
    }

    fun showArticle(article: ReadableArticle) {
        mutablePreview.value = article
    }

    fun playArticle(
        article: ReadableArticle,
        chapter: Int = 0,
        paragraph: Int = 0,
        voice: Voice = voicePreferences.defaultVoice,
        length: Int = segmentLength.value,
        downloadOnly: Boolean = false,
        savedPosition: Bookmark? = null,
    ) {
        queueRequest?.cancel()
        checkpoint()
        readingTab = if (article.sourceUrl != null && !downloadOnly) browser else null
        resetPageChain(article)
        showArticle(article)
        savedPosition?.let { setRestoredSpeed(it.speed) }
        startChapter(article, chapter, paragraph, voice, Bookmark.idFor(article), savedPosition,
            segmentLength = length, downloadOnly = downloadOnly)
        startService()
    }

    fun playDownloaded(content: DownloadedArticle, chapter: Int = 0, paragraph: Int = 0, resumeSaved: Boolean = false) {
        val article = content.article
        val current = active
        if (resumeSaved && current?.downloadOnly == true && current.article == article &&
            current.voice == content.voice && current.segmentLength == content.segmentLength &&
            state.value.problem == null && completed !== current) {
            if (!state.value.playRequested) togglePlayback()
            return
        }
        val saved = if (resumeSaved) savedPosition(Bookmark.idFor(article), article) else null
        // A different voice or segmentation still shares the paragraph, but its audio offset is different.
        val position = saved?.let {
            if (it.voiceId == content.voice.id && it.segmentLength == content.segmentLength) it
            else it.copy(part = -1, offsetMs = 0, positionMs = 0)
        }
        playArticle(article, position?.chapter ?: chapter, position?.paragraph ?: paragraph, content.voice,
            content.segmentLength, downloadOnly = true, savedPosition = position)
    }

    fun preferredDownloadVoice(article: ReadableArticle): Voice =
        active?.takeIf { it.article == article }?.voice ?: voicePreferences.defaultVoice

    fun readFromOriginal(
        article: ReadableArticle, chapter: Int, paragraph: Int, download: DownloadedArticle? = null,
        resumeSaved: Boolean = false,
    ) {
        val translated = active?.translation?.takeIf { it.original == article }
        if (translated != null) {
            checkpoint()
            cancelPageTurn()
            val origin = translated.origin
            if (origin.downloadOnly) {
                playDownloaded(DownloadedArticle(article, origin.voice, origin.segmentLength), chapter, paragraph, resumeSaved)
            } else {
                val saved = if (resumeSaved) savedPosition(origin.bookmarkId, article) else null
                val position = saved ?: Bookmark(origin.bookmarkId, article.title, article.sourceUrl, "", chapter, paragraph,
                    -1, 0, 0, origin.voice.id, state.value.speed, 0, segmentLength = origin.segmentLength)
                val queueId = origin.queueId?.takeIf { id -> queue.value.any { it.id == id } }
                restore(position, article, queueId)
            }
            return
        }
        if (download != null) {
            playDownloaded(download, chapter, paragraph)
            return
        }
        val current = active?.takeIf { it.article == article }
        playArticle(article, chapter, paragraph, current?.voice ?: voicePreferences.defaultVoice,
            current?.segmentLength ?: segmentLength.value, current?.downloadOnly ?: false)
    }

    fun playTranslation(
        plan: FullTranslationPlan, article: ReadableArticle, chapter: Int, paragraph: Int,
        alignPlayback: Boolean, download: DownloadedArticle? = null,
        resumeSaved: Boolean = false,
    ) {
        queueRequest?.cancel()
        val old = active
        val current = state.value
        val sameSource = current.article == plan.article
        val origin = old?.translation?.origin?.takeIf { sameSource }
            ?: old?.takeIf { sameSource }?.let {
                OriginalPlayback(it.bookmarkId, it.voice, it.segmentLength, it.queueId, it.downloadOnly)
            }
            ?: OriginalPlayback(Bookmark.idFor(plan.article), download?.voice ?: voicePreferences.defaultVoice,
                download?.segmentLength ?: segmentLength.value, downloadOnly = download != null)
        val translation = TranslationPlayback(plan.trackId, plan.article, plan.chapter, origin)
        val followCurrent = alignPlayback && sameSource && (plan.chapter == null || current.chapterIndex == plan.chapter)
        val initialChapter = translation.translatedChapter(if (followCurrent) current.chapterIndex else chapter)
        val initialParagraph = if (followCurrent) current.paragraphIndex else paragraph
        val length = old?.segmentLength?.takeIf { old.translation?.id == translation.id } ?: segmentLength.value
        val saved = if (resumeSaved || alignPlayback && !followCurrent) savedPosition(translation.id, article) else null
        checkpoint()
        if (!sameSource) {
            resetPageChain(plan.article)
            readingTab = null
        } else cancelPageTurn()
        showArticle(plan.article)
        if (resumeSaved && saved != null) setRestoredSpeed(saved.speed)
        startChapter(article, saved?.chapter ?: initialChapter, saved?.paragraph ?: initialParagraph,
            saved?.voiceId?.let(Voice::fromId) ?: Voice.AzureXiaoxiao,
            translation.id, saved, segmentLength = saved?.segmentLength ?: length, translation = translation)
        startService()
    }

    fun selectChapter(index: Int) {
        val translatedReading = active?.takeIf { it.translation != null }
        if (translatedReading != null) {
            val track = checkNotNull(translatedReading.translation)
            if (track.chapter != null && index != track.chapter) return
            checkpoint()
            cancelPageTurn()
            startChapter(translatedReading.article, track.translatedChapter(index), 0, translatedReading.voice,
                track.id, segmentLength = translatedReading.segmentLength, translation = track)
            startService()
            return
        }
        val current = state.value
        val article = current.article ?: return
        if (index in article.chapters.indices) {
            checkpoint()
            cancelPageTurn()
            startChapter(article, index, 0, current.voice, current.bookmarkId ?: Bookmark.idFor(article),
                segmentLength = active?.segmentLength ?: segmentLength.value, queueId = active?.queueId,
                downloadOnly = active?.downloadOnly == true)
            startService()
        }
    }

    fun selectVoice(voice: Voice) {
        val reading = active ?: return
        if (state.value.voice == voice) return
        cancelPageTurn()
        val offset = player.currentMediaItemIndex.coerceIn(0, packets.lastIndex.coerceAtLeast(0))
        val fraction = packets.getOrNull(offset)?.let { player.currentPosition.toDouble() / it.durationMs } ?: 0.0
        val next = reading.copy(
            first = (reading.first + offset).coerceAtMost(reading.parts.lastIndex),
            voice = voice,
            downloadOnly = false,
            azureRecovery = AzurePartRecovery(),
            file = cacheFile(),
            initialFraction = fraction.coerceIn(0.0, 1.0),
            initialOffsetMs = 0,
            positionBase = reading.positionBase + (packets.getOrNull(offset)?.startMs ?: 0L),
        )
        val autoplay = state.value.playRequested ||
            (reading.translation != null && voice.isOffline && state.value.azureProblem != null)
        begin(next, autoplay)
        if (state.value.playRequested) startService()
        checkpoint()
    }

    fun clearAzurePlayback() {
        if (active?.voice?.isOffline != false) return
        pause()
        writer?.cancel()
        mutableState.update { it.copy(generating = false) }
    }

    fun setSpeed(speed: Float) {
        val adjusted = speed.coerceIn(0.8f, 2.5f)
        player.setPlaybackSpeed(adjusted)
        mutableState.update { it.copy(speed = adjusted) }
        checkpoint()
    }

    fun togglePlayback() {
        val reading = active ?: return
        val current = state.value
        if (current.playRequested) {
            pause()
            return
        }
        if (current.problem == ReadingProblem.Queue) {
            playQueued(null)
            return
        }
        if (current.problem == ReadingProblem.NextPage || current.problem == ReadingProblem.PixivSeries) return
        if (current.problem == ReadingProblem.Synthesis && current.azureProblem != null) {
            reading.azureRecovery.reset()
            mutableState.update { it.copy(problem = null, azureProblem = null, azureHttpStatus = null,
                azureFailureDetail = null, azureConsecutiveFailure = false) }
            launchWriter(reading)
            player.play()
            refresh()
            startService()
            return
        }
        if (current.problem != null) {
            val index = player.currentMediaItemIndex.coerceIn(0, packets.lastIndex.coerceAtLeast(0))
            begin(reading.copy(file = cacheFile(), first = reading.first + index,
                initialFraction = 0.0, initialOffsetMs = player.currentPosition,
                positionBase = reading.positionBase + (packets.getOrNull(index)?.startMs ?: 0L)), autoplay = true)
            startService()
            return
        }
        if (sleepAtChapterEnd && player.playbackState == Player.STATE_ENDED && canAdvance(reading)) {
            sleepAtChapterEnd = false
            completed = null
            player.play()
            refresh()
            startService()
            return
        }
        if (player.playbackState == Player.STATE_ENDED && current.readyParts == current.totalParts) {
            cancelPageTurn()
            completed = null
            player.seekTo(0, 0)
        }
        sleepAtChapterEnd = false
        player.play()
        if (!current.generating && current.readyParts < current.totalParts) launchWriter(reading)
        refresh()
        startService()
    }

    fun setMixAudio(enabled: Boolean) {
        mutableMix.value = enabled
        player.setAudioAttributes(attributes, !enabled)
        settings.edit { putBoolean("mix_audio", enabled) }
        if (enabled && isCallMode(audioManager.mode)) pause()
    }

    fun toggleMuted() {
        val mute = !muted.value
        mutableMuted.value = mute
        updateVolume()
        settings.edit { putBoolean("muted", mute) }
    }

    fun setSubtitleSize(size: Int) {
        settings.edit { putInt(SubtitleSettings.SIZE, size.coerceIn(SubtitleSettings.sizes)) }
    }

    fun setSubtitlesLocked(locked: Boolean) {
        settings.edit { putBoolean(SubtitleSettings.LOCKED, locked) }
    }

    fun setSubtitleColor(color: SubtitleColor) {
        settings.edit { putString(SubtitleSettings.COLOR, color.name) }
    }

    fun setSleepTimer(minutes: Int, extend: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val base = if (extend) sleepDeadlineMs.coerceAtLeast(now) else now
        sleepDeadlineMs = (base + minutes.coerceIn(SleepTimer.durationMinutes) * SleepTimer.minuteMs)
            .coerceAtMost(now + SleepTimer.durationMinutes.last * SleepTimer.minuteMs)
        updateSleepTimer()
    }

    fun sleepAfterChapter() {
        cancelSleepTimer()
        if (pageTurn?.isActive == true) {
            pause()
            sleepAtChapterEnd = true
        } else {
            mutableSleepTimer.value = SleepTimer.ChapterEnd
        }
    }

    fun cancelSleepTimer() {
        sleepDeadlineMs = 0L
        mutableSleepTimer.value = null
        sleepGain = 1f
        updateVolume()
    }

    internal fun updateSleepTimer(nowMs: Long = SystemClock.elapsedRealtime()) {
        if (sleepDeadlineMs == 0L) return
        val remaining = sleepDeadlineMs - nowMs
        if (remaining <= 0L) {
            pause()
            cancelSleepTimer()
        } else {
            val gain = (remaining.toFloat() / SleepTimer.fadeMs).coerceAtMost(1f)
            if (gain != sleepGain) {
                sleepGain = gain
                updateVolume()
            }
            val seconds = (remaining + 999) / 1_000
            mutableSleepTimer.value = SleepTimer.Countdown(seconds * 1_000)
        }
    }

    private fun updateVolume() {
        player.volume = if (muted.value) 0f else sleepGain
    }

    @RequiresApi(31)
    private fun registerCallListener(): () -> Unit {
        val listener = AudioManager.OnModeChangedListener { mode ->
            if (isCallMode(mode) && player.playWhenReady) pause()
        }
        audioManager.addOnModeChangedListener(application.mainExecutor, listener)
        return { audioManager.removeOnModeChangedListener(listener) }
    }

    private fun isCallMode(mode: Int) =
        mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION

    fun pause() {
        cancelPageTurn()
        player.pause()
        refresh()
        checkpoint()
    }

    suspend fun pauseForPreview() {
        pause()
        val currentWriter = writer
        mutableState.update { it.copy(generating = false) }
        currentWriter?.cancelAndJoin()
        refresh()
    }

    fun seekBy(deltaMs: Long) {
        refresh()
        seekTo(state.value.positionMs + deltaMs)
    }

    fun seekTo(positionMs: Long) {
        val duration = state.value.readyDurationMs
        if (packets.isEmpty() || duration <= 0) return
        val target = positionMs.coerceIn(0, duration - 1)
        val index = packets.indexOfLast { it.startMs <= target }.coerceAtLeast(0)
        player.seekTo(index, target - packets[index].startMs)
        refresh()
        checkpoint()
    }

    private fun startChapter(
        article: ReadableArticle,
        chapter: Int,
        paragraph: Int,
        voice: Voice,
        bookmarkId: String,
        saved: Bookmark? = null,
        segmentLength: Int = saved?.segmentLength ?: this.segmentLength.value,
        queueId: String? = null,
        downloadOnly: Boolean = false,
        azureRecovery: AzurePartRecovery = AzurePartRecovery(),
        translation: TranslationPlayback? = null,
    ) {
        val parts = article.chapters.getOrNull(chapter)?.paragraphs?.flatMapIndexed { index, text ->
            chapterParts(index, text, segmentLength)
        }.orEmpty()
        if (parts.isEmpty()) return
        val first = saved?.part?.takeIf { it in parts.indices && parts[it].paragraph == paragraph }
            ?: parts.indexOfFirst { it.paragraph >= paragraph }.coerceAtLeast(0)
        begin(Reading(article, chapter, parts, first, voice, cacheFile(), bookmarkId, segmentLength, queueId,
            initialOffsetMs = saved?.offsetMs ?: 0L,
            positionBase = saved?.let { (it.positionMs - it.offsetMs).coerceAtLeast(0) } ?: 0L,
            downloadOnly = downloadOnly, azureRecovery = azureRecovery, translation = translation),
            autoplay = true)
    }

    private fun begin(reading: Reading, autoplay: Boolean) {
        sleepAtChapterEnd = false
        player.stop()
        player.clearMediaItems()
        retire()
        packets.clear()
        active = reading
        completed = null
        mutableState.value = ReadingState(
            article = reading.translation?.original ?: reading.article,
            bookmarkId = reading.bookmarkId,
            queueEntryId = reading.queueId,
            chapterIndex = reading.translation?.originalChapter(reading.chapter) ?: reading.chapter,
            translationId = reading.translation?.id,
            translationChapter = reading.translation?.chapter,
            voice = reading.voice,
            speed = state.value.speed,
            totalParts = reading.parts.size - reading.first,
            estimatedTotalMs = estimatedTotal(reading),
            paragraphIndex = reading.parts[reading.first].paragraph,
            sentenceRange = reading.parts[reading.first].sentences.first().range,
        )
        player.playWhenReady = autoplay
        launchWriter(reading)
        refresh()
        checkpoint()
    }

    private fun launchWriter(reading: Reading) {
        val previous = writer
        val startPart = reading.first + packets.size
        val startByte = packets.lastOrNull()?.endByte ?: 0
        if (startPart !in reading.parts.indices) return
        mutableState.update { it.copy(generating = true) }
        writer = viewModelScope.launch {
            try {
                previous?.join()
                val synthesizer = (application as ElainaApplication).speech
                withContext(Dispatchers.IO) {
                    val translationCache = reading.translation?.let { SpeechAudioCache(application, AudioCacheTrack.Translation) }
                    val archiveId = if (reading.voice.isOffline) null else AzureDownloads.key(
                        reading.article, reading.encodedArticle, reading.voice, reading.segmentLength)
                    RandomAccessFile(reading.file, "rw").use { output ->
                        output.seek(startByte)
                        for (partIndex in startPart until reading.parts.size) {
                            val requestedPart = partIndex - reading.first
                            if (synthesizer === AppSpeech) {
                                while (!withContext(Dispatchers.Main.immediate) { canPrefetch(reading, requestedPart) }) {
                                    delay(250)
                                }
                            }
                            val part = reading.parts[partIndex]
                            suspend fun synthesize(text: String): SpeechAudio {
                                if (synthesizer === AppSpeech && reading.voice.isOffline) {
                                    while (!withContext(Dispatchers.Main.immediate) { canPrefetch(reading, requestedPart) }) {
                                        delay(250)
                                    }
                                }
                                suspend fun generate() =
                                    SpeechSynthesis.synthesize(application, text, reading.voice, synthesizer, reading.segmentLength)
                                return if (translationCache == null || synthesizer !== AppSpeech) generate()
                                else translationCache.getOrSynthesize(reading.voice, reading.segmentLength, text, ::generate)
                            }

                            val (audio, cues) = if (reading.voice.isOffline) {
                                synthesizeOfflinePart(part, ::synthesize) { sentence, error ->
                                    if (reading.translation != null) throw error
                                    val notice = MatchaNotice(part.paragraph + 1, sentence + 1, error.reason)
                                    android.util.Log.w("MatchaSpeech",
                                        "Skipped paragraph ${notice.paragraph}, sentence ${notice.sentence}: ${notice.reason}")
                                    withContext(Dispatchers.Main.immediate) {
                                        if (active === reading) mutableState.update { it.copy(matchaNotice = notice) }
                                    }
                                }
                            } else {
                                var spoken = part.text.codePoints().anyMatch(Character::isLetterOrDigit)
                                val audio = reading.azureRecovery.synthesize(
                                    part.text,
                                    wait = { waitMs ->
                                        delay(waitMs)
                                        while (!withContext(Dispatchers.Main.immediate) { canPrefetch(reading, requestedPart) }) {
                                            delay(250)
                                        }
                                    },
                                    onSkipped = { error ->
                                        spoken = false
                                        android.util.Log.w("AzurePlayback",
                                            "Skipped segment ${partIndex + 1}: reason=${error.reason}, status=${error.httpStatus}, detail=${error.detail}")
                                        withContext(Dispatchers.Main.immediate) {
                                            if (active === reading) mutableState.update {
                                                it.copy(azureSkipNotice = AzureSkipNotice(partIndex + 1, error))
                                            }
                                        }
                                    },
                                ) {
                                    downloads.audio(checkNotNull(archiveId), reading.chapter, partIndex)
                                        ?: if (reading.downloadOnly) throw IOException("Downloaded audio unavailable")
                                        else synthesize(part.text)
                                }
                                audio to estimatedSentenceCues(part, audio.durationMs, part.text.takeIf { spoken })
                            }
                            val bytes = audio.toWavBytes()
                            val offset = output.filePointer
                            output.write(bytes)
                            withContext(Dispatchers.Main.immediate) {
                                if (active === reading) append(reading, offset, bytes.size.toLong(), audio.durationMs, cues)
                            }
                        }
                    }
                }
                if (active === reading) {
                    mutableState.update { it.copy(generating = false) }
                    refresh()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: com.elainalisten.tts.MatchaPackMissingException) {
                if (active === reading) {
                    mutableState.update { it.copy(matchaEngineFailed = true) }
                    failSynthesis()
                }
            } catch (error: AzureSpeechException) {
                if (active === reading) failSynthesis(error, reading.azureRecovery.consecutiveFailures >= 3)
            } catch (error: MatchaEngineException) {
                android.util.Log.w("MatchaSpeech", "Offline engine unavailable: ${error.cause?.javaClass?.simpleName}")
                if (active === reading) {
                    mutableState.update { it.copy(matchaEngineFailed = true) }
                    failSynthesis()
                }
            } catch (error: Exception) {
                if (active === reading) failSynthesis()
            } catch (error: LinkageError) {
                if (active === reading) failSynthesis()
            }
        }
    }

    private suspend fun synthesizeOfflinePart(
        part: Part,
        synthesize: suspend (String) -> SpeechAudio,
        onSkipped: suspend (Int, MatchaSentenceException) -> Unit,
    ): Pair<SpeechAudio, List<SentenceCue>> {
        val clips = part.sentences.map { sentence ->
            if (sentence.text.codePoints().noneMatch(Character::isLetterOrDigit)) null
            else try {
                synthesize(sentence.text)
            } catch (error: MatchaSentenceException) {
                onSkipped(sentence.index, error)
                null
            }
        }
        val sampleRate = clips.firstNotNullOfOrNull { it?.sampleRateHz } ?: MatchaSpeech.sampleRateHz
        val sizes = clips.mapIndexed { index, clip ->
            clip?.samples?.size ?: (SpeechText.estimateMs(part.sentences[index].text)
                .coerceIn(100, 300) * sampleRate / 1_000).toInt()
        }
        val samples = FloatArray(sizes.sum())
        var offsetSamples = 0
        val cues = clips.mapIndexed { index, clip ->
            val sentence = part.sentences[index]
            val cue = SentenceCue(offsetSamples * 1_000L / sampleRate, sentence.range, sentence.text.takeIf { clip != null })
            if (clip != null) {
                check(sampleRate == clip.sampleRateHz)
                clip.samples.copyInto(samples, offsetSamples)
            }
            offsetSamples += sizes[index]
            cue
        }
        return SpeechAudio(samples, sampleRate) to cues
    }

    private fun estimatedSentenceCues(part: Part, durationMs: Long, subtitle: String?): List<SentenceCue> {
        val weights = part.sentences.map { SpeechText.estimateMs(it.text).coerceAtLeast(1) }
        val total = weights.sum()
        var elapsedWeight = 0L
        return part.sentences.mapIndexed { index, sentence ->
            SentenceCue(durationMs * elapsedWeight / total, sentence.range, subtitle)
                .also { elapsedWeight += weights[index] }
        }
    }

    private val SpeechAudio.durationMs: Long
        get() = (samples.size * 1_000L / sampleRateHz).coerceAtLeast(1)

    private fun canPrefetch(reading: Reading, part: Int): Boolean =
        active === reading && player.playWhenReady && part <= player.currentMediaItemIndex + 1

    private fun append(reading: Reading, offset: Long, bytes: Long, duration: Long, cues: List<SentenceCue>) {
        val index = packets.size
        val wasWaiting = index > 0 && player.playbackState == Player.STATE_ENDED
        val start = state.value.readyDurationMs
        packets += Packet(start, duration, offset + bytes, cues)
        mutableState.update { it.copy(readyParts = index + 1, readyDurationMs = start + duration,
            estimatedTotalMs = estimatedTotal(reading)) }
        val metadata = MediaMetadata.Builder().setTitle(reading.article.title)
            .setArtist(reading.article.chapters[reading.chapter].title).build()
        player.addMediaSource(wavMediaSource(reading.file, offset, bytes, metadata))
        if (index == 0) {
            val initial = if (reading.initialFraction > 0) (duration * reading.initialFraction).toLong()
                else reading.initialOffsetMs
            if (initial > 0) player.seekTo(0, initial.coerceAtMost(duration - 1))
            player.prepare()
        } else if (wasWaiting) {
            player.seekTo(index, 0)
        }
        refresh()
    }

    private fun refresh() {
        val reading = active ?: return
        val index = player.currentMediaItemIndex.coerceIn(0, packets.lastIndex.coerceAtLeast(0))
        val part = reading.parts[reading.first + index]
        val packet = packets.getOrNull(index)
        val offset = player.currentPosition.coerceIn(0L, packet?.durationMs ?: 0L)
        val position = (packet?.startMs ?: 0L) + offset
        val cueIndex = packet?.cues?.indexOfLast { it.startMs <= offset } ?: -1
        val cue = packet?.cues?.getOrNull(cueIndex)
        val nextCue = packet?.cues?.getOrNull(cueIndex + 1)
        val sentence = cue?.range ?: part.sentences.first().range
        val sentenceEnd = packet?.let { nextCue?.startMs ?: it.durationMs }
        val progress = if (cue?.subtitle != null && sentenceEnd != null && sentenceEnd > cue.startMs) {
            ((offset - cue.startMs).toFloat() / (sentenceEnd - cue.startMs)).coerceIn(0f, 1f)
        } else null
        val slice = part.sentences.getOrNull(cueIndex)
        val spokenText = slice?.text.orEmpty()
        val subtitleReady = cue != null && player.playbackState == Player.STATE_READY
        val nextSubtitle = when {
            !subtitleReady -> null
            nextCue != null -> part.sentences.getOrNull(cueIndex + 1)?.text
                .takeUnless { nextCue.subtitle.isNullOrBlank() }
            else -> packets.getOrNull(index + 1)?.cues?.firstOrNull()?.subtitle
                ?.takeUnless(String::isBlank)?.let {
                    reading.parts.getOrNull(reading.first + index + 1)?.sentences?.firstOrNull()?.text
                }
        }
        val characterCount = spokenText.codePointCount(0, spokenText.length)
        val readCount = ((progress ?: 0f) * characterCount).toInt()
        val readEnd = spokenText.offsetByCodePoints(0, readCount)
        val currentCharacter = if (slice != null && progress != null && characterCount > 0) {
            slice.textStart + spokenText.offsetByCodePoints(0, readCount.coerceAtMost(characterCount - 1))
        } else null
        mutableState.update { current ->
            current.copy(
                positionMs = position,
                paragraphIndex = part.paragraph,
                sentenceRange = sentence,
                sentenceProgress = progress,
                currentCharacter = currentCharacter,
                subtitle = spokenText.takeIf { subtitleReady && cue.subtitle != null },
                subtitleNext = nextSubtitle,
                subtitleReadEnd = readEnd,
                playing = player.isPlaying,
                playRequested = player.playWhenReady &&
                    (player.playbackState != Player.STATE_ENDED || current.generating || current.turningPage),
            )
        }
        advanceIfFinished(reading)
    }

    fun setSegmentLength(length: Int) {
        val adjusted = length.coerceIn(SpeechText.segmentLengths)
        mutableSegmentLength.value = adjusted
        settings.edit { putInt("segment_length", adjusted) }
    }

    private fun estimatedTotal(reading: Reading): Long {
        val audio = packets.lastOrNull()?.let { it.startMs + it.durationMs } ?: 0L
        val modeled = reading.durationPrefix[reading.first + packets.size] - reading.durationPrefix[reading.first]
        val remaining = reading.durationPrefix.last() - reading.durationPrefix[reading.first]
        val scale = if (modeled > 0) (audio.toDouble() / modeled).coerceIn(0.5, 2.0) else 1.0
        val later = if (hasNextChapter(reading)) reading.laterChaptersMs else 0L
        return (audio + (remaining - modeled + later) * scale).toLong().coerceAtLeast(1L)
    }

    fun setAutomatic(enabled: Boolean) {
        mutableAutomatic.value = enabled
        settings.edit { putBoolean("automatic", enabled) }
        if (!enabled) cancelPageTurn()
        active?.let { item -> mutableState.update { it.copy(estimatedTotalMs = estimatedTotal(item)) } }
        refresh()
    }

    fun setSeriesAutomatic(enabled: Boolean) {
        mutableSeriesAutomatic.value = enabled
        settings.edit { putBoolean("pixiv_series_automatic", enabled) }
    }

    private fun resetPageChain(article: ReadableArticle) {
        cancelPageTurn()
        followAllowed = true
        visitedPages.clear()
        spokenContent.clear()
        article.sourceUrl?.takeIf(WebAddress::isAllowed)?.let { visitedPages += WebAddress.pageId(it) }
        spokenContent += PageContent.hash(article)
        pagesRead = 1
    }

    private fun hasNextChapter(reading: Reading): Boolean =
        reading.chapter + 1 in reading.article.chapters.indices &&
            (automatic.value || reading.queueId != null || reading.article.pixivFull || reading.downloadOnly ||
                reading.translation != null)

    private fun hasNextWebPage(article: ReadableArticle): Boolean {
        val page = article.pagination
        return automatic.value && followAllowed && article.sourceUrl != null &&
            page?.atEnd != true && (article.nextPageUrl != null || page?.hasControl == true || page?.current != null)
    }

    private fun nextSeriesNovel(reading: Reading): String? = reading.article.pixivSeries?.nextNovelId
        ?.takeIf { seriesAutomatic.value && reading.queueId == null && followAllowed }

    private fun canAdvance(reading: Reading): Boolean =
        hasNextChapter(reading) || reading.translation == null && !reading.downloadOnly &&
            (hasNextWebPage(reading.article) || reading.queueId != null || nextSeriesNovel(reading) != null)

    private fun advanceIfFinished(reading: Reading) {
        val current = state.value
        if (completed === reading || current.problem != null || current.generating || current.readyParts == 0 ||
            current.readyParts != current.totalParts || !player.playWhenReady ||
            player.playbackState != Player.STATE_ENDED
        ) return
        completed = reading
        checkpoint()
        if (sleepTimer.value == SleepTimer.ChapterEnd) {
            sleepAtChapterEnd = true
            cancelSleepTimer()
            pause()
            return
        }
        if (!canAdvance(reading)) return
        mutableState.update { it.copy(turningPage = true, playRequested = true) }
        pageTurn = viewModelScope.launch {
            delay(1_000)
            if (active !== reading || !player.playWhenReady) return@launch
            when {
                hasNextChapter(reading) -> {
                    pageTurn = null
                    startChapter(reading.article, reading.chapter + 1, 0, reading.voice, reading.bookmarkId,
                        segmentLength = reading.segmentLength, queueId = reading.queueId,
                        downloadOnly = reading.downloadOnly, azureRecovery = reading.azureRecovery, translation = reading.translation)
                }
                hasNextWebPage(reading.article) -> advanceWebPage(reading)
                reading.queueId != null -> advanceQueue(reading.queueId)
                else -> {
                    val id = nextSeriesNovel(reading)
                    if (id == null) stopTransition() else advanceSeries(reading, id)
                }
            }
        }
    }

    private suspend fun advanceWebPage(reading: Reading) {
        val article = reading.article
        val source = checkNotNull(article.sourceUrl)
        val next = article.nextPageUrl
        val result = try {
            val tab = readingTab
            val fallback = application.getString(R.string.article_title)
            when {
                tab == null || pagesRead >= maxWebPages -> null
                next == null -> tab.loadSimulatedNextPage(article, fallback)
                WebAddress.pageId(next) in visitedPages -> null
                else -> tab.loadNextPage(source, next)?.let { snapshot ->
                    withContext(Dispatchers.Default) { ArticleExtractor.extract(snapshot, fallback) }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val hash = result?.let { withContext(Dispatchers.Default) { PageContent.hash(it) } }
        if (result == null || hash == null || !spokenContent.add(hash)) {
            stopTransition(ReadingProblem.NextPage)
            return
        }
        val nextSource = result.sourceUrl
        if (nextSource != null) visitedPages += WebAddress.pageId(nextSource)
        pagesRead++
        reading.queueId?.let { queueId ->
            bookmarkWrite.withLock {
                queueDao.writeSnapshot(queueId, result.title, nextSource, Bookmark.encodeArticle(result), result.characterCount)
            }
        }
        pageTurn = null
        showArticle(result)
        startChapter(result, 0, 0, reading.voice, reading.bookmarkId,
            segmentLength = reading.segmentLength, queueId = reading.queueId, azureRecovery = reading.azureRecovery)
    }

    private fun stopTransition(problem: ReadingProblem? = null) {
        pageTurn = null
        player.pause()
        mutableState.update { it.copy(turningPage = false, problem = problem) }
        refresh()
    }

    private suspend fun advanceSeries(reading: Reading, id: String) {
        val url = PixivNovel.url(id)
        val result = if (WebAddress.pageId(url) in visitedPages) null else loadPixiv(id)
        if (!seriesAutomatic.value) {
            stopTransition()
        } else if (result == null) {
            stopTransition(ReadingProblem.PixivSeries)
        } else {
            visitedPages += WebAddress.pageId(url)
            pageTurn = null
            showArticle(result)
            startChapter(result, 0, 0, reading.voice, Bookmark.idFor(result), segmentLength = reading.segmentLength,
                azureRecovery = reading.azureRecovery)
        }
    }

    private suspend fun advanceQueue(id: String) {
        val next = bookmarkWrite.withLock {
            queueDao.complete(id)
            queueDao.nextPending(id)
        }
        if (next == null) {
            stopTransition()
        } else if (!startQueued(next)) {
            stopTransition(ReadingProblem.Queue)
        }
    }

    private fun cancelPageTurn() {
        pageTurn?.cancel()
        pageTurn = null
        if (state.value.turningPage) mutableState.update { it.copy(turningPage = false) }
    }

    private fun startService() {
        if (state.value.playRequested) PlaybackService.prepare(application)
    }

    fun saveBookmark(article: ReadableArticle) {
        if (article.incomplete) return
        viewModelScope.launch { putBookmark(article) }
    }

    suspend fun putBookmark(article: ReadableArticle): String {
        require(!article.incomplete)
        val item = if (active?.article == article) currentBookmark() else null
        val bookmark = item ?: Bookmark(
            Bookmark.idFor(article), article.title, article.sourceUrl,
            withContext(Dispatchers.Default) { Bookmark.encodeArticle(article) },
            0, 0, 0, 0, 0, voicePreferences.defaultVoice.id, state.value.speed, System.currentTimeMillis(),
            segmentLength = segmentLength.value, characterCount = article.characterCount,
        )
        val cover = libraryCover(article.sourceUrl)
        return bookmarkWrite.withLock {
            val existing = findExistingBookmark(bookmark.id, bookmark.url)
            if (item != null || existing == null || (article.pixivFull && !existing.hasFullPixiv())) {
                val content = if (item == null && existing != null) existing.copy(
                    title = bookmark.title, url = bookmark.url, article = bookmark.article,
                    characterCount = bookmark.characterCount,
                ) else bookmark
                bookmarkDao.insert(content.copy(id = existing?.id ?: bookmark.id, folderId = existing?.folderId,
                    displayName = existing?.displayName, completed = content.completed || existing?.completed == true,
                    coverUrl = existing?.coverUrl ?: cover?.coverUrl,
                    coverAttemptedAt = existing?.coverAttemptedAt ?: cover?.coverAttemptedAt))
            }
            existing?.id ?: bookmark.id
        }
    }

    fun backfillLibraryCovers() {
        if (coverBackfill?.isActive == true) return
        coverBackfill = viewModelScope.launch {
            for (source in bookmarkDao.savedCoverSources()) {
                if (coverImages.savedCover(source) != null) continue
                libraryCover(source, repair = true)
                delay(100)
            }
        }
    }

    fun refreshLibraryCover(source: String) {
        viewModelScope.launch { libraryCover(source, refresh = true) }
    }

    suspend fun previewCover(source: String): LibraryCover {
        val cached = bookmarkDao.findCover(source)
        if (coverImages.savedCover(source) != null) return cached ?: LibraryCover(null, null)
        return cached?.takeIf { it.coverUrl != null || (it.coverAttemptedAt ?: 0) > coverRetryBefore() }
            ?: resolveCover(source)
    }

    private fun coverRetryBefore() = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)

    private suspend fun libraryCover(source: String?, refresh: Boolean = false, repair: Boolean = false): LibraryCover? {
        if (source == null) return null
        return coverLookup.withLock {
            val cached = bookmarkDao.findCover(source)?.takeIf {
                !refresh && (it.coverUrl != null || (it.coverAttemptedAt ?: 0) > coverRetryBefore())
            }
            val existingFile = cached?.coverUrl?.let { coverImages.persist(source, it, cached.coverAttemptedAt) }
            val cover = if (cached != null && (cached.coverUrl == null || existingFile != null || !repair)) {
                cached
            } else resolveCover(source)
            if (cover !== cached) cover.coverUrl?.let { coverImages.persist(source, it, cover.coverAttemptedAt) }
            val attemptedAt = checkNotNull(cover.coverAttemptedAt)
            bookmarkWrite.withLock {
                database.withTransaction {
                    bookmarkDao.updateCover(source, cover.coverUrl, attemptedAt)
                    bookmarkDao.updateFavoriteCover(source, cover.coverUrl, attemptedAt)
                    queueDao.updateCover(source, cover.coverUrl, attemptedAt)
                }
            }
            cover
        }
    }

    private suspend fun resolveCover(source: String): LibraryCover {
        val attemptedAt = System.currentTimeMillis()
        val cover = if (!WebAddress.isAllowed(source)) null else withTimeoutOrNull(8_000) {
            val tabs = (application as ElainaApplication).tabs.items
            val id = PixivNovel.novelId(source)
            val canLoad: suspend (String) -> Boolean = { coverImages.load(it, attemptedAt) }
            if (id == null) {
                val url = tabs.firstOrNull { it.state.url.substringBefore('#') == source.substringBefore('#') }
                    ?.readOpenGraphCover(source) ?: fetchOpenGraphCover(source)
                url?.takeIf { canLoad(it) }
            } else {
                val detail = tabs.firstOrNull { PixivNovel.novelId(it.state.url) == id && !it.state.loading && it.state.error == null }
                val pixiv = tabs.firstOrNull { PixivNovel.isOrigin(it.state.url) && !it.state.loading && it.state.error == null }
                if (detail != null) detail.readPixivCover(id, canLoad)
                else pixiv?.readPixivCover(id, canLoad)
                    ?: withTemporaryPixiv(PixivNovel.url(id)) { it.readPixivCover(id, canLoad) }
            }
        }
        return LibraryCover(cover, attemptedAt)
    }

    private suspend fun backfillCharacterCounts() {
        while (true) {
            val records = bookmarkDao.missingCharacterCounts()
            if (records.isEmpty()) break
            val counts = records.map { it.id to (runCatching { it.readArticle().characterCount }.getOrDefault(0)) }
            database.withTransaction { counts.forEach { (id, count) -> bookmarkDao.backfillCharacterCount(id, count) } }
        }
        while (true) {
            val records = queueDao.missingCharacterCounts()
            if (records.isEmpty()) break
            val counts = records.map {
                val count = runCatching {
                    Bookmark.decodeArticle(it.snapshotTitle ?: it.title, it.snapshotUrl, checkNotNull(it.snapshot)).characterCount
                }.getOrDefault(0)
                it.id to count
            }
            database.withTransaction { counts.forEach { (id, count) -> queueDao.backfillCharacterCount(id, count) } }
        }
    }

    private suspend fun findExistingBookmark(id: String, url: String?): Bookmark? {
        bookmarkDao.find(id)?.let { return it }
        val novel = PixivNovel.novelId(url) ?: return null
        val legacy = bookmarkDao.pixivKeys().firstOrNull { PixivNovel.novelId(it.url) == novel } ?: return null
        return bookmarkDao.find(legacy.id)
    }

    fun renameBookmark(id: String, displayName: String) {
        val name = displayName.trim().take(200)
        if (name.isBlank()) return
        viewModelScope.launch { bookmarkWrite.withLock { bookmarkDao.rename(id, name) } }
    }

    fun deleteBookmark(id: String) {
        viewModelScope.launch { removeBookmark(id) }
    }

    suspend fun removeBookmark(id: String): Boolean = bookmarkWrite.withLock { bookmarkDao.removeBookmark(id) != 0 }

    fun setBookmarkLiked(bookmark: Bookmark, liked: Boolean) {
        viewModelScope.launch {
            bookmarkWrite.withLock {
                val key = Bookmark.workKey(bookmark.id, bookmark.url)
                if (!liked) {
                    bookmarkDao.unlike(key)
                } else {
                    val current = bookmarkDao.find(bookmark.id)?.takeUnless(Bookmark::isWebsite) ?: return@withLock
                    if (bookmarkDao.findFavorite(key) == null) {
                        bookmarkDao.saveFavorite(FavoriteWork(key,
                            current.copy(likedAt = System.currentTimeMillis())))
                    }
                }
            }
        }
    }

    suspend fun likeSeries(catalog: PixivCatalog): Triple<Int, Int, Int> {
        var added = 0
        var skipped = 0
        var unavailable = 0
        for (entry in catalog.entries.distinctBy(PixivEntry::id)) {
            val url = PixivNovel.url(entry.id)
            val id = Bookmark.idForUrl(url)
            val key = Bookmark.workKey(id, url)
            if (bookmarkDao.findFavorite(key) != null) {
                skipped++
                continue
            }
            val saved = findExistingBookmark(id, url)
            val article = if (saved == null && entry.available) {
                withTimeoutOrNull(30_000) { loadPixiv(entry.id) }?.takeUnless { it.incomplete }
            } else null
            val favorite = saved ?: article?.let {
                val encoded = withContext(Dispatchers.Default) { Bookmark.encodeArticle(it) }
                Bookmark(id, it.title, url, encoded, 0, 0, 0, 0, 0, Voice.default.id, 1f, 0,
                    characterCount = it.characterCount)
            }
            bookmarkWrite.withLock {
                when {
                    bookmarkDao.findFavorite(key) != null -> skipped++
                    favorite == null -> unavailable++
                    else -> {
                        bookmarkDao.saveFavorite(FavoriteWork(key, favorite.copy(likedAt = System.currentTimeMillis())))
                        added++
                    }
                }
            }
        }
        return Triple(added, skipped, unavailable)
    }

    suspend fun findBookmark(id: String): Bookmark? = bookmarkDao.find(id)?.takeUnless(Bookmark::isWebsite)

    suspend fun saveWebsite(url: String, title: String?, icon: String? = null): Boolean {
        val canonical = url.substringBefore('#')
        if (!WebAddress.isAllowed(canonical)) return false
        val item = Bookmark(Bookmark.websiteId(canonical), title?.takeIf(String::isNotBlank) ?: canonical,
            canonical, "", 0, 0, 0, 0, 0, Voice.default.id, 1f, System.currentTimeMillis(),
            isWebsite = true, websiteIcon = icon)
        return bookmarkWrite.withLock {
            if (bookmarkDao.find(item.id) != null) return@withLock false
            bookmarkDao.insert(item)
            true
        }
    }

    fun pinWebsite(site: Bookmark, pinned: Boolean) {
        viewModelScope.launch { bookmarkWrite.withLock { bookmarkDao.pinWebsite(site.id, pinned) } }
    }

    suspend fun setWebsiteIcon(url: String, icon: String) = bookmarkWrite.withLock {
        bookmarkDao.setWebsiteIcon(Bookmark.websiteId(url.substringBefore('#')), icon)
    }

    suspend fun saveFolder(folderId: String?, proposed: String): Boolean = bookmarkWrite.withLock {
        val name = proposed.trim()
        if (name.isEmpty() || name.length > 40 || bookmarkDao.folderNameInUse(name, folderId.orEmpty()) > 0) {
            return@withLock false
        }
        if (folderId == null) {
            bookmarkDao.insertFolder(BookmarkFolder(UUID.randomUUID().toString(), name))
        } else {
            val folder = bookmarkDao.findFolder(folderId) ?: return@withLock false
            bookmarkDao.updateFolder(folder.copy(name = name))
        }
        true
    }

    fun moveBookmark(id: String, folderId: String?) {
        moveBookmarks(listOf(id), folderId)
    }

    fun moveBookmarks(ids: List<String>, folderId: String?) {
        viewModelScope.launch {
            bookmarkWrite.withLock {
                if (folderId == null || bookmarkDao.findFolder(folderId) != null) {
                    database.withTransaction { ids.forEach { bookmarkDao.move(it, folderId) } }
                }
            }
        }
    }

    fun deleteFolder(id: String) {
        viewModelScope.launch { bookmarkWrite.withLock { bookmarkDao.removeFolder(id) } }
    }

    suspend fun listBookmarks(limit: Int, offset: Int): List<Bookmark> = bookmarkDao.list(limit, offset)

    suspend fun addToQueue(article: ReadableArticle): Int {
        if (article.incomplete) return 0
        val entry = withContext(Dispatchers.Default) { QueueEntry.fromArticle(article) }
        val cover = libraryCover(article.sourceUrl)
        return appendNewQueueEntries(listOf(entry.copy(coverUrl = cover?.coverUrl, coverAttemptedAt = cover?.coverAttemptedAt)))
    }

    suspend fun addPixivSeries(id: String, currentArticle: ReadableArticle? = null): Int? {
        val catalog = catalogDao.find(id)?.decode() ?: refreshPixivCatalog(id, currentArticle?.pixivSeries?.title)
            ?: return null
        val currentId = PixivNovel.novelId(currentArticle?.sourceUrl)
        val entries = withContext(Dispatchers.Default) {
            catalog.entries.mapNotNull { item ->
                val url = PixivNovel.url(item.id)
                when {
                    item.id == currentId && currentArticle?.pixivFull == true -> QueueEntry.fromArticle(currentArticle)
                    item.available -> QueueEntry.fromLink(item.title, url)
                    else -> findExistingBookmark(Bookmark.idForUrl(url), url)?.takeIf(Bookmark::hasFullPixiv)
                        ?.let { bookmark -> runCatching(bookmark::readArticle).getOrNull()?.let(QueueEntry::fromArticle) }
                }
            }
        }
        return appendNewQueueEntries(entries)
    }

    private suspend fun appendNewQueueEntries(entries: List<QueueEntry>): Int = bookmarkWrite.withLock {
        val existing = queueDao.ordered().associateBy { Bookmark.workKey(it.id, it.sourceUrl) }
        queueDao.append(entries.map { entry ->
            val previous = existing[Bookmark.workKey(entry.id, entry.sourceUrl)]
            if (previous == null) entry else entry.copy(id = previous.id)
        })
    }

    suspend fun identifyPixivSeries(tab: BrowserSession, novelId: String): PixivSeries? {
        catalogs.value.values.firstOrNull { catalog -> catalog.entries.any { it.id == novelId } }
            ?.let { return PixivSeries(it.id, it.title, null) }
        return tab.readPixivNovel(novelId)?.pixivSeries
    }

    suspend fun refreshPixivCatalog(id: String, title: String? = null): PixivCatalog? {
        val safeId = PixivNovel.validId(id) ?: return null
        val entries = browser.readPixivCatalog(safeId, includeUnavailable = true)
            ?: withTemporaryPixiv(PixivNovel.seriesUrl(safeId)) { it.readPixivCatalog(safeId, includeUnavailable = true) }
        return bookmarkWrite.withLock {
            val previous = catalogDao.find(safeId)?.decode()
            if (entries == null) return@withLock previous
            val name = title?.takeIf(String::isNotBlank) ?: previous?.title
                ?: application.getString(R.string.pixiv_series_fallback, safeId)
            PixivCatalog(safeId, name, entries, previous?.failed.orEmpty()).also { catalogDao.save(it.encode()) }
        }
    }

    suspend fun savePixivSeries(id: String, article: ReadableArticle?, retryId: String? = null): SeriesImportProgress? {
        if (id in mutableSeriesImports.value) return null
        mutableSeriesImports.update { it + (id to SeriesImportProgress(0, 0, 0)) }
        try {
            val catalog = catalogDao.find(id)?.decode() ?: refreshPixivCatalog(id, article?.pixivSeries?.title)
                ?: return null
            val existing = bookmarkDao.pixivKeys().mapNotNull { PixivNovel.novelId(it.url) }.toMutableSet()
            var progress = SeriesImportProgress(catalog.entries.count { it.id in existing }, catalog.entries.size, 0)
            val failures = catalog.failed.toMutableSet()
            mutableSeriesImports.update { it + (id to progress) }
            for (entry in catalog.entries) {
                if (retryId != null && retryId != entry.id) continue
                if (entry.id in existing) {
                    failures.remove(entry.id)
                    continue
                }
                val saved = try {
                    val novel = when {
                        article?.pixivFull == true && PixivNovel.novelId(article.sourceUrl) == entry.id -> article
                        entry.available || retryId != null -> loadPixiv(entry.id)
                        else -> null
                    }
                    if (novel?.pixivFull == true) {
                        putBookmark(novel)
                        true
                    } else false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (saved) {
                    existing += entry.id
                    failures.remove(entry.id)
                    progress = progress.copy(saved = progress.saved + 1, added = progress.added + 1)
                } else failures += entry.id
                catalogDao.failures(id, failures.joinToString(","))
                mutableSeriesImports.update { it + (id to progress) }
            }
            catalogDao.failures(id, failures.joinToString(","))
            return progress
        } finally {
            mutableSeriesImports.update { it - id }
        }
    }

    fun moveQueueEntry(id: String, targetId: String) {
        viewModelScope.launch { bookmarkWrite.withLock { queueDao.moveTo(id, targetId) } }
    }

    fun removeQueueEntry(id: String) {
        if (active?.queueId == id) pause()
        viewModelScope.launch { bookmarkWrite.withLock { queueDao.remove(id) } }
    }

    fun removeQueueWorks(works: Set<String>) {
        viewModelScope.launch {
            bookmarkWrite.withLock {
                val ids = queueDao.ordered().filter { Bookmark.workKey(it.id, it.sourceUrl) in works }.map { it.id }
                if (active?.queueId in ids) pause()
                database.withTransaction { ids.forEach { queueDao.remove(it) } }
            }
        }
    }

    fun removeSavedPixivWorks(works: Set<String>) {
        viewModelScope.launch {
            bookmarkWrite.withLock {
                database.withTransaction {
                    bookmarkDao.pixivKeys().filter { Bookmark.workKey(it.id, it.url) in works }
                        .forEach { bookmarkDao.removeBookmark(it.id) }
                }
            }
        }
    }

    fun removeSavedSeries(seriesId: String, ids: List<String>) {
        viewModelScope.launch {
            bookmarkWrite.withLock {
                database.withTransaction {
                    ids.forEach { bookmarkDao.removeBookmark(it) }
                    catalogDao.failures(seriesId, "")
                }
            }
        }
    }

    fun playQueued(id: String?, onResult: (Boolean) -> Unit = {}) {
        queueRequest?.cancel()
        pause()
        queueRequest = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var success = false
            try {
                success = withTimeoutOrNull(35_000) {
                    val entry = id ?: resumableQueueId()
                    entry != null && startQueued(entry)
                } == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Report open failures through the same UI callback as missing works.
            } finally {
                onResult(success)
            }
        }
    }

    private suspend fun resumableQueueId(): String? {
        val id = queueDao.cursor() ?: return queueDao.firstPending()
        return when (queueDao.find(id)?.completed) {
            false -> id
            true -> queueDao.nextPending(id) ?: queueDao.firstPending()
            null -> queueDao.firstPending()
        }
    }

    private suspend fun startQueued(id: String): Boolean {
        var entry = bookmarkWrite.withLock { queueDao.find(id) } ?: return false
        if (entry.snapshot == null) {
            val source = entry.sourceUrl ?: return false
            val novelId = PixivNovel.novelId(source)
            val article = if (novelId != null) loadPixiv(novelId) else readRecommendedPage(source, entry.title)
            article ?: return false
            val encoded = withContext(Dispatchers.Default) { Bookmark.encodeArticle(article) }
            queueDao.fillSnapshot(id, article.title, article.sourceUrl, encoded, article.characterCount)
            entry = queueDao.find(id) ?: return false
        }
        val voice = active?.voice ?: voicePreferences.defaultVoice
        val original = entry.resumeBookmark(voice, state.value.speed, segmentLength.value) ?: return false
        return bookmarkWrite.withLock {
            val article = runCatching { original.readArticle() }.getOrNull() ?: return@withLock false
            val key = Bookmark.workKey(entry.id, entry.sourceUrl ?: entry.snapshotUrl)
            // A finished work remains marked as heard, but an explicit queue replay starts from the queue's own cursor.
            val shared = progressDao.find(key)?.takeUnless { entry.completed || it.completed }
            val bookmark = shared?.applyTo(original)?.takeIf { validPosition(article, it) } ?: original
            if (article.chapters.getOrNull(bookmark.chapter)?.paragraphs.isNullOrEmpty() ||
                !queueDao.select(id)
            ) return@withLock false
            pageTurn = null
            restore(bookmark, article, id)
            true
        }
    }

    suspend fun queueDownloadSource(entryId: String): ReadableArticle? {
        val entry = queueDao.find(entryId) ?: return null
        val stored = entry.snapshot
        if (stored != null) return withContext(Dispatchers.Default) {
            runCatching { Bookmark.decodeArticle(entry.snapshotTitle ?: entry.title, entry.snapshotUrl, stored) }.getOrNull()
        }
        val source = entry.sourceUrl ?: return null
        val id = PixivNovel.novelId(source)
        return if (id != null) loadPixiv(id) else readRecommendedPage(source, entry.title)
    }

    fun downloadSeries(catalog: PixivCatalog, voice: Voice, length: Int) {
        downloads.startSeries(catalog, voice, length) { id ->
            withContext(Dispatchers.Main.immediate) {
                val saved = bookmarkDao.pixivKeys().firstOrNull { PixivNovel.novelId(it.url) == id }
                    ?.let { bookmarkDao.find(it.id) }
                val local = saved?.let { withContext(Dispatchers.Default) { runCatching(it::readArticle).getOrNull() } }
                local?.takeIf { it.pixivFull && !it.incomplete } ?: loadPixiv(id)
            }
        }
    }

    private suspend fun loadPixiv(id: String): ReadableArticle? {
        for (tab in listOfNotNull(readingTab, browser).distinct()) {
            tab.readPixivNovel(id)?.let { return it }
        }
        return withTemporaryPixiv(PixivNovel.url(id)) { it.readPixivNovel(id) }
    }

    private suspend fun <T> withTemporaryPixiv(url: String, read: suspend (BrowserSession) -> T?): T? {
        val tab = BrowserSession(application)
        try {
            if (!tab.open(url)) return null
            return withTimeoutOrNull(18_000) {
                while (tab.state.loading) delay(100)
                if (tab.state.error == null && PixivNovel.isOrigin(tab.state.url)) read(tab) else null
            }
        } finally {
            tab.close()
        }
    }

    fun restoreResume(draft: ReadingResume, onFailure: () -> Unit = {}): Boolean {
        if (draft.bookmark.id.startsWith("full:")) {
            val saved = draft.bookmark
            val track = runCatching { TranslationPlayback.decodeResume(saved) }.getOrNull() ?: return false
            if (active?.translation?.id == track.id) {
                if (!state.value.playRequested) togglePlayback()
                return true
            }
            val translated = runCatching(saved::readArticle).getOrNull() ?: return false
            if (!validPosition(translated, saved)) return false
            queueRequest?.cancel()
            checkpoint()
            resetPageChain(track.original)
            readingTab = null
            showArticle(track.original)
            val speed = saved.speed.coerceIn(0.8f, 2.5f)
            player.setPlaybackSpeed(speed)
            mutableState.update { it.copy(speed = speed) }
            startChapter(translated, saved.chapter, saved.paragraph, Voice.fromId(saved.voiceId),
                track.id, saved, translation = track)
            startService()
            return true
        }
        if (draft.queueEntryId != null) {
            playQueued(null) { success -> if (!success) onFailure() }
            return true
        }
        return restoreBookmark(draft.bookmark)
    }

    fun restoreBookmark(saved: Bookmark): Boolean {
        queueRequest?.cancel()
        if (saved.isWebsite) return false
        val key = Bookmark.workKey(saved.id, saved.url)
        val reading = active?.takeIf {
            it.translation == null && Bookmark.workKey(it.bookmarkId, it.article.sourceUrl) == key && !it.article.incomplete
        }
        val current = state.value
        val canResume = current.problem == null || current.problem == ReadingProblem.Synthesis && current.azureProblem != null
        val finished = player.playbackState == Player.STATE_ENDED && current.readyParts == current.totalParts
        if (reading != null && reading.queueId == null && canResume && !finished) {
            showArticle(reading.article)
            if (!current.playRequested) togglePlayback()
            return true
        }
        val original = reading?.let { currentBookmark() } ?: saved
        val article = runCatching { original.readArticle() }.getOrNull() ?: return false
        val bookmark = if (reading != null) original else workProgress.value[key]?.applyTo(saved)
            ?.takeIf { validPosition(article, it) } ?: saved
        if (article.chapters.getOrNull(bookmark.chapter)?.paragraphs.isNullOrEmpty()) return false
        checkpoint()
        restore(bookmark, article)
        return true
    }

    private fun validPosition(article: ReadableArticle, bookmark: Bookmark): Boolean =
        article.chapters.getOrNull(bookmark.chapter)?.paragraphs?.getOrNull(bookmark.paragraph) != null

    private fun savedPosition(id: String, article: ReadableArticle): Bookmark? =
        workProgress.value[Bookmark.workKey(id, article.sourceUrl)]?.takeUnless(WorkProgress::completed)?.let {
            Bookmark(id, article.title, article.sourceUrl, "", it.chapter, it.paragraph, it.part, it.offsetMs,
                it.positionMs, it.voiceId, it.speed, it.heardAt, segmentLength = it.segmentLength)
        }?.takeIf { it.hasListeningProgress() && validPosition(article, it) }

    private fun setRestoredSpeed(savedSpeed: Float) {
        val speed = savedSpeed.coerceIn(0.8f, 2.5f)
        player.setPlaybackSpeed(speed)
        mutableState.update { it.copy(speed = speed) }
    }

    private fun restore(bookmark: Bookmark, article: ReadableArticle, queueId: String? = null) {
        resetPageChain(article)
        showArticle(article)
        val voice = Voice.fromId(bookmark.voiceId)
        setRestoredSpeed(bookmark.speed)
        val tabs = (application as ElainaApplication).tabs
        val source = article.sourceUrl
        readingTab = if (source == null) null else tabs.items.firstOrNull { it.state.url == source }
        if (readingTab == null && source != null && (article.nextPageUrl != null || article.pagination?.hasControl == true)) {
            if (browser.state.url.isEmpty() || tabs.add()) {
                readingTab = browser
                browser.open(source)
                followAllowed = true
            }
        }
        startChapter(article, bookmark.chapter, bookmark.paragraph, voice, bookmark.id, bookmark, queueId = queueId)
        startService()
    }

    private fun currentBookmark(): Bookmark? {
        val reading = active ?: return null
        val current = state.value
        val index = player.currentMediaItemIndex.coerceIn(0, packets.lastIndex.coerceAtLeast(0))
        val packet = packets.getOrNull(index)
        val offset = packet?.let { player.currentPosition.coerceIn(0, it.durationMs - 1) } ?: reading.initialOffsetMs
        return Bookmark(reading.bookmarkId, reading.article.title, reading.article.sourceUrl,
            reading.encodedArticle, reading.chapter, reading.parts[reading.first + index].paragraph,
            reading.first + index, offset, reading.positionBase + (packet?.startMs ?: 0L) + offset,
            reading.voice.id, current.speed, System.currentTimeMillis(), segmentLength = reading.segmentLength,
            completed = completed === reading && reading.chapter == reading.article.chapters.lastIndex,
            characterCount = reading.characterCount)
    }

    fun persistProgress() = checkpoint()

    private fun checkpoint() {
        val reading = active ?: return
        val article = reading.article
        val item = currentBookmark() ?: return
        if (player.isPlaying || item.completed) reading.heardAt = System.currentTimeMillis()
        val heardAt = reading.heardAt
        viewModelScope.launch {
            bookmarkWrite.withLock {
                if (reading.translation != null) {
                    database.withTransaction {
                        bookmarkDao.putResume(ReadingResume(bookmark = item.copy(article = reading.encodedResume)))
                        if (heardAt != null) progressDao.checkpoint(WorkProgress.from(item, heardAt))
                    }
                    return@withLock
                }
                val queueId = reading.queueId?.takeIf { queueDao.contains(it) }
                val key = Bookmark.workKey(item.id, item.url)
                database.withTransaction {
                    bookmarkDao.putResume(ReadingResume(bookmark = item, queueEntryId = queueId))
                    if (heardAt != null && !article.incomplete) {
                        progressDao.checkpoint(WorkProgress.from(item, heardAt))
                        if (item.completed && queueId == null) {
                            queueDao.ordered().filter { Bookmark.workKey(it.id, it.sourceUrl) == key }
                                .forEach { queueDao.complete(it.id) }
                        }
                    }
                    if (queueId != null) queueDao.checkpoint(queueId, item.chapter, item.paragraph, item.part,
                        item.offsetMs, item.positionMs, item.voiceId, item.speed, item.segmentLength)
                    if (!article.incomplete) bookmarkDao.checkpointFavorite(key, item.chapter, item.paragraph, item.part,
                        item.offsetMs, item.positionMs, item.voiceId, item.speed, item.segmentLength, item.updatedAt,
                        item.completed, item.article, item.characterCount, article.pixivFull)
                }
                if (!article.incomplete && bookmarks.value.any { Bookmark.workKey(it.id, it.url) == key }) {
                    val existing = findExistingBookmark(item.id, item.url)
                    if (existing != null && (article.pixivFull || PixivNovel.novelId(article.sourceUrl) == null ||
                            !existing.hasFullPixiv())) {
                        bookmarkDao.checkpoint(item.copy(id = existing.id, folderId = existing.folderId,
                            displayName = existing.displayName, completed = existing.completed || item.completed,
                            coverUrl = existing.coverUrl, coverAttemptedAt = existing.coverAttemptedAt))
                    }
                }
            }
        }
    }

    private fun failSynthesis(error: AzureSpeechException? = null, consecutiveFailure: Boolean = false) {
        if (error != null) {
            android.util.Log.w("AzurePlayback",
                "Synthesis stopped: reason=${error.reason}, status=${error.httpStatus}, detail=${error.detail}, readyParts=${state.value.readyParts}")
        }
        mutableState.update { it.copy(generating = false, problem = ReadingProblem.Synthesis,
            azureProblem = error?.reason, azureHttpStatus = error?.httpStatus, azureFailureDetail = error?.detail,
            azureConsecutiveFailure = consecutiveFailure) }
        if (consecutiveFailure || packets.isEmpty() || player.playbackState == Player.STATE_ENDED) player.pause()
        refresh()
    }

    private fun retire() {
        val file = active?.file
        val job = writer
        active = null
        writer = null
        job?.cancel()
        if (file != null) {
            if (job == null) file.delete()
            else job.invokeOnCompletion { file.delete() }
        }
    }

    private fun cacheFile() = ReadingFiles.newSession(application)

    override fun onCleared() {
        settings.unregisterOnSharedPreferenceChangeListener(subtitlePreferenceListener)
        removeCallListener?.invoke()
        (application as ElainaApplication).tabs.onManualNavigation = null
        player.release()
        retire()
        database.close()
    }

    private fun chapterParts(paragraph: Int, text: String, length: Int): List<Part> {
        val sentences = SpeechText.sentences(text)
        var textOffset = 0
        var sentenceIndex = 0
        return SpeechText.split(text, length).map { segment ->
            val start = text.indexOf(segment, textOffset)
            val end = start + segment.length
            val slices = buildList {
                while (sentenceIndex < sentences.size) {
                    val range = sentences[sentenceIndex]
                    if (range.first >= end) break
                    val first = maxOf(start, range.first)
                    val last = minOf(end, range.last + 1)
                    if (first < last) {
                        val slice = text.substring(first, last)
                        val spoken = slice.trimStart()
                        add(SentenceSlice(range, spoken.trimEnd(), sentenceIndex, first + slice.length - spoken.length))
                    }
                    if (range.last >= end) break
                    sentenceIndex++
                }
                if (isEmpty()) add(SentenceSlice(start until end, segment, sentenceIndex, start))
            }
            textOffset = end
            Part(paragraph, segment, slices)
        }
    }

    private data class SentenceSlice(val range: IntRange, val text: String, val index: Int, val textStart: Int)
    private data class SentenceCue(val startMs: Long, val range: IntRange, val subtitle: String?)
    private data class Part(val paragraph: Int, val text: String, val sentences: List<SentenceSlice>)
    private data class Packet(val startMs: Long, val durationMs: Long, val endByte: Long, val cues: List<SentenceCue>)
    private data class Reading(
        val article: ReadableArticle,
        val chapter: Int,
        val parts: List<Part>,
        val first: Int,
        val voice: Voice,
        val file: File,
        val bookmarkId: String,
        val segmentLength: Int,
        val queueId: String?,
        val initialFraction: Double = 0.0,
        val initialOffsetMs: Long = 0,
        val positionBase: Long = 0,
        val downloadOnly: Boolean = false,
        val azureRecovery: AzurePartRecovery = AzurePartRecovery(),
        val translation: TranslationPlayback? = null,
    ) {
        var heardAt: Long? = null
        val encodedArticle = Bookmark.encodeArticle(article)
        val encodedResume = translation?.encodeResume(encodedArticle) ?: encodedArticle
        val characterCount = article.characterCount
        val durationPrefix = parts.runningFold(0L) { total, part -> total + SpeechText.estimateMs(part.text) }
        val laterChaptersMs = article.chapters.drop(chapter + 1)
            .sumOf { part -> part.paragraphs.sumOf(SpeechText::estimateMs) }
    }

    private companion object { const val maxWebPages = 21 }
}
