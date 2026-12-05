package com.elainalisten

import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.ai.AiClient
import com.elainalisten.ai.AiEndpoint
import com.elainalisten.ai.AiFailure
import com.elainalisten.ai.AiSettings
import com.elainalisten.ai.AiUse
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AiClientTest {
    @Test fun disabledDoesNotConnectAndConnectionTestSendsOnlyNeutralText() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = AiSettings(context, namespace = "ai-instrumentation")
        val endpoint = AiEndpoint.default
        val count = AtomicInteger()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Cookie"))
            assertEquals("Bearer TEST-ONLY", request.header("Authorization"))
            val data = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
            val messages = JSONObject(data).getJSONArray("messages")
            assertEquals(2, messages.length())
            assertEquals("你好。", messages.getJSONObject(1).getString("content"))
            val body = if (count.incrementAndGet() == 1) {
                """{"choices":[{"finish_reason":"stop","message":{"content":"你好。"}}]}"""
            } else """{"choices":[{"finish_reason":"content_filter","message":{"content":""}}]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val client = AiClient(settings, transport)
        settings.enable(false)
        try {
            assertTrue(runCatching { client.test(AiUse.Writing, endpoint) }.exceptionOrNull() is AiFailure)
            assertEquals(0, count.get())
            settings.save(AiUse.Writing, endpoint, "TEST-ONLY", false)
            settings.enable(true)
            assertNull(settings.secret(AiUse.Translation, endpoint))
            assertEquals("你好。", client.test(AiUse.Writing, endpoint))
            assertEquals("服务因内容审核拒绝了请求。",
                (runCatching { client.test(AiUse.Writing, endpoint) }.exceptionOrNull() as AiFailure).description)
            assertEquals(2, count.get())
        } finally {
            settings.enable(false)
            settings.save(AiUse.Writing, endpoint, "", true)
        }
    }
}
