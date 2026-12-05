package com.elainalisten.tts

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal data class PackFile(val name: String, val url: String, val size: Long, val sha256: String)

internal object MatchaPack {
    private const val model = "https://huggingface.co/csukuangfj/matcha-icefall-zh-baker/resolve/6ccce73a41f1f4be966c485c75bcbf9d13df4819"
    private const val vocoder = "https://huggingface.co/k2-fsa/sherpa-onnx-models/resolve/05ebbab/vocoder-models"
    val files = listOf(
        PackFile("model-steps-3.onnx", "$model/model-steps-3.onnx", 75624188, "47e82b11454edeeb65adc4e44a24fd54c6715cd4d875cc2a20f75545ecc32d4d"),
        PackFile("vocos-22khz-univ.onnx", "$vocoder/vocos-22khz-univ.onnx", 53884024, "0574a135aa1db2de6e181050db2ec528496cacd4a4701fc5d7faf9f9804c0081"),
        PackFile("tokens.txt", "$model/tokens.txt", 19591, "56209b2bf609d5ac1d66ede6dae7bf5254bd3f8aa24c4a6823713d5b884d87ba"),
        PackFile("lexicon.txt", "$model/lexicon.txt", 1363705, "38b886d46aefa50da6322a64d72fd595d5f4fae1051adb160d647541b1e0a4a2"),
        PackFile("phone.fst", "$model/phone.fst", 88630, "1ac2b6fa56b1442320c4de7db08353bab8963a2b57f365eebcdd3a2d3562f8d7"),
        PackFile("date.fst", "$model/date.fst", 59154, "eb8aa079ae3cb81d8f4404992f39d61a0cb990947512b5b8d1e54d1f6980e718"),
        PackFile("number.fst", "$model/number.fst", 64482, "743f402181fcfebf76cc2f0546b71fa26476e626fbe4e460fb7b4c3a7a8bd5bd"),
    )
    val expectedBytes = files.sumOf(PackFile::size)
    private const val marker = "installed-v1"
    private val changes = Mutex()
    private val http = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .followSslRedirects(false).readTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS).build()

    fun directory(context: Context): File = File(context.filesDir, "voice-packs/matcha-v1")
    fun isInstalled(directory: File): Boolean = File(directory, marker).isFile &&
        files.all { File(directory, it.name).length() == it.size }
    fun sizeBytes(context: Context): Long = directory(context).let { root ->
        if (isInstalled(root)) expectedBytes else 0
    }

    suspend fun install(context: Context, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        changes.withLock {
            val directory = directory(context)
            if (!isInstalled(directory)) installFiles(directory, files, progress, ::download)
        }
    }

    internal suspend fun installFiles(
        directory: File,
        entries: List<PackFile>,
        progress: (Long, Long) -> Unit,
        fetch: suspend (PackFile, File, (Long) -> Unit) -> Unit,
    ) {
        check(directory.exists() || directory.mkdirs())
        val installed = File(directory, marker)
        check(!installed.exists() || installed.delete())
        val total = entries.sumOf(PackFile::size)
        var completed = 0L
        try {
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                val target = File(directory, entry.name)
                if (!valid(target, entry)) {
                    val partial = File(directory, "${entry.name}.part")
                    try {
                        val received = completed
                        fetch(entry, partial) { bytes -> progress(received + bytes, total) }
                        check(valid(partial, entry)) { "Voice pack checksum failed for ${entry.name}" }
                        currentCoroutineContext().ensureActive()
                        check(partial.renameTo(target)) { "Cannot install ${entry.name}" }
                    } finally {
                        partial.delete()
                    }
                }
                completed += entry.size
                progress(completed, total)
            }
            currentCoroutineContext().ensureActive()
            check(installed.createNewFile())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException("Voice pack download failed", failure)
        }
    }

    suspend fun delete(context: Context): Boolean = changes.withLock {
        val directory = directory(context)
        File(directory, marker).delete()
        var removed = true
        for (entry in files) {
            for (name in listOf(entry.name, "${entry.name}.part")) {
                val file = File(directory, name)
                if (file.exists() && !file.delete()) removed = false
            }
        }
        removed
    }

    private fun valid(file: File, entry: PackFile): Boolean {
        if (file.length() != entry.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == entry.sha256
    }

    private suspend fun download(entry: PackFile, target: File, progress: (Long) -> Unit) {
        target.outputStream().use { output ->
            suspendCancellableCoroutine { continuation ->
                val request = Request.Builder().url(entry.url).build()
                check(request.url.isHttps)
                val call = http.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use {
                                check(response.code == 200 && response.request.url.isHttps)
                                val input = checkNotNull(response.body).byteStream()
                                check(continuation.isActive)
                                val buffer = ByteArray(128 * 1024)
                                var received = 0L
                                while (true) {
                                    check(continuation.isActive)
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    received += count
                                    check(received <= entry.size)
                                    output.write(buffer, 0, count)
                                    progress(received)
                                }
                                check(received == entry.size)
                            }
                            continuation.resume(Unit)
                        } catch (failure: Exception) {
                            continuation.resumeWithException(failure)
                        }
                    }
                })
            }
        }
    }
}
