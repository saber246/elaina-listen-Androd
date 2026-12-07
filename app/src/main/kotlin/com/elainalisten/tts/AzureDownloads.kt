package com.elainalisten.tts

import android.content.Context
import com.elainalisten.article.ReadableArticle
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.PixivEntry
import com.elainalisten.article.PixivNovel
import com.elainalisten.data.Bookmark
import com.elainalisten.data.PixivCatalog
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class DownloadEstimate(val bytes: Long, val seconds: Long, val parts: Int)
internal data class DownloadItem(
    val id: String,
    val title: String,
    val voice: Voice,
    val bytes: Long,
    val ready: Int,
    val total: Int,
    val downloading: Boolean,
    val failure: DownloadFailure? = null,
    val sourceUrl: String? = null,
    val series: PixivSeries? = null,
    val characterCount: Int? = null,
    val workKey: String,
    val paragraphCounts: List<Int>,
) {
    val complete: Boolean get() = ready == total
}

internal data class DownloadFailure(val speech: AzureSpeechException? = null)
internal data class DownloadedArticle(val article: ReadableArticle, val voice: Voice, val segmentLength: Int)

internal data class SeriesAudioProgress(
    val title: String,
    val total: Int,
    val completed: Int = 0,
    val skipped: Int = 0,
    val failed: List<PixivEntry> = emptyList(),
    val current: PixivEntry? = null,
    val running: Boolean = true,
)

