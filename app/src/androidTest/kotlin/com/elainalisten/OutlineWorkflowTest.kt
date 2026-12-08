package com.elainalisten

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.ai.*
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.FavoriteWork
import com.elainalisten.data.InterestTag
import com.elainalisten.ui.moveStoryRow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OutlineWorkflowTest {
    private fun database() = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, BookmarkDatabase::class.java,
    ).build()

    private suspend fun withDatabase(test: suspend (BookmarkDatabase) -> Unit) {
        val db = database()
        try {
            test(db)
        } finally {
            db.close()
        }
    }

    private val draft = """{"title":"书旅","introduction":"简介","direction":"寻找失落的图书","people":[
        {"name":"林","identity":"旅人","personality":"谨慎","goal":"寻找图书","relations":"友人"}]}"""
    private val response = """{"body":"正文","summary":"截至本章的摘要"}"""

    @Test
    fun eligibleInputsAndLocalStyleUseOnlyExplicitlySelectedFavorites() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val article = ReadableArticle("喜欢", null, listOf(Chapter("正文",
                listOf("开头" + "甲".repeat(6500), "中部" + "🦊".repeat(3000), "乙".repeat(6500) + "结尾"))))
            val bookmark = Bookmark("saved", "收藏", null, Bookmark.encodeArticle(article),
                0, 0, 0, 0, 0, "", 1f, 1)
            db.bookmarks().insert(bookmark)
            db.recommendations().putInterests(listOf(InterestTag("停用", 9.0, blocked = true),
                InterestTag("删除", 8.0, deleted = true), InterestTag("旅行", 3.0), InterestTag("幻想", 2.0)))
            assertEquals(listOf("旅行", "幻想"), dao.tags().first().map { it.tag })
            assertTrue(dao.references().first().isEmpty())
            val favorite = FavoriteWork("favorite", bookmark.copy(title = "喜欢"))
            db.bookmarks().saveFavorite(favorite)
            assertEquals(listOf("favorite"), dao.references().first().map { it.workKey })

            val received = CompletableDeferred<AiPrompt>()
            val controller = StoryGenerationController(dao, { true }, {
                received.complete(it)
                awaitCancellation()
            }, this)
            val sample = styleSample(favorite)
            assertTrue(sample.text.length <= 12000)
            assertTrue(sample.text.startsWith("开头"))
            assertTrue(sample.text.endsWith("结尾"))
            assertFalse(received.isCompleted)
            assertTrue(dao.profiles().first().isEmpty())
            val old = FavoriteKnowledgeEntry("favorite", "旧文风", "旧节奏", "以前")
            dao.saveProfile(old)
            val job = launch { controller.analyzeStyle("favorite", "喜欢", sample) }
            val payload = JSONObject(withTimeout(5000) { received.await() }.input)
            assertEquals(setOf("name", "samples"), payload.keys().asSequence().toSet())
            assertEquals(sample.text, payload.getString("samples"))
            job.cancelAndJoin()
            assertEquals(old, dao.profiles().first().single())
        }
        Unit
    }

    @Test
    fun draftRequestsRespectCancellationFailureAndAiDisabled() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            var enabled = false
            var requests = 0
            var reply = "{bad"
            val waiting = CompletableDeferred<Unit>()
            val controller = StoryGenerationController(dao, { enabled }, {
                requests++
                if (reply.isEmpty()) {
                    waiting.complete(Unit)
                    awaitCancellation()
                }
                reply
            }, this)
            assertTrue(runCatching { controller.createDraft("{}") }.isFailure)
            assertEquals(0, requests)
            enabled = true
            assertTrue(runCatching { controller.createDraft("{}") }.isFailure)
            assertTrue(dao.stories().first().isEmpty())
            reply = ""
            val job = launch { controller.createDraft("{}") }
            withTimeout(5000) { waiting.await() }
            job.cancelAndJoin()
            assertTrue(dao.stories().first().isEmpty())
            reply = draft
            val id = controller.createDraft("{}")
            enabled = false
            dao.edit(id) { it.copy(work = it.work.copy(title = "手动改名")) }
            assertEquals("手动改名", dao.find(id)?.work?.title)
            assertEquals("林", dao.find(id)?.people?.single()?.name)
        }
        Unit
    }

    @Test
    fun peopleAndChapterIdentitySurviveIndependentEditsAndReordering() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val work = StoryWork(title = "书旅", chapterCount = 2, target = 20)
            val first = StoryPerson(workId = work.id, position = 0, name = "林")
            val second = StoryPerson(workId = work.id, position = 1, name = "李")
            dao.create(Story(work, listOf(first), emptyList()))
            dao.edit(work.id) { it.copy(people = listOf(first.copy(goal = "找到图书"), second)) }
            assertEquals("找到图书", dao.find(work.id)?.orderedPeople?.first()?.goal)
            dao.edit(work.id) { it.copy(people = it.people.map { row -> if (row.id == second.id) row.copy(name = "周") else row }) }
            assertEquals(listOf("林", "周"), dao.find(work.id)?.orderedPeople?.map { it.name })
            dao.edit(work.id) { it.copy(people = it.people.filter { row -> row.id != first.id }) }
            assertEquals(second.id, dao.find(work.id)?.people?.single()?.id)

            val story = checkNotNull(dao.find(work.id))
            fun plan(targets: List<Int>) = JSONObject().put("outline", "总纲").put("chapters", JSONArray(targets.mapIndexed { i, target ->
                JSONObject().put("title", "章节$i").put("outline", "开头$i").put("target", target)
            }))
            assertTrue(runCatching { plan(listOf(20)).plan(story) }.isFailure)
            assertTrue(runCatching { plan(listOf(7, 9)).plan(story) }.isFailure)
            val (_, rows) = plan(listOf(7, 13)).plan(story)
            assertEquals(20, rows.sumOf { it.target })
            dao.edit(work.id) { it.copy(chapters = rows) }
            dao.saveBody(work.id, rows[1].id, StoryBody("章二原文", ""), true)
            val inserted = StoryChapter(workId = work.id, position = 1, target = 9)
            dao.edit(work.id) { current ->
                val reordered = (current.orderedChapters.take(1) + inserted + current.orderedChapters.drop(1))
                    .moveStoryRow({ it.id == rows[1].id }, -1).mapIndexed { i, row -> row.copy(position = i) }
                current.copy(chapters = reordered)
            }
            dao.edit(work.id) { current ->
                current.copy(work = current.work.copy(outline = "新总大纲"), chapters = current.orderedChapters
                    .filter { it.id != rows[0].id }.mapIndexed { i, row -> row.copy(position = i, outline = "新大纲") })
            }
            val remaining = checkNotNull(dao.find(work.id)).orderedChapters
            assertEquals(listOf(rows[1].id, inserted.id), remaining.map { it.id })
            assertEquals(listOf("章二原文", ""), remaining.map { it.body })
        }
        Unit
    }

    @Test
    fun generationPauseCancelFailureAndRecoveryKeepSavedContent() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val work = StoryWork(title = "书旅", stage = StoryStage.Outline.name, outline = "总纲")
            val rows = List(4) { i -> StoryChapter(workId = work.id, position = i, title = "章节$i", outline = "寻找图书", target = 2) }
            dao.create(Story(work, emptyList(), emptyList()))
            dao.edit(work.id) { it.copy(chapters = rows) }
            dao.saveBody(work.id, rows[0].id, StoryBody("人写", ""), true)

            val entered = kotlinx.coroutines.channels.Channel<Int>(4)
            val replies = kotlinx.coroutines.channels.Channel<String>()
            var requests = 0
            val controller = StoryGenerationController(dao, { true }, { prompt ->
                if (JSONObject(prompt.input).has("knowledgeTags")) {
                    """{"tags":["旅行"]}"""
                } else {
                    entered.send(++requests)
                    replies.receive()
                }
            }, this)
            suspend fun stage(value: StoryStage) = withTimeout(5000) {
                dao.stories().first { it.single().work.stage == value.name }.single()
            }
            controller.start(work.id)
            assertEquals(1, withTimeout(5000) { entered.receive() })
            controller.pause(work.id)
            replies.send(response)
            assertEquals(listOf("人写", "正文", "", ""), stage(StoryStage.Paused).orderedChapters.map { it.body })
            withTimeout(5000) { controller.activeChapters.first { it.isEmpty() } }

            controller.start(work.id)
            assertEquals(2, withTimeout(5000) { entered.receive() })
            controller.cancel(work.id)
            assertEquals(listOf("人写", "正文", "", ""), stage(StoryStage.Paused).orderedChapters.map { it.body })
            withTimeout(5000) { controller.activeChapters.first { it.isEmpty() } }

            controller.start(work.id)
            assertEquals(3, withTimeout(5000) { entered.receive() })
            replies.send("""{"body":"超限结果","summary":"摘要"}""")
            assertEquals(4, withTimeout(5000) { entered.receive() })
            replies.send("""{"body":"超限结果","summary":"摘要"}""")
            val failed = stage(StoryStage.Failed).orderedChapters
            assertEquals(listOf("人写", "正文", "", ""), failed.map { it.body })
            assertTrue(failed[2].error.contains("超过"))
            dao.edit(work.id) { it.copy(work = it.work.copy(stage = StoryStage.Running.name)) }
            dao.recover()
            assertEquals("正文", stage(StoryStage.Paused).orderedChapters[1].body)
        }
        Unit
    }

    @Test
    fun generationChoosesAndPersistsTagsBeforeWriting() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val work = StoryWork(title = "书旅", outline = "总纲",
                basis = """{"tags":["幻想"],"requirements":"第一人称","references":[{"summary":"参考摘要"}]}""")
            val chapter = StoryChapter(workId = work.id, position = 0, title = "章节", outline = "寻找图书")
            dao.create(Story(work, emptyList(), emptyList()))
            dao.saveChapters(listOf(chapter))
            db.recommendations().putInterests(listOf(InterestTag("悬疑", 1.0, blocked = true)))
            for ((key, name) in listOf("a" to "甲作品", "b" to "乙作品")) {
                val bookmark = Bookmark(key, name, null, "{}", 0, 0, 0, 0, 0, "", 1f, 1)
                db.bookmarks().saveFavorite(FavoriteWork(key, bookmark))
                dao.saveProfile(FavoriteKnowledgeEntry(key, "文风", "节奏", "hash",
                    summary = "知识库摘要", tags = """["旅行","悬疑"]"""))
            }
            val calls = mutableListOf<JSONObject>()
            val controller = StoryGenerationController(dao, { true }, { prompt ->
                val input = JSONObject(prompt.input)
                calls.add(input)
                if (calls.size == 1) {
                    """{"tags":["旅行","悬疑"]}"""
                } else {
                    assertEquals(listOf("旅行"), JSONArray(
                        checkNotNull(dao.find(work.id)).chapters.single().tags).tagStrings())
                    response
                }
            }, this)
            controller.start(work.id)
            val done = withTimeout(5000) { dao.stories().first { it.single().work.stage == StoryStage.Done.name } }
            assertEquals(2, calls.size)
            assertEquals(setOf("title", "outline", "tags", "requirements", "knowledgeTags"),
                calls[0].keys().asSequence().toSet())
            val knowledge = calls[0].getJSONArray("knowledgeTags").objects().single()
            assertEquals("旅行", knowledge.getString("tag"))
            assertEquals(setOf("甲作品", "乙作品"), knowledge.getJSONArray("works").tagStrings().toSet())
            assertEquals(listOf("旅行"), calls[1].getJSONArray("chapterTags").tagStrings())
            assertEquals(listOf("旅行"), JSONArray(done.single().chapters.single().tags).tagStrings())
        }
        Unit
    }

    @Test
    fun outlineKeepsReferenceDetailsButChapterKeepsOnlyStyleAndPacing() {
        val basis = """{"tags":["幻想"],"requirements":"第一人称","references":[{"name":"参考作品","summary":"参考摘要","tags":["悬疑"],"style":"冷峻","pacing":"舒缓"}]}"""
        val work = StoryWork(title = "书旅", basis = basis, chapterCount = 1, target = 20)
        val chapter = StoryChapter(workId = work.id, position = 0, title = "第一章", outline = "寻找旧书", target = 20)
        val story = Story(work, emptyList(), listOf(chapter))

        val outlineReference = JSONObject(outlinePrompt(story).input)
            .getJSONObject("basis").getJSONArray("references").getJSONObject(0)
        assertEquals("参考摘要", outlineReference.getString("summary"))
        assertEquals(listOf("悬疑"), outlineReference.getJSONArray("tags").let { JSONArray(it.toString()).tagStrings() })

        val chapterReference = JSONObject(chapterPrompt(story, chapter, "写作").input)
            .getJSONObject("basis").getJSONArray("references").getJSONObject(0)
        assertEquals(setOf("name", "style", "pacing"), chapterReference.keys().asSequence().toSet())
        assertEquals("冷峻", chapterReference.getString("style"))
        assertEquals("舒缓", chapterReference.getString("pacing"))
        assertEquals(basis, story.work.basis)
    }

    @Test
    fun tagSelectionFailureFallsBackToUntaggedChapter() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val work = StoryWork(title = "书旅", outline = "总纲")
            val chapter = StoryChapter(workId = work.id, position = 0, title = "章节", outline = "寻找图书")
            dao.create(Story(work, emptyList(), emptyList()))
            dao.saveChapters(listOf(chapter))
            var writingRequested = false
            val controller = StoryGenerationController(dao, { true }, { prompt ->
                if (JSONObject(prompt.input).has("knowledgeTags")) throw AiFailure("选标签失败")
                writingRequested = true
                response
            }, this)
            controller.start(work.id)
            // Collect after starting so the terminal state cannot be missed.
            val completed = withTimeout(5000) {
                dao.stories().first { it.single().work.stage == StoryStage.Done.name }
            }.single()
            assertTrue(writingRequested)
            assertEquals("[]", completed.chapters.single().tags)
            assertEquals("正文", completed.chapters.single().body)
        }
        Unit
    }

    @Test
    fun tagSelectionCancellationDoesNotWriteChapter() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val work = StoryWork(title = "书旅", outline = "总纲")
            val chapter = StoryChapter(workId = work.id, position = 0, title = "章节", outline = "寻找图书")
            dao.create(Story(work, emptyList(), emptyList()))
            dao.saveChapters(listOf(chapter))
            var writingRequested = false
            val controller = StoryGenerationController(dao, { true }, { prompt ->
                if (JSONObject(prompt.input).has("knowledgeTags")) throw CancellationException("stop")
                writingRequested = true
                response
            }, this)
            controller.start(work.id)
            withTimeout(5000) { controller.activeChapters.first { it.isEmpty() } }
            assertFalse(writingRequested)
            val saved = checkNotNull(dao.find(work.id))
            assertEquals("", saved.chapters.single().body)
            assertEquals("", saved.chapters.single().error)
        }
        Unit
    }

    @Test
    fun batchContinuesPastFailureAndCleansReturnedTags() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val bookmark = Bookmark("saved", "收藏", null, "{}", 0, 0, 0, 0, 0, "", 1f, 1)
            val favorites = (1..3).map { index ->
                FavoriteWork("work-$index", bookmark.copy(title = "作品$index"))
            }
            val calls = mutableListOf<String>()
            val tags = listOf("过".repeat(13)) + (1..10).map { "标签$it" }
            val controller = StoryGenerationController(dao, { true }, { prompt ->
                assertEquals(2048, prompt.maxTokens)
                val name = JSONObject(prompt.input).getString("name")
                calls.add(name)
                if (name == "作品2") throw AiFailure("模拟请求失败。")
                JSONObject().put("summary", "摘".repeat(320)).put("tags", JSONArray(tags))
                    .put("style", "文风").put("pacing", "节奏").toString()
            }, this)
            val progress = mutableListOf<Int>()
            controller.generateMissingProfiles(favorites.map { it to Result.success(StyleSample("hash", "样本")) },
                { false }, { progress.add(it) })
            assertEquals(listOf(1, 2, 3), progress)
            assertEquals(listOf("作品1", "作品2", "作品3"), calls)
            val entries = dao.profiles().first().associateBy { it.workKey }
            assertEquals("模拟请求失败。", entries.getValue("work-2").lastError)
            for (key in listOf("work-1", "work-3")) {
                val entry = entries.getValue(key)
                assertEquals("摘".repeat(300), entry.summary)
                assertEquals((1..8).map { "标签$it" }, JSONArray(entry.tags).tagStrings())
            }
        }
        Unit
    }

    @Test
    fun cancelledBatchDoesNotRecordProfileFailure() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val bookmark = Bookmark("saved", "收藏", null, "{}", 0, 0, 0, 0, 0, "", 1f, 1)
            val favorite = FavoriteWork("cancelled-work", bookmark.copy(title = "作品"))
            dao.saveProfile(FavoriteKnowledgeEntry(favorite.workKey, "旧文风", "旧节奏", "old-hash", summary = "已有摘要"))
            val controller = StoryGenerationController(dao, { true }, { throw CancellationException("stop") }, this)
            val failure = runCatching {
                controller.generateMissingProfiles(listOf(favorite to Result.success(StyleSample("hash", "样本"))),
                    { false }, {})
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            val profile = checkNotNull(dao.profile(favorite.workKey))
            assertEquals("", profile.lastError)
            assertEquals("已有摘要", profile.summary)
        }
        Unit
    }

    @Test
    fun chapterPreviewRequiresExplicitSaveAndChecksUnicodeLimit() = runBlocking {
        withDatabase { db ->
            val dao = db.stories()
            val work = StoryWork(title = "书旅")
            val chapter = StoryChapter(workId = work.id, position = 0, body = "人工", target = 2, manual = true)
            dao.create(Story(work, emptyList(), emptyList()))
            dao.edit(work.id) { it.copy(chapters = listOf(chapter)) }
            val controller = StoryGenerationController(dao, { true }, { response }, this)
            val current = checkNotNull(dao.find(work.id))
            val preview = controller.previewChapter(current, chapter, chapter.body, false)
            assertEquals("人工", dao.find(work.id)?.chapters?.single()?.body)
            assertEquals(2, storyWords(" 🦊\u00a0 文\u3000"))
            assertTrue(runCatching { dao.saveBody(work.id, chapter.id, StoryBody("🦊 文 京", ""), false) }.isFailure)
            assertEquals("人工", dao.find(work.id)?.chapters?.single()?.body)
            dao.saveBody(work.id, chapter.id, preview, false)
            assertEquals("正文", dao.find(work.id)?.chapters?.single()?.body)
        }
        Unit
    }
}
