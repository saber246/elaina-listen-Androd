package com.elainalisten.ai

import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONException
import org.json.JSONObject

internal class StoryGenerationController(
    private val dao: StoryDao,
    private val enabled: () -> Boolean,
    private val request: suspend (AiPrompt) -> String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private class Run(var pause: Boolean = false, var job: Job? = null)
    private val active = MutableStateFlow<Map<String, String>>(emptyMap())
    val activeChapters = active.asStateFlow()
    private val runs = mutableMapOf<String, Run>()
    private val recovery = scope.async { dao.recover() }

    suspend fun json(prompt: AiPrompt): JSONObject {
        if (!enabled()) throw AiFailure("请先开启 AI 功能。")
        return parseStoryJson(request(prompt))
    }

    suspend fun createDraft(basis: String): String {
        val work = StoryWork(title = "", basis = basis)
        val result = json(draftPrompt(basis)).draft(work)
        currentCoroutineContext().ensureActive()
        dao.create(result)
        return work.id
    }

    suspend fun analyzeStyle(workKey: String, name: String, sample: StyleSample) {
        val input = JSONObject().put("name", name).put("samples", sample.text)
        val result = json(storyJson(
            "分析小说抽象风格。返回 style（文风、语言密度、描写与对话特点）和 pacing（开篇速度、冲突频率、推进和章节节奏）。不得引用样本原句。",
            input.toString(), 1536,
        ))
        val profile = FavoriteStyleProfile(workKey, result.required("style"), result.required("pacing"), sample.hash)
        currentCoroutineContext().ensureActive()
        dao.saveProfile(profile)
    }

    suspend fun previewChapter(
        story: Story, chapter: StoryChapter, original: String, append: Boolean,
        mode: String = if (append) "续写本章正文" else "重写整个章节",
    ): StoryBody {
        val response = json(chapterPrompt(story, chapter, mode, original))
        val generated = response.required("body")
        return StoryBody(if (append && original.isNotBlank()) "$original\n\n$generated" else generated,
            response.required("summary"))
    }

    fun start(id: String, retryChapter: String? = null) {
        if (id in runs) return
        val run = Run()
        runs[id] = run
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var current: StoryChapter? = null
            try {
                recovery.await()
                if (!enabled()) throw AiFailure("请先开启 AI 功能。")
                setStage(id, StoryStage.Running)
                var retry = retryChapter
                while (!run.pause) {
                    val story = dao.find(id) ?: return@launch
                    if (run.pause) break
                    val chapter = (retry?.let { key ->
                        story.chapters.firstOrNull { it.id == key && it.body.isBlank() && !it.manual }
                    } ?: story.pending) ?: break
                    retry = null
                    current = chapter
                    active.value = active.value + (id to chapter.id)
                    if (story.work.outline.isBlank() || chapter.title.isBlank() || chapter.outline.isBlank()) {
                        throw AiFailure("请先补全总大纲、章节标题和章节大纲。")
                    }
                    val limit = storyLimit(chapter.target)
                    val generated = previewChapter(story, chapter, "", append = false)
                    val result = if (storyWords(generated.body) > limit) {
                        currentCoroutineContext().ensureActive()
                        previewChapter(story, chapter, generated.body, append = false,
                            mode = "压缩本章正文至不超过 ${chapter.target} 字，保留情节")
                    } else generated
                    val body = result.body
                    val summary = result.summary
                    val words = storyWords(body)
                    if (words > limit) throw AiFailure("正文超过 $limit 字。")
                    currentCoroutineContext().ensureActive()
                    dao.edit(id) { latest ->
                        latest.copy(chapters = latest.chapters.map {
                            if (it.id == chapter.id && it.body.isBlank() && !it.manual && it.target == chapter.target) {
                                it.copy(body = body, summary = summary, words = words, error = "")
                            } else it
                        })
                    }
                    current = null
                }
                setStage(id, if (dao.find(id)?.pending == null) StoryStage.Done else StoryStage.Paused)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { setStage(id, StoryStage.Paused) }
                throw cancelled
            } catch (failure: Exception) {
                val message = storyError(failure)
                dao.edit(id) { latest ->
                    latest.copy(work = latest.work.copy(stage = StoryStage.Failed.name), chapters = latest.chapters.map {
                        if (it.id == current?.id && it.body.isBlank() && !it.manual) it.copy(error = message) else it
                    })
                }
            } finally {
                active.value = active.value - id
                runs.remove(id)
            }
        }
        run.job = job
        job.start()
    }

    fun pause(id: String) { runs[id]?.pause = true }
    fun cancel(id: String) { runs[id]?.job?.cancel() }

    private suspend fun setStage(id: String, stage: StoryStage) {
        if (dao.find(id) != null) dao.edit(id) { it.copy(work = it.work.copy(stage = stage.name)) }
    }
}

internal fun storyError(failure: Exception): String = when (failure) {
    is AiFailure -> failure.description
    is JSONException -> "服务返回的 JSON 结构无效。"
    else -> {
        // Arbitrary exception messages may echo supplied content or credentials.
        val message = when (val original = failure.message) {
            null -> "(无消息)"
            "Check failed.", "Required value was null.", "Failed requirement." -> original
            else -> "(消息已隐去)"
        }
        Log.w("StoryGeneration", "${failure.javaClass.name}: $message")
        "操作失败，已有内容已保留。"
    }
}
