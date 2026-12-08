package com.elainalisten.comic.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.elainalisten.comic.source.ComicSourceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ComicDownloadRange(val workId: String, val chapterId: String? = null) {
    val id: String get() = "${workId.length}:$workId:${chapterId.orEmpty()}"
}

internal data class ComicDownloadEstimate(val pages: Int, val bytes: Long, val unknown: Int)

internal class ComicDownloads(
    context: Context,
    private val dao: ComicDao,
    private val images: ComicImages,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings = context.getSharedPreferences("comic-settings", 0)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val controls = Mutex()
    private val _wifiOnly = MutableStateFlow(settings.getBoolean("wifi-only", true))
    val wifiOnly = _wifiOnly.asStateFlow()

    private var active: Pair<String, Job>? = null

    init {
        scope.launch {
            dao.downloads().combine(wifiOnly) { tasks, wifi -> tasks to wifi }.collect { (tasks, _) ->
                val next = tasks.firstOrNull { it.status in automatic } ?: return@collect
                controls.withLock {
                    if (active == null) start(next)
                }
            }
        }
    }

    fun close() = scope.cancel()

    fun wifiOnly(value: Boolean) {
        settings.edit().putBoolean("wifi-only", value).apply()
        _wifiOnly.value = value
    }

    suspend fun allPages(range: ComicDownloadRange): List<ComicPage> =
        dao.chapters(range.workId).filter { range.chapterId == null || it.chapterId == range.chapterId }.flatMap {
            dao.pages(range.workId, it.chapterId).take(it.pageCount)
        }

    suspend fun estimate(ranges: List<ComicDownloadRange>): ComicDownloadEstimate {
        val pending = dao.downloads().first().filter { it.status in automatic }.map { ComicDownloadRange(it.workId, it.chapterId) }
        val reserved = pending.flatMap { allPages(it) }.toSet()
        val pages = ranges.flatMap { allPages(it) }.distinct().filterNot { it.complete || it in reserved }
        return ComicDownloadEstimate(pages.size, pages.sumOf { it.estimatedBytes ?: 0L }, pages.count { it.estimatedBytes == null })
    }

    suspend fun enqueue(ranges: List<ComicDownloadRange>) = controls.withLock {
        val tasks = dao.downloads().first()
        for (range in ranges.distinct()) {
            val work = dao.work(range.workId) ?: continue
            if (work.source == "local") continue
            val pages = allPages(range)
            if (pages.isEmpty() || tasks.any { it.id == range.id && it.status in automatic }) continue
            if (range.chapterId != null && tasks.any { it.workId == work.id && it.chapterId == null && it.status in automatic }) continue
            dao.putDownload(ComicDownload(range.id, work.id, range.chapterId, "queued", System.currentTimeMillis(),
                pages.mapNotNull(ComicPage::estimatedBytes).takeIf { it.size == pages.size }?.sum()))
        }
    }

    suspend fun cancel(task: ComicDownload) = controls.withLock {
        if (active?.first == task.id) active?.second?.cancel()
        dao.putDownload(task.copy(status = "paused"))
    }

    suspend fun remove(task: ComicDownload) = controls.withLock {
        val current = active
        if (current != null) {
            current.second.cancel()
            current.second.join()
            active = null
        }
        val work = dao.work(task.workId) ?: return@withLock
        val pages = allPages(ComicDownloadRange(task.workId, task.chapterId))
        images.remove(work, pages, task.chapterId == null)
        pages.forEach { dao.markPage(it.workId, it.chapterId, it.page, it.reference, null, false) }
        dao.deleteDownload(task.id)
        reconcileWork(work.id)
    }

    suspend fun reconcile() = controls.withLock {
        dao.downloads().first().map(ComicDownload::workId).distinct().forEach { reconcileWork(it) }
    }

    private suspend fun reconcileWork(id: String) {
        val pages = allPages(ComicDownloadRange(id))
        val missing = pages.filterNot(images::hasDownload)
        missing.filter(ComicPage::complete).forEach { dao.markPage(it.workId, it.chapterId, it.page, it.reference, null, false) }
        val missingChapters = missing.map(ComicPage::chapterId).toSet()
        dao.downloads().first().filter { it.workId == id && it.status == "complete" &&
            (it.chapterId in missingChapters || (it.chapterId == null && missing.isNotEmpty())) }
            .forEach { dao.putDownload(it.copy(status = "incomplete", error = "部分图页缺失，请补齐")) }
    }

    private fun start(task: ComicDownload) {
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                download(task)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                dao.putDownload(task.copy(status = "failed", error = (failure as? ComicSourceException)?.message
                    ?: "下载失败，请检查网络后重试"))
            }
        }
        active = task.id to job
        job.invokeOnCompletion {
            scope.launch {
                controls.withLock {
                    if (active?.second === job) active = null
                    if (active == null) dao.downloads().first().firstOrNull { it.status in automatic }?.let(::start)
                }
            }
        }
        job.start()
    }

    private suspend fun download(task: ComicDownload) {
        val work = dao.work(task.workId) ?: return
        val pages = allPages(ComicDownloadRange(task.workId, task.chapterId))
        if (pages.isEmpty()) throw ComicSourceException("请先导入作品图页")
        var state = task.status
        suspend fun status(value: String) {
            if (state != value) {
                dao.putDownload(task.copy(status = value, error = null))
                state = value
            }
        }
        suspend fun ready(bytes: Long) {
            while (true) {
                val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
                when {
                    wifiOnly.value && network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true -> status("wifi")
                    network == null -> status("network")
                    !images.canFit(bytes) -> status("space")
                    else -> {
                        status("running")
                        return
                    }
                }
                delay(4000)
            }
        }
        val needed = pages.filterNot(images::hasDownload)
        if (needed.isNotEmpty()) ready(needed.sumOf { it.estimatedBytes ?: 0L })
        for (page in pages) {
            if (!images.hasDownload(page)) ready(page.estimatedBytes ?: 0)
            val path = try {
                images.pin(page)
            } catch (_: ComicSpaceException) {
                ready(page.estimatedBytes ?: 32L * 1024 * 1024)
                images.pin(page)
            }
            if (dao.markPage(page.workId, page.chapterId, page.page, page.reference, path, true) == 0) {
                throw ComicSourceException("图页清单已变化，请重试")
            }
        }
        if (task.chapterId == null) {
            ready(0)
            images.pinCover(work)
        }
        status("complete")
    }

    companion object {
        private val automatic = setOf("queued", "running", "wifi", "space", "network")
    }
}
