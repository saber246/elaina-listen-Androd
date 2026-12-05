package com.elainalisten

import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.article.Chapter
import com.elainalisten.article.PixivEntry
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.PixivCatalog
import com.elainalisten.tts.AzureDownloads
import com.elainalisten.tts.SpeechAudio
import com.elainalisten.tts.SpeechSynthesizer
import com.elainalisten.tts.Voice
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class SeriesAudioDownloadTest {
    @Test fun seriesSkipsExistingAudioAndRetriesOnlyTheFailedEpisode() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val calls = AtomicInteger()
        val retry = AtomicBoolean()
        val seed = System.nanoTime() and 0x7fffffff
        val first = "$seed"
        val second = "${seed + 1}"
        val catalog = PixivCatalog("test-$seed", "测试系列",
            listOf(PixivEntry(first, "第一话", 1), PixivEntry(second, "第二话", 2)))
        val synth = SpeechSynthesizer { _, _, _ ->
            calls.incrementAndGet()
            SpeechAudio(FloatArray(2_400) { .1f }, 24_000)
        }
        val manager = AzureDownloads(context, synth)
        try {
            manager.startSeries(catalog, Voice.AzureXiaoxiao, 80) { id ->
                if (id == second && !retry.get()) null else {
                    ReadableArticle("测试-$id", PixivNovel.url(id), listOf(Chapter("章", listOf("一句测试。"))))
                }
            }
            val failed = withTimeout(10_000) { manager.series.first { it != null && !it.running } }!!
            assertEquals(1, failed.completed)
            assertEquals(listOf(second), failed.failed.map(PixivEntry::id))
            assertEquals(1, calls.get())
            retry.set(true)
            manager.retrySeries()
            val completed = withTimeout(10_000) {
                manager.series.first { it != null && !it.running && it.failed.isEmpty() }
            }!!
            assertEquals(2, completed.completed)
            assertEquals(2, calls.get())
            manager.startSeries(catalog, Voice.AzureYunxi, 100) { error("already downloaded") }
            withTimeout(10_000) { manager.series.first { it != null && !it.running && it.skipped == 2 } }
            assertEquals(2, calls.get())
        } finally {
            manager.items.value.filter { it.title == "测试-$first" || it.title == "测试-$second" }
                .forEach { manager.delete(it.id) }
        }
    }
}
