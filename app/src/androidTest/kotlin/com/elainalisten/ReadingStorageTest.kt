package com.elainalisten

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.playback.ReadingFiles
import com.elainalisten.tts.MatchaPack
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingStorageTest {
    @Test fun cleanupKeepsCurrentPlaybackVoicePacksAndOfflineDownloads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val old = File(context.cacheDir, "reading-${UUID.randomUUID()}-${UUID.randomUUID()}.wav")
        val active = ReadingFiles.newSession(context)
        val voice = File(context.filesDir, "voice-packs/matcha-v1/storage-test")
        val offline = File(context.filesDir, "offline-articles/storage-test.pcm")
        try {
            old.writeBytes(ByteArray(41))
            active.writeBytes(ByteArray(43))
            voice.parentFile!!.mkdirs(); voice.writeBytes(ByteArray(47))
            offline.parentFile!!.mkdirs(); offline.writeBytes(ByteArray(53))
            val before = ReadingFiles.snapshot(context)
            assertTrue(before.oldSessionBytes >= 41)
            assertTrue(before.currentSessionBytes >= 43)
            assertEquals(MatchaPack.sizeBytes(context), before.voicePackBytes)
            assertTrue(before.offlineDownloadBytes >= 53)
            assertTrue(ReadingFiles.clear(context) >= 41)
            assertFalse(old.exists())
            assertTrue(active.exists())
            assertTrue(voice.exists())
            assertTrue(offline.exists())
            assertEquals(0, ReadingFiles.snapshot(context).oldSessionBytes)
        } finally {
            old.delete(); active.delete(); voice.delete(); offline.delete()
        }
    }
}
