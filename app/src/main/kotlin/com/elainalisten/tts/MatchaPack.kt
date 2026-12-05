package com.elainalisten.tts

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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

    fun directory(context: Context): File = File(context.filesDir, "voice-packs/matcha-v1")
    fun isInstalled(directory: File): Boolean = File(directory, marker).isFile &&
        files.all { File(directory, it.name).length() == it.size }
    fun sizeBytes(context: Context): Long = directory(context).let { root ->
        if (isInstalled(root)) expectedBytes else 0
    }

    suspend fun install(context: Context, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val directory = directory(context)
        check(directory.exists() || directory.mkdirs())
        File(directory, marker).delete()
        var completed = 0L
        try {
            for (entry in files) {
                currentCoroutineContext().ensureActive()
                val target = File(directory, entry.name)
                if (!valid(target, entry)) {
                    val partial = File(directory, "${entry.name}.part")
                    partial.delete()
                    download(entry, partial) { bytes -> progress(completed + bytes, expectedBytes) }
                    check(valid(partial, entry)) { "Voice pack checksum failed for ${entry.name}" }
                    check(partial.renameTo(target)) { "Cannot install ${entry.name}" }
                }
                completed += entry.size
                progress(completed, expectedBytes)
            }
            check(File(directory, marker).createNewFile())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException("Voice pack download failed", failure)
        }
    }

    fun delete(context: Context): Boolean {
        val directory = directory(context)
        File(directory, marker).delete()
        var removed = true
        for (entry in files) {
            for (name in listOf(entry.name, "${entry.name}.part")) {
                val file = File(directory, name)
                if (file.exists() && !file.delete()) removed = false
            }
        }
        return removed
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
        val connection = (URL(entry.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 20_000
        }
        try {
            check(connection.responseCode == 200)
            check(connection.url.protocol == "https")
            connection.inputStream.use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var received = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        check(received <= entry.size)
                        output.write(buffer, 0, count)
                        progress(received)
                    }
                    check(received == entry.size)
                }
            }
        } finally {
            connection.disconnect()
            if (target.exists() && target.length() != entry.size) target.delete()
        }
    }
}
