package com.elainalisten.playback

import android.content.Context
import com.elainalisten.tts.AzureAudioCache
import com.elainalisten.tts.AudioCacheTrack
import com.elainalisten.tts.MatchaPack
import com.elainalisten.tts.SpeechAudioCache
import java.io.File
import java.util.UUID

internal object ReadingFiles {
    private val process = UUID.randomUUID().toString()
    private val sessionName = Regex("reading-(?:[0-9a-f-]{36}-)?[0-9a-f-]{36}\\.wav")

    fun newSession(context: Context): File = File(context.cacheDir, "reading-$process-${UUID.randomUUID()}.wav")

    data class Snapshot(
        val voicePackBytes: Long,
        val offlineDownloadBytes: Long,
        val azureCacheBytes: Long,
        val translationCacheBytes: Long,
        val currentSessionBytes: Long,
        val oldSessionBytes: Long,
    ) {
        val cleanableBytes: Long get() = azureCacheBytes + translationCacheBytes + oldSessionBytes
    }

    fun snapshot(context: Context): Snapshot = Snapshot(
        MatchaPack.sizeBytes(context),
        File(context.filesDir, "offline-articles").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".pcm") }.sumOf(File::length),
        AzureAudioCache(context).sizeBytes(),
        SpeechAudioCache(context, AudioCacheTrack.Translation).sizeBytes(),
        context.cacheDir.listFiles().orEmpty().filter(::currentSession).sumOf(File::length),
        leftovers(context).sumOf(File::length),
    )

    fun cleanableBytes(context: Context): Long = snapshot(context).cleanableBytes

    fun clear(context: Context): Long =
        AzureAudioCache(context).clear() + SpeechAudioCache(context, AudioCacheTrack.Translation).clear() + clearOldSessions(context)

    fun clearOldSessions(context: Context): Long = leftovers(context).sumOf { file ->
        val bytes = file.length()
        if (file.delete()) bytes else 0
    }

    private fun currentSession(file: File): Boolean = file.isFile &&
        file.name.startsWith("reading-$process-") && sessionName.matches(file.name)

    private fun leftovers(context: Context): List<File> = context.cacheDir.listFiles().orEmpty().filter { file ->
        file.isFile && sessionName.matches(file.name) && !currentSession(file)
    }
}
