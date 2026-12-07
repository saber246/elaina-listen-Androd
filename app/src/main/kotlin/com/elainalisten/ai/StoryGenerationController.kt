package com.elainalisten.ai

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
        return try {
            JSONObject(request(prompt))
        } catch (_: JSONException) {
            throw AiFailure("服务返回的 JSON 结构无效。")
        }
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

    suspend fun previewChapter(story: Story, chapter: StoryChapter, original: String, append: Boolean): StoryBody {
        val mode = if (append) "续写本章正文" else "重写整个章节"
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
                    val result = previewChapter(story, chapter, "", append = false)
                    val body = result.body
                    val summary = result.summary
                    val words = storyWords(body)
                    if (words > storyLimit(chapter.target)) throw AiFailure("正文超过 ${storyLimit(chapter.target)} 字。")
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
    else -> "操作失败，已有内容已保留。"
}
