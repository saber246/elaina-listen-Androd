package com.elainalisten.ui

import com.elainalisten.playback.ReadingFiles

internal data class AppStorage(val audio: ReadingFiles.Snapshot, val covers: Long) {
    val total: Long get() = audio.voicePackBytes + audio.offlineDownloadBytes + audio.azureCacheBytes +
        audio.translationCacheBytes + audio.currentSessionBytes + audio.oldSessionBytes + covers
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal fun appStorage(context: android.content.Context): AppStorage {
    val covers = (context.applicationContext as com.elainalisten.ElainaApplication).coverImages.loader.diskCache
    return AppStorage(ReadingFiles.snapshot(context), covers?.size ?: 0L)
}
