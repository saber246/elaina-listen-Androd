package com.elainalisten.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import com.elainalisten.ElainaApplication
import com.elainalisten.MainActivity
import com.elainalisten.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val reading get() = (application as ElainaApplication).reading
    private lateinit var session: MediaSession
    private lateinit var openPlayer: PendingIntent
    private var preparing = false
    private var favorite = false
    private var floatingEnabled = false
    private val floatingPrefs by lazy {
        getSharedPreferences(FloatingSubtitleService.PREFS, Context.MODE_PRIVATE)
    }
    private val subtitlePrefs by lazy {
        getSharedPreferences(SubtitleSettings.PREFS, Context.MODE_PRIVATE)
    }
    private val subtitlePreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == SubtitleSettings.LOCKED) session.setCustomLayout(customButtons())
    }
    private val floatingPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == FloatingSubtitleService.KEY_ENABLED || key == FloatingSubtitleService.KEY_CLOSED) {
            val enabled = isFloatingEnabled()
            if (floatingEnabled != enabled) {
                floatingEnabled = enabled
                session.setCustomLayout(customButtons())
            }
        }
    }
    private val database get() = (application as ElainaApplication).database

    override fun onCreate() {
        super.onCreate()
        openPlayer = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN_PLAYER, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL_ID,
            getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW))
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(NOTIFICATION_ID).setChannelId(CHANNEL_ID)
            .setChannelName(R.string.playback_channel).build().apply { setSmallIcon(R.drawable.ic_headphones) })
        session = MediaSession.Builder(this, reading.mediaPlayer)
            .setSessionActivity(openPlayer)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).remove(Player.COMMAND_SET_MEDIA_ITEM).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                        .setAvailablePlayerCommands(commands).setAvailableSessionCommands(
                            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                                .add(TOGGLE_FAVORITE).add(TOGGLE_FLOATING).build()).build()
                }

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand, args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
                    when (customCommand.customAction) {
                        ACTION_FAVORITE -> scope.launch { toggleFavorite() }
                        ACTION_FLOATING -> toggleFloating()
                    }
                    return com.google.common.util.concurrent.Futures.immediateFuture(
                        androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
                }
            }).build()
        floatingEnabled = isFloatingEnabled()
        floatingPrefs.registerOnSharedPreferenceChangeListener(floatingPreferenceListener)
        subtitlePrefs.registerOnSharedPreferenceChangeListener(subtitlePreferenceListener)
        session.setCustomLayout(customButtons())
        addSession(session)
        reading.mediaPlayer.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { refreshMetadata(mediaItem) }
        })
        scope.launch {
            reading.state.distinctUntilChangedBy { state ->
                listOf(state.article, state.estimatedTotalMs, state.playRequested, state.playing, state.generating, state.turningPage)
            }.collect { state ->
                val article = state.article
                if (article != null && (state.playRequested || state.playing || state.generating || state.turningPage)) {
                    val key = com.elainalisten.data.Bookmark.workKey(com.elainalisten.data.Bookmark.idFor(article), article.sourceUrl)
                    favorite = database.bookmarks().findFavorite(key) != null
                    setMetadata(article.title, state.estimatedTotalMs)
                    session.setCustomLayout(customButtons())
                }
                if (preparing && !state.generating && !state.turningPage && !state.playRequested) {
                    preparing = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    if (reading.mediaPlayer.mediaItemCount == 0) stopSelf()
                }
            }
        }
        scope.launch {
            reading.state.map { Triple(it.subtitle, it.subtitleReadEnd, it.subtitleNext) }.distinctUntilChanged().collect {
                updateFloatingText()
            }
        }
        scope.launch {
            reading.subtitles.collect { updateFloatingText() }
        }
    }

    private fun customButtons(): List<CommandButton> {
        val locked = floatingEnabled && subtitlePrefs.getBoolean(SubtitleSettings.LOCKED, false)
        val floatingIcon = when {
            locked -> R.drawable.ic_media_words_locked
            floatingEnabled -> R.drawable.ic_media_words_on
            else -> R.drawable.ic_media_words_off
        }
        val floatingAction = when {
            locked -> R.string.floating_subtitle_unlock
            floatingEnabled -> R.string.player_subtitle_close
            else -> R.string.floating_subtitle_show
        }
        return listOf(
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(if (favorite) R.drawable.ic_media_heart_filled else R.drawable.ic_media_heart_outline)
                .setDisplayName(if (favorite) "Remove from favorites" else "Add to favorites")
                .setSessionCommand(TOGGLE_FAVORITE).build(),
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(floatingIcon)
                .setDisplayName(getString(floatingAction))
                .setSessionCommand(TOGGLE_FLOATING).build(),
        )
    }

    private suspend fun toggleFavorite() {
        val article = reading.state.value.article ?: return
        val id = com.elainalisten.data.Bookmark.idFor(article)
        val bookmark = database.bookmarks().find(id) ?: return
        val key = com.elainalisten.data.Bookmark.workKey(id, article.sourceUrl)
        val current = database.bookmarks().findFavorite(key)
        if (current == null) {
            database.bookmarks().saveFavorite(com.elainalisten.data.FavoriteWork(key,
                bookmark.copy(likedAt = System.currentTimeMillis())))
            favorite = true
        } else {
            database.bookmarks().unlike(key)
            favorite = false
        }
        session.setCustomLayout(customButtons())
    }

    private fun toggleFloating() {
        if (isFloatingEnabled()) {
            if (subtitlePrefs.getBoolean(SubtitleSettings.LOCKED, false)) {
                reading.setSubtitlesLocked(false)
                return
            }
            floatingPrefs.edit().putBoolean(FloatingSubtitleService.KEY_CLOSED, true)
                .putBoolean(FloatingSubtitleService.KEY_ENABLED, false).apply()
            stopService(Intent(this, FloatingSubtitleService::class.java))
        } else {
            floatingPrefs.edit().putBoolean(FloatingSubtitleService.KEY_CLOSED, false)
                .putBoolean(FloatingSubtitleService.KEY_ENABLED, true).apply()
            FloatingSubtitleService.requestEnable(this)
            updateFloatingText()
        }
    }

    private fun isFloatingEnabled(): Boolean = floatingPrefs.getBoolean(FloatingSubtitleService.KEY_ENABLED, false) &&
        !floatingPrefs.getBoolean(FloatingSubtitleService.KEY_CLOSED, false)

    private fun updateFloatingText() {
        if (!isFloatingEnabled()) return
        val state = reading.state.value
        val settings = SubtitleSettings.read(subtitlePrefs)
        val intent = Intent(this, FloatingSubtitleService::class.java).setAction(FloatingSubtitleService.ACTION_UPDATE)
            .putExtra(FloatingSubtitleService.EXTRA_TEXT, state.subtitle.orEmpty())
            .putExtra(FloatingSubtitleService.EXTRA_NEXT_TEXT, state.subtitleNext)
            .putExtra(FloatingSubtitleService.EXTRA_READ_END, state.subtitleReadEnd)
            .putExtra(FloatingSubtitleService.EXTRA_SIZE, settings.size)
            .putExtra(FloatingSubtitleService.EXTRA_COLOR, settings.color.name)
            .putExtra(FloatingSubtitleService.EXTRA_LOCKED, settings.locked)
        startOverlayService(intent)
    }

    private fun setMetadata(title: String, durationMs: Long) {
        val meta = MediaMetadata.Builder().setTitle(title).setArtist(null).setDurationMs(durationMs)
            .setArtworkUri(Uri.parse("android.resource://$packageName/${R.drawable.media_cover_placeholder}")).build()
        val player = reading.mediaPlayer
        for (index in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            if (item.mediaMetadata.title != title || item.mediaMetadata.artworkUri == null) {
                player.replaceMediaItem(index, item.buildUpon().setMediaMetadata(meta).build())
            }
        }
        refreshMetadata(player.currentMediaItem)
    }

    private fun refreshMetadata(item: MediaItem?) {
        val state = reading.state.value
        val duration = state.estimatedTotalMs.coerceAtLeast(state.readyDurationMs)
        if (item == null || duration <= 0) return
        val metadata = item.mediaMetadata.buildUpon().setTitle(state.article?.title ?: item.mediaMetadata.title)
            .setArtist(null).setArtworkUri(Uri.parse("android.resource://$packageName/${R.drawable.media_cover_placeholder}")).build()
        val current = reading.mediaPlayer.currentMediaItem
        if (current != null && current.mediaMetadata != metadata) {
            reading.mediaPlayer.replaceMediaItem(reading.mediaPlayer.currentMediaItemIndex,
                current.buildUpon().setMediaMetadata(metadata).build())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != PREPARE_PLAYBACK) return super.onStartCommand(intent, flags, startId)
        if (!isPlaybackOngoing) {
            preparing = true
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_headphones).setContentTitle(reading.state.value.article?.title ?: getString(R.string.app_name))
                .setContentText(getString(R.string.playback_preparing)).setContentIntent(openPlayer).setOngoing(true).build()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            if (!reading.state.value.playRequested) { preparing = false; stopForeground(STOP_FOREGROUND_REMOVE); if (reading.mediaPlayer.mediaItemCount == 0) stopSelf() }
        }
        return START_NOT_STICKY
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val state = reading.state.value
        if (!startInForegroundRequired && (state.turningPage || (state.generating && state.playRequested)) && session.player.mediaItemCount == 0) return
        if (startInForegroundRequired) preparing = false
        super.onUpdateNotification(session, startInForegroundRequired || state.turningPage || (state.generating && state.playRequested && session.player.mediaItemCount > 0))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session
    override fun onDestroy() {
        floatingPrefs.unregisterOnSharedPreferenceChangeListener(floatingPreferenceListener)
        subtitlePrefs.unregisterOnSharedPreferenceChangeListener(subtitlePreferenceListener)
        stopService(Intent(this, FloatingSubtitleService::class.java))
        scope.cancel()
        removeSession(session)
        session.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
        private const val PREPARE_PLAYBACK = "com.elainalisten.PREPARE_PLAYBACK"
        private const val CHANNEL_ID = "reading"
        private const val NOTIFICATION_ID = 101
        private const val ACTION_FAVORITE = "com.elainalisten.TOGGLE_FAVORITE"
        private const val ACTION_FLOATING = "com.elainalisten.TOGGLE_FLOATING"
        private val TOGGLE_FAVORITE = SessionCommand(ACTION_FAVORITE, android.os.Bundle.EMPTY)
        private val TOGGLE_FLOATING = SessionCommand(ACTION_FLOATING, android.os.Bundle.EMPTY)
        fun prepare(context: Context) { androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java).setAction(PREPARE_PLAYBACK)) }
    }
}