internal class AzureDownloads(
    private val context: Context,
    private val synthesizer: SpeechSynthesizer,
) {
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + disk)
    private val directory = File(context.filesDir, "offline-articles")
    private val archives by lazy {
        directory.listFiles { file -> file.name.endsWith(".pcm") }.orEmpty()
            .sortedByDescending(File::lastModified)
            .mapNotNull { file -> runCatching { Archive.open(file) }.getOrNull() }
            .associateByTo(linkedMapOf(), Archive::id)
    }
    private val failures = mutableMapOf<String, DownloadFailure>()
    private var running: Pair<String, Job>? = null
    private var seriesJob: Job? = null
    private var lastSeries: SeriesRequest? = null
    private val mutableSeries = MutableStateFlow<SeriesAudioProgress?>(null)
    val series = mutableSeries.asStateFlow()
    private val mutableItems = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items = mutableItems.asStateFlow()
    private val mutableStorageError = MutableStateFlow(false)
    val storageError = mutableStorageError.asStateFlow()

    init { scope.launch { publish() } }

    suspend fun estimate(article: ReadableArticle, length: Int): DownloadEstimate =
        withContext(Dispatchers.Default) {
            val parts = segments(article, length).flatten()
            val requests = parts.count(SpeechText::hasSpeakableContent)
            val durationMs = parts.sumOf { text ->
                if (SpeechText.hasSpeakableContent(text)) SpeechText.estimateMs(text)
                else SpeechText.pauseMs(text)
            }
            val quotaSeconds = (requests - 1).coerceAtLeast(0) / AzureRequestLimiter.maxRequests *
                (AzureRequestLimiter.windowMs / 1_000)
            DownloadEstimate(durationMs * 48, maxOf(quotaSeconds + 2, requests * 2L), parts.size)
        }

    fun start(article: ReadableArticle, voice: Voice, length: Int) {
        if (voice.isOffline || article.incomplete) return
        scope.launch {
            if (running != null || seriesJob != null) return@launch
            mutableStorageError.value = false
            try {
                begin(archiveFor(article, voice, length))
            } catch (_: IOException) {
                mutableStorageError.value = true
            }
        }
    }

    private fun archiveFor(article: ReadableArticle, voice: Voice, length: Int): Archive {
        val encoded = Bookmark.encodeArticle(article)
        val id = key(article, encoded, voice, length)
        return archives[id] ?: Archive.create(directory, id,
            DownloadedArticle(article, voice, length), encoded).also { archives[id] = it }
    }

    fun startSeries(catalog: PixivCatalog, voice: Voice, length: Int, load: suspend (String) -> ReadableArticle?) {
        if (voice.isOffline || catalog.entries.isEmpty()) return
        scope.launch {
            if (running != null || seriesJob != null) return@launch
            val request = SeriesRequest(voice, length, load)
            val episodes = catalog.entries.distinctBy(PixivEntry::id)
            lastSeries = request
            beginSeries(request, episodes, SeriesAudioProgress(catalog.title, episodes.size))
        }
    }

    fun retrySeries() {
        scope.launch {
            if (running != null || seriesJob != null) return@launch
            val request = lastSeries ?: return@launch
            val state = mutableSeries.value ?: return@launch
            if (state.failed.isNotEmpty()) beginSeries(request, state.failed, state.copy(failed = emptyList(), running = true))
        }
    }

    fun cancelSeries() {
        scope.launch { seriesJob?.cancel() }
    }

    private fun beginSeries(request: SeriesRequest, episodes: List<PixivEntry>, initial: SeriesAudioProgress) {
        var remaining = episodes
        var state = initial
        mutableSeries.value = state
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for (episode in episodes) {
                    mutableSeries.value = state.copy(current = episode)
                    val result = try {
                        downloadEpisode(episode, request)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        EpisodeResult.Failed
                    }
                    remaining = remaining.drop(1)
                    state = when (result) {
                        EpisodeResult.Complete -> state.copy(completed = state.completed + 1)
                        EpisodeResult.Skipped -> state.copy(skipped = state.skipped + 1)
                        EpisodeResult.Failed -> state.copy(failed = state.failed + episode)
                    }
                }
            } finally {
                seriesJob = null
                mutableSeries.value = state.copy(failed = state.failed + remaining, current = null, running = false)
            }
        }
        seriesJob = job
        job.start()
    }

    private suspend fun downloadEpisode(episode: PixivEntry, request: SeriesRequest): EpisodeResult {
        val existing = archives.values.filter { PixivNovel.novelId(it.content.article.sourceUrl) == episode.id }
        if (existing.any(Archive::complete)) return EpisodeResult.Skipped
        val archive = existing.firstOrNull { it.content.voice == request.voice && it.content.segmentLength == request.length }
            ?: request.load(episode.id)?.takeIf { !it.incomplete && PixivNovel.novelId(it.sourceUrl) == episode.id }
                ?.let { archiveFor(it, request.voice, request.length) } ?: return EpisodeResult.Failed
        begin(archive)
        val active = running ?: return EpisodeResult.Failed
        try {
            active.second.join()
        } finally {
            if (running == active) {
                active.second.cancel()
                running = null
                publish()
            }
        }
        return if (archive.complete) EpisodeResult.Complete else EpisodeResult.Failed
    }

    private data class SeriesRequest(
        val voice: Voice,
        val length: Int,
        val load: suspend (String) -> ReadableArticle?,
    )

    private enum class EpisodeResult { Complete, Skipped, Failed }

    fun resume(id: String) {
        scope.launch {
            if (running == null && seriesJob == null) archives[id]?.let(::begin)
        }
    }

    fun cancel(id: String) {
        scope.launch {
            val job = running?.takeIf { it.first == id }?.second ?: return@launch
            running = null
            job.cancel()
            publish()
        }
    }

    fun delete(id: String) {
        scope.launch {
            if (running?.first == id) return@launch
            val archive = archives[id] ?: return@launch
            mutableStorageError.value = false
            if (archive.file.delete() || !archive.file.exists()) {
                archives.remove(id)
                failures.remove(id)
                publish()
            } else {
                mutableStorageError.value = true
            }
        }
    }

    suspend fun article(id: String): DownloadedArticle? = withContext(disk) {
        archives[id]?.content
    }

    suspend fun audio(id: String, chapter: Int, part: Int): SpeechAudio? = withContext(disk) {
        val archive = archives[id] ?: return@withContext null
        try {
            archive.read(chapter, part)
        } catch (_: IOException) {
            null
        }
    }

    private fun begin(archive: Archive) {
        if (archive.complete) return
        failures.remove(archive.id)
        mutableStorageError.value = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val (article, voice, length) = archive.content
                val parts = segments(article, length).flatten()
                for (index in archive.records.size until parts.size) {
                    currentCoroutineContext().ensureActive()
                    val text = parts[index]
                    val audio = azurePause(text) ?: retryAzureSynthesis(wait = { delay(it) }) {
                        SpeechSynthesis.synthesize(context, text, voice, synthesizer, length)
                    }
                    currentCoroutineContext().ensureActive()
                    archive.append(audio)
                    publish()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AzureSpeechException) {
                currentCoroutineContext().ensureActive()
                failures[archive.id] = DownloadFailure(failure)
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                failures[archive.id] = DownloadFailure()
            }
        }
        running = archive.id to job
        job.invokeOnCompletion {
            scope.launch {
                if (running?.second === job) {
                    running = null
                    publish()
                }
            }
        }
        publish()
        job.start()
    }

    private fun publish() {
        mutableItems.value = archives.values.map { archive ->
            val article = archive.content.article
            DownloadItem(archive.id, article.title, archive.content.voice,
                archive.file.length(), archive.records.size, archive.total, running?.first == archive.id,
                failures[archive.id], article.sourceUrl, article.pixivSeries, archive.characterCount,
                archive.workKey, archive.paragraphCounts)
        }
    }

    private data class Record(val offset: Long, val bytes: Int) {
        val end: Long get() = offset + bytes + Int.SIZE_BYTES
    }

    private class Archive(
        val file: File,
        val content: DownloadedArticle,
        private val headerEnd: Long,
        private val chapterStarts: List<Int>,
    ) {
        val id: String get() = file.nameWithoutExtension
        val characterCount = content.article.characterCount
        val workKey = Bookmark.workKey(Bookmark.idFor(content.article), content.article.sourceUrl)
        val paragraphCounts = content.article.chapters.map { it.paragraphs.size }
        val records = mutableListOf<Record>()
        val total: Int get() = chapterStarts.last()
        val complete: Boolean get() = records.size == total

        fun append(audio: SpeechAudio) {
            val bytes = audio.samples.size * Short.SIZE_BYTES
            if (audio.sampleRateHz != AzureSpeech.sampleRate || bytes !in 2..AzureSpeech.maxAudioBytes) {
                throw IOException("Invalid download audio")
            }
            val pcm = ByteArray(bytes)
            val buffer = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            audio.samples.forEach { buffer.putShort((it * 32768).toInt().coerceIn(-32768, 32767).toShort()) }
            RandomAccessFile(file, "rw").use { output ->
                val start = records.lastOrNull()?.end ?: headerEnd
                // Write the trailing length last so reopening can discard an interrupted packet.
                output.setLength(start)
                output.seek(start)
                output.writeInt(bytes)
                val record = Record(output.filePointer, bytes)
                output.write(pcm)
                output.writeInt(bytes)
                records.add(record)
            }
        }

        fun read(chapter: Int, part: Int): SpeechAudio? {
            val start = chapterStarts.getOrNull(chapter) ?: return null
            val end = chapterStarts.getOrNull(chapter + 1) ?: return null
            if (part !in 0 until (end - start)) return null
            val record = records.getOrNull(start + part) ?: return null
            return RandomAccessFile(file, "r").use { input ->
                input.seek(record.offset)
                AzureSpeech.decodePcm(ByteArray(record.bytes).also(input::readFully))
            }
        }

        companion object {
            private const val magic = 0x454C4131
            private const val maxHeaderBytes = 64 * 1024 * 1024

            fun create(directory: File, id: String, content: DownloadedArticle, encoded: String): Archive {
                val metadata = JSONObject().put("title", content.article.title)
                    .put("url", content.article.sourceUrl).put("article", encoded)
                    .put("voice", content.voice.id).put("segmentLength", content.segmentLength)
                    .toString().toByteArray()
                if (metadata.size > maxHeaderBytes) throw IOException("Article too large")
                directory.mkdirs()
                val file = File(directory, "$id.pcm")
                try {
                    RandomAccessFile(file, "rw").use { output ->
                        output.setLength(0)
                        output.writeInt(magic)
                        output.writeInt(metadata.size)
                        output.write(metadata)
                    }
                } catch (error: IOException) {
                    file.delete()
                    throw error
                }
                return fromHeader(file, content, (2 * Int.SIZE_BYTES + metadata.size).toLong())
            }

            fun open(file: File): Archive = RandomAccessFile(file, "rw").use { input ->
                if (input.readInt() != magic) throw IOException("Invalid download header")
                val size = input.readInt()
                if (size !in 1..maxHeaderBytes || size > input.length() - input.filePointer) {
                    throw IOException("Invalid download metadata")
                }
                val info = JSONObject(ByteArray(size).also(input::readFully).decodeToString())
                val voice = Voice.entries.firstOrNull { it.id == info.getString("voice") && !it.isOffline }
                    ?: throw IOException("Invalid download voice")
                val length = info.getInt("segmentLength")
                val url = if (info.isNull("url")) null else info.getString("url")
                val article = Bookmark.decodeArticle(info.getString("title"), url, info.getString("article"))
                val archive = fromHeader(file, DownloadedArticle(article, voice, length), input.filePointer)
                while (!archive.complete && input.length() - input.filePointer >= 2 * Int.SIZE_BYTES) {
                    val bytes = input.readInt()
                    if (bytes !in 2..AzureSpeech.maxAudioBytes || bytes % 2 != 0) break
                    val record = Record(input.filePointer, bytes)
                    if (record.end > input.length()) break
                    input.seek(record.offset + bytes)
                    if (input.readInt() != bytes) break
                    archive.records.add(record)
                }
                val validEnd = archive.records.lastOrNull()?.end ?: archive.headerEnd
                if (input.length() != validEnd) input.setLength(validEnd)
                archive
            }

            private fun fromHeader(file: File, content: DownloadedArticle, headerEnd: Long): Archive =
                Archive(file, content, headerEnd, segments(content.article, content.segmentLength)
                    .runningFold(0) { start, parts -> start + parts.size })
        }
    }

    companion object {
        fun key(article: ReadableArticle, encoded: String, voice: Voice, length: Int): String =
            MessageDigest.getInstance("SHA-256").digest(
                "${voice.id}\u0000$length\u0000${article.title}\u0000${article.sourceUrl.orEmpty()}\u0000$encoded".toByteArray(),
            ).joinToString("") { "%02x".format(it) }

        private fun segments(article: ReadableArticle, length: Int): List<List<String>> =
            article.chapters.map { chapter -> chapter.paragraphs.flatMap { SpeechText.split(it, length) } }
    }
}
