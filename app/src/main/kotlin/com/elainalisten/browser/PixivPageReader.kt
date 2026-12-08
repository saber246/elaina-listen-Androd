package com.elainalisten.browser

import com.elainalisten.article.PixivEntry
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.ReadableArticle
import java.net.URI
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal class PixivPageReader(private val evaluate: suspend (String) -> JSONObject?) {
    suspend fun cover(id: String, onDetail: Boolean, canLoad: suspend (String) -> Boolean): String? {
        val safeId = PixivNovel.validId(id) ?: return null
        val checked = mutableSetOf<String>()
        suspend fun usable(url: String?) = url?.takeIf { isCoverUrl(it) && checked.add(it) && canLoad(it) }
        if (onDetail) {
            val preloaded = evaluate("""
                (() => {
                    if (!['https://www.pixiv.net', 'https://pixiv.net'].includes(location.origin)) return null;
                    const meta = document.querySelector('meta[name="meta-preload-data"],meta#meta-preload-data');
                    if (!meta || meta.content.length > 5500000) return null;
                    try {
                        return {coverUrl: JSON.parse(meta.content).novel?.['$safeId']?.coverUrl};
                    } catch (_) { return null; }
                })()
            """.trimIndent())?.optString("coverUrl")
            usable(preloaded)?.let { return it }
        }
        val remote = response("/ajax/novel/$safeId")?.optJSONObject("body")?.optString("coverUrl")
        usable(remote)?.let { return it }
        if (!onDetail) return null
        val page = evaluate("""
            (() => {
                if (!['https://www.pixiv.net', 'https://pixiv.net'].includes(location.origin)) return null;
                const image = document.querySelector('meta[property="og:image"][content]')?.content?.trim();
                try { return image ? {coverUrl: new URL(image, location.href).href} : null; }
                catch (_) { return null; }
            })()
        """.trimIndent())?.optString("coverUrl")
        return usable(page)
    }

    private fun isCoverUrl(url: String): Boolean = WebAddress.isAllowed(url) &&
        (PixivNovel.isOrigin(url) || URI(url).host.endsWith(".pximg.net", ignoreCase = true))

    suspend fun novel(id: String, usePreload: Boolean): ReadableArticle? {
        val safeId = PixivNovel.validId(id) ?: return null
        if (usePreload) {
            val preloaded = evaluate("""
                (() => {
                    if (!['https://www.pixiv.net', 'https://pixiv.net'].includes(location.origin)) return null;
                    const meta = document.querySelector('meta[name="meta-preload-data"],meta#meta-preload-data');
                    if (!meta || meta.content.length > 5500000) return null;
                    try {
                        const record = JSON.parse(meta.content).novel?.['$safeId'];
                        if (!record || typeof record.content !== 'string' || record.content.length > 300000) return null;
                        return record;
                    } catch (_) { return null; }
                })()
            """.trimIndent())?.let { PixivNovel.parse(safeId, it) }
            if (preloaded != null) {
                if (preloaded.officialTags.isNotEmpty() && preloaded.authorId != null && preloaded.authorName != null) {
                    return preloaded
                }
                val details = withTimeoutOrNull(3_000) { response("/ajax/novel/$safeId") }
                    ?.optJSONObject("body") ?: return preloaded
                return preloaded.copy(
                    officialTags = preloaded.officialTags.ifEmpty { PixivNovel.tags(details) },
                    authorId = preloaded.authorId ?: PixivNovel.validId(details.optString("userId")),
                    authorName = preloaded.authorName ?: PixivNovel.authorName(details),
                )
            }
        }
        val body = response("/ajax/novel/$safeId")?.optJSONObject("body") ?: return null
        return PixivNovel.parse(safeId, body)
    }

    suspend fun catalog(id: String, includeUnavailable: Boolean): List<PixivEntry>? {
        val safeId = PixivNovel.validId(id) ?: return null
        val body = response("/ajax/novel/series/$safeId/content_titles")?.optJSONArray("body") ?: return null
        return PixivNovel.catalog(body, includeUnavailable).takeIf(List<PixivEntry>::isNotEmpty)
    }

    suspend fun response(path: String, reportStatus: Boolean = false): JSONObject? =
        request(path, reportStatus, null)?.optJSONObject("value")?.takeIf { it.opt("error") == false }

    suspend fun html(path: String, origin: String): String? =
        request(path, true, origin)?.optString("value")?.takeIf(String::isNotBlank)

    private suspend fun request(path: String, reportStatus: Boolean, htmlOrigin: String?): JSONObject? {
        require(path.startsWith("/") && !path.startsWith("//"))
        val origins = htmlOrigin?.let { "[${JSONObject.quote(it)}]" } ?: "['https://www.pixiv.net', 'https://pixiv.net']"
        val key = JSONObject.quote("elainaPixiv-${UUID.randomUUID()}")
        val target = JSONObject.quote(path)
        val started = evaluate("""
            (() => {
                if (!$origins.includes(location.origin)) return null;
                const key = $key;
                const controller = new AbortController();
                const deadline = setTimeout(() => controller.abort(), 9000);
                window[key] = {pending: true};
                (async () => {
                    try {
                        const reply = await fetch(location.origin + $target, {
                            credentials: 'same-origin', redirect: 'error', signal: controller.signal
                        });
                        if (!reply.ok || reply.status === 202) {
                            window[key] = {status: reply.status};
                            return;
                        }
                        if (!reply.body) throw new Error();
                        const reader = reply.body.getReader();
                        const decoder = new TextDecoder();
                        let text = '', size = 0;
                        for (;;) {
                            const chunk = await reader.read();
                            if (chunk.done) break;
                            size += chunk.value.byteLength;
                            if (size > 3500000) throw new Error();
                            text += decoder.decode(chunk.value, {stream: true});
                        }
                        const payload = text + decoder.decode();
                        window[key] = {value: ${if (htmlOrigin == null) "JSON.parse(payload)" else "payload"}};
                    } catch (error) {
                        window[key] = {failed: true, timedOut: error.name === 'AbortError'};
                    } finally {
                        clearTimeout(deadline);
                    }
                })();
                return {started: true};
            })()
        """.trimIndent()) ?: return null
        if (!started.optBoolean("started")) return null
        val reply = withTimeoutOrNull(11_000) {
            var result: JSONObject
            do {
                delay(150)
                result = evaluate("""
                    (() => {
                        const result = window[$key] || {failed: true};
                        if (!result.pending) delete window[$key];
                        return result;
                    })()
                """.trimIndent()) ?: return@withTimeoutOrNull null
            } while (result.optBoolean("pending"))
            result
        }
        if (reportStatus) {
            if (reply == null || reply.optBoolean("timedOut")) throw SocketTimeoutException()
            if (reply.has("status")) throw RecommendationHttpError(reply.optInt("status"))
        }
        return reply
    }
}
