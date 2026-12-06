package com.elainalisten.ai

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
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

internal class AiFailure(val description: String, val truncated: Boolean = false) : IOException(description)

internal class AiClient(
    private val settings: AiSettings,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(90, TimeUnit.SECONDS).build(),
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
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(AiFailure("连接失败或超时，请检查网络后重试。"))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use(::readCompletion)
                        continuation.resume(result)
                    } catch (failure: AiFailure) {
                        continuation.resumeWithException(failure)
                    } catch (_: Exception) {
                        continuation.resumeWithException(AiFailure("未收到可用的服务响应。"))
                    }
                }
            })
        }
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
        })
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
