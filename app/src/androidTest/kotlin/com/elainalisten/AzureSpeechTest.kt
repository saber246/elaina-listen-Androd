package com.elainalisten

import android.util.Xml
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.tts.AzureConnectionResult
import com.elainalisten.tts.AzureCredentials
import com.elainalisten.tts.AzureCredentialsStore
import com.elainalisten.tts.AzureSpeech
import com.elainalisten.tts.AppSpeech
import com.elainalisten.tts.AzureAudioCache
import com.elainalisten.tts.AzurePartRecovery
import com.elainalisten.tts.AzureRequestLimiter
import com.elainalisten.tts.SpeechAudio
import com.elainalisten.tts.retryAzureSynthesis
import kotlinx.coroutines.runBlocking
import com.elainalisten.tts.AzureSpeechException
import com.elainalisten.tts.Voice
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.net.URL
import java.net.SocketTimeoutException
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AzureSpeechTest {
    @Test
    fun playbackRetriesRealTransportTimeoutAndWaitsOutAHeaderlessQuotaWindow() = runBlocking {
        val credentials = AzureCredentials("eastasia", "test-key")
        val waits = mutableListOf<Long>()
        var requests = 0
        retryAzureSynthesis(wait = { waits += it }) {
            requests++
            if (requests == 1) {
                AzureSpeech.synthesize(credentials, Voice.AzureXiaoxiao, "测试") { throw SocketTimeoutException() }
            }
        }
        assertEquals(2, requests)
        assertEquals(listOf(2_000L), waits)
        val tls = runCatching {
            AzureSpeech.synthesize(credentials, Voice.AzureXiaoxiao, "测试") { throw SSLHandshakeException("test") }
        }.exceptionOrNull() as AzureSpeechException
        assertEquals(AzureSpeechException.Detail.Tls, tls.detail)
        assertFalse(tls.isTransient)

        waits.clear()
        requests = 0
        retryAzureSynthesis(wait = { waits += it }) {
            if (++requests < 5) throw AzureSpeechException(AzureSpeechException.Reason.Quota, 429)
        }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 46_000L), waits)
    }

    @Test
    fun fifteenthRequestFillsTheWindowAndLaterRequestsWaitForItToSlide() = runBlocking {
        var now = 0L
        val waits = mutableListOf<Long>()
        val limiter = AzureRequestLimiter(nowMs = { now }, wait = { waits += it; now += it })
        repeat(15) {
            limiter.acquire()
            now += 100
        }
        assertTrue(waits.isEmpty())
        limiter.acquire()
        limiter.acquire()
        assertEquals(listOf(58_500L, 100L), waits)
    }

    @Test
    fun retryRespectsServerDelayAndStopsOnPermanentErrorsOrAfterFourRetries() = runBlocking {
        val waits = mutableListOf<Long>()
        var attempts = 0
        val terminal = runCatching {
            retryAzureSynthesis(wait = { waits += it }) {
                attempts++
                throw AzureSpeechException(AzureSpeechException.Reason.Quota, 429,
                    retryAfterMs = if (attempts == 2) 65_000 else null)
            }
        }.exceptionOrNull() as AzureSpeechException
        assertEquals(429, terminal.httpStatus)
        assertEquals(5, attempts)
        assertEquals(listOf(2_000L, 65_000L, 8_000L, 16_000L), waits)

        waits.clear()
        attempts = 0
        val credentials = runCatching {
            retryAzureSynthesis(wait = { waits += it }) {
                attempts++
                throw AzureSpeechException(AzureSpeechException.Reason.Credentials, 401)
            }
        }.exceptionOrNull() as AzureSpeechException
        assertEquals(1, attempts)
        assertTrue(waits.isEmpty())
        assertEquals(AzureSpeechException.Reason.Credentials, credentials.reason)
    }

    @Test
    fun cachedAzureAudioReopensWithoutCredentialsAndKeysByVoiceLengthAndText() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = AzureAudioCache(context)
        val line = "离线读取缓存 ${java.util.UUID.randomUUID()}"
        val audio = SpeechAudio(floatArrayOf(-0.5f, 0.0f, 0.5f), 24_000)
        var requests = 0
        val synthesize: suspend () -> SpeechAudio = { requests++; audio }
        try {
            cache.getOrSynthesize(Voice.AzureXiaoxiao, 80, line, synthesize)
            cache.getOrSynthesize(Voice.AzureXiaoxiao, 80, line, synthesize)
            assertEquals(1, requests)
            val offline = AppSpeech.synthesize(context, line, Voice.AzureXiaoxiao, 80)
            assertTrue(audio.samples.contentEquals(offline.samples))
            assertEquals(24_000, offline.sampleRateHz)
            cache.getOrSynthesize(Voice.AzureYunxi, 80, line, synthesize)
            cache.getOrSynthesize(Voice.AzureXiaoxiao, 81, line, synthesize)
            cache.getOrSynthesize(Voice.AzureXiaoxiao, 80, "$line。", synthesize)
            assertEquals(4, requests)
        } finally {
            cache.clear()
        }
    }

    @Test
    fun credentialIsEncryptedAndSurvivesStoreReopening() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
            .createDeviceProtectedStorageContext()
        val key = "sample-device-test-key"
        val first = AzureCredentialsStore(context)
        try {
            first.save("eastasia", key)
            val reopened = AzureCredentialsStore(context)
            assertEquals("eastasia", reopened.region)
            assertEquals(key, reopened.load().key)
            assertEquals("-key", reopened.maskedKeySuffix())
            val preferences = File(context.dataDir, "shared_prefs/azure_speech.xml").readText()
            assertFalse(preferences.contains(key))
            val result = AzureConnectionResult(1000, AzureSpeechException.Reason.Quota, 429)
            reopened.rememberTest(result)
            assertEquals(result, AzureCredentialsStore(context).lastTest)
            reopened.save("westus", key)
            assertNull(reopened.lastTest)
            reopened.rememberTest(AzureConnectionResult(2000))
            reopened.clear()
            assertNull(first.lastTest)
            assertTrue(runCatching { first.load() }.exceptionOrNull() is AzureSpeechException)
        } finally {
            first.clear()
        }
    }

    @Test
    fun requestEscapesTextAndResponseDecodesLittleEndianPcm() {
        val ssml = AzureSpeech.ssml(Voice.AzureXiaoxiao, "甲<&>乙")
        assertTrue(ssml.contains("zh-CN-XiaoxiaoNeural"))
        val parser = Xml.newPullParser().apply { setInput(StringReader(ssml)) }
        parser.nextTag()
        parser.nextTag()
        assertEquals("甲<&>乙", parser.nextText())
        assertTrue(AzureSpeech.ssml(Voice.AzureYunxi, "试听").contains("zh-CN-YunxiNeural"))
        val audio = AzureSpeech.decodePcm(byteArrayOf(0, 0, 0, -128, 0, 64))
        assertEquals(24_000, audio.sampleRateHz)
        assertArrayEquals(floatArrayOf(0f, -1f, 0.5f), audio.samples, 0.001f)
    }

    @Test
    fun punctuationStaysLocalAndOnlyThreeConsecutiveExhaustedSegmentsStopPlayback() = runBlocking {
        val recovery = AzurePartRecovery()
        val skipped = mutableListOf<AzureSpeechException>()
        var requests = 0
        val failure = AzureSpeechException(AzureSpeechException.Reason.Audio,
            detail = AzureSpeechException.Detail.InvalidAudio)
        suspend fun part(text: String, succeeds: Boolean = false): SpeechAudio =
            recovery.synthesize(text, wait = {}, onSkipped = { skipped += it }) {
                requests++
                if (!succeeds) throw failure
                SpeechAudio(floatArrayOf(0.25f), 24_000)
            }

        assertTrue(part("……").samples.all { it == 0f })
        assertEquals(0, requests)
        assertTrue(part("这段音频为空").samples.all { it == 0f })
        assertEquals(5, requests)
        assertArrayEquals(floatArrayOf(0.25f), part("下一段正常。", succeeds = true).samples, 0f)
        assertEquals(0, recovery.consecutiveFailures)
        part("第一段失败")
        part("——")
        part("第二段失败")
        assertEquals(2, recovery.consecutiveFailures)
        assertEquals(failure, runCatching { part("第三段失败") }.exceptionOrNull())
        assertEquals(3, skipped.size)
        assertEquals(21, requests)
    }

    @Test
    fun completeEmptyResponseAndTruncatedPcmHaveDistinctCauses() = runBlocking {
        val credentials = AzureCredentials("eastasia", "test-key")
        suspend fun failure(body: ByteArray, declaredBytes: Int, text: String): AzureSpeechException =
            runCatching {
                AzureSpeech.synthesize(credentials, Voice.AzureXiaoxiao, text) { url ->
                    object : ErrorConnection(url, 200) {
                        override fun getContentLength() = declaredBytes
                        override fun getInputStream() = ByteArrayInputStream(body)
                    }
                }
            }.exceptionOrNull() as AzureSpeechException

        val empty = failure(byteArrayOf(), 0, "……")
        assertEquals(AzureSpeechException.Reason.Audio, empty.reason)
        assertEquals(AzureSpeechException.Detail.InvalidAudio, empty.detail)
        val truncated = failure(byteArrayOf(0, 0), 4, "正常正文")
        assertEquals(AzureSpeechException.Reason.Network, truncated.reason)
        assertEquals(AzureSpeechException.Detail.Connection, truncated.detail)
    }

    @Test
    fun synthesisRetainsTheActualHttpStatus() = runBlocking {
        val cases = mapOf(401 to AzureSpeechException.Reason.Credentials,
            429 to AzureSpeechException.Reason.Quota, 503 to AzureSpeechException.Reason.Network)
        for ((code, reason) in cases) {
            val failure = runCatching {
                AzureSpeech.synthesize(AzureCredentials("eastasia", "test-key"), Voice.AzureXiaoxiao, "测试") { url ->
                    assertEquals("eastasia.tts.speech.microsoft.com", url.host)
                    ErrorConnection(url, code)
                }
            }.exceptionOrNull() as AzureSpeechException
            assertEquals(code, failure.httpStatus)
            assertEquals(reason, failure.reason)
            assertEquals(if (code == 429) 5_000L else null, failure.retryAfterMs)
        }
    }

    private open class ErrorConnection(url: URL, private val status: Int) : HttpsURLConnection(url) {
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (status == 429 && name == "Retry-After") "5" else null
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }
}
