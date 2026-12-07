package com.elainalisten.ai

import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.net.ssl.SSLException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal class AiFailure(
    val description: String,
    val truncated: Boolean = false,
    val retryable: Boolean = false,
    val retryAfterMillis: Long? = null,
) : IOException(description)

private const val DEFERRED_RETRY_AFTER = "X-Elaina-Deferred-Retry-After"
private val retryDelaysMillis = longArrayOf(2_000, 5_000)

internal fun retryAfterMillis(header: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val value = header?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (value.all { it in '0'..'9' }) return TimeUnit.SECONDS.toMillis(value.toLongOrNull() ?: Long.MAX_VALUE)
    return try {
        (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMillis)
            .coerceAtLeast(0)
    } catch (_: DateTimeParseException) {
        null
    }
}

private fun connectionFailure(error: IOException) = AiFailure(
    "连接失败或超时，请检查网络后重试。",
    retryable = error !is SSLException && error !is java.net.ProtocolException,
)

internal class AiClient(
    private val settings: AiSettings,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(180, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val retryAfter = response.header("Retry-After")
            if (response.code == 503 && retryAfter != null) {
                // Keep 503 follow-ups within the same retry budget, including Retry-After: 0.
                response.newBuilder().removeHeader("Retry-After")
                    .header(DEFERRED_RETRY_AFTER, retryAfter).build()
            } else response
        }.build(),
) {
    suspend fun complete(use: AiUse, endpoint: AiEndpoint, prompt: AiPrompt): String {
        if (!settings.enabled.value) throw AiFailure("请先开启 AI 功能。")
        if (hasAdultRatingMarker(prompt.input)) throw AiFailure("当前没有已核实允许处理 R-18 或 R-18G 内容的接口。")
        if (endpoint != settings.endpoint(use)) throw AiFailure("服务配置已更改，请重新确认。")
        if (!endpoint.valid()) throw AiFailure("请填写有效的 HTTPS 服务地址和模型。")
        val secret = withContext(Dispatchers.IO) { settings.secret(use, endpoint) }
            ?: throw AiFailure("请先保存该服务的 API Key。")
        if (!settings.enabled.value || endpoint != settings.endpoint(use)) {
            throw AiFailure("AI 设置已更改，请重新确认。")
        }
        val payload = JSONObject().put("model", endpoint.model)
            .put("max_tokens", prompt.maxTokens).put("stream", false)
            .put("messages", JSONArray().put(message("system", prompt.instruction)).put(message("user", prompt.input)))
        if (endpoint.isDeepSeek) payload.put("thinking", JSONObject().put("type", "disabled"))
        if (prompt.json) payload.put("response_format", JSONObject().put("type", "json_object"))
        val request = Request.Builder().url(endpoint.url).header("Authorization", "Bearer $secret")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!settings.enabled.value || endpoint != settings.endpoint(use)) {
                throw AiFailure("AI 设置已更改，请重新确认。")
            }
            try {
                return awaitCompletion(request)
            } catch (failure: AiFailure) {
                if (!failure.retryable || attempt >= retryDelaysMillis.size) throw failure
                currentCoroutineContext().ensureActive()
                delay(failure.retryAfterMillis ?: retryDelaysMillis[attempt])
                attempt++
            }
        }
    }

    private suspend fun awaitCompletion(request: Request): String =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(connectionFailure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use(::readCompletion)
                        continuation.resume(result)
                    } catch (failure: AiFailure) {
                        continuation.resumeWithException(failure)
                    } catch (error: IOException) {
                        continuation.resumeWithException(connectionFailure(error))
                    } catch (_: Exception) {
                        continuation.resumeWithException(AiFailure("未收到可用的服务响应。"))
                    }
                }
            })
        }

    suspend fun test(use: AiUse, endpoint: AiEndpoint) =
        complete(use, endpoint, AiPrompt("回复一句简短问候。", "你好。", 32))

    private fun readCompletion(response: Response): String {
        if (!response.isSuccessful) throw AiFailure(when (response.code) {
            401 -> "API Key 无效或已过期。"
            402 -> "服务余额不足。"
            403, 451 -> "服务拒绝请求（HTTP ${response.code}）。"
            429 -> "服务请求过多，请稍后重试。"
            else -> "服务未完成请求（HTTP ${response.code}）。"
        }, retryable = response.code == 429 || response.code in 500..599,
            retryAfterMillis = retryAfterMillis(response.header("Retry-After")
                ?: response.header(DEFERRED_RETRY_AFTER)))
        val source = response.body?.source() ?: throw AiFailure("服务返回空响应。")
        if (source.request(524_289L)) throw AiFailure("服务响应超出大小限制。")
        val choice = JSONObject(source.readUtf8()).getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        if (choice.optString("finish_reason") == "content_filter" ||
            (!message.isNull("refusal") && message.optString("refusal").isNotBlank())) {
            throw AiFailure("服务因内容审核拒绝了请求。")
        }
        if (choice.optString("finish_reason") == "length") {
            throw AiFailure("服务输出达到了长度限制，请缩小生成范围。", truncated = true)
        }
        if (choice.optString("finish_reason") != "stop") throw AiFailure("服务未完成生成，请重试。")
        return message.getString("content").trim().takeIf(String::isNotBlank)
            ?: throw AiFailure("服务返回了空结果。")
    }

    private fun message(role: String, content: String) = JSONObject().put("role", role).put("content", content)
}
