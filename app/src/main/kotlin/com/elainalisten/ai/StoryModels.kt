package com.elainalisten.ai

import androidx.room.*
import java.util.UUID

internal fun storyId() = UUID.randomUUID().toString()

internal enum class StoryStage(val label: String) {
    Draft("故事草稿"), Outline("大纲编辑"), Running("正文生成中"),
    Paused("已暂停"), Done("已完成"), Failed("生成失败")
}

@Entity(tableName = "story_works")
internal data class StoryWork(
    @PrimaryKey val id: String = storyId(),
    val title: String,
    val introduction: String = "",
    val direction: String = "",
    val basis: String = "{}",
    val chapterCount: Int = 8,
    val target: Int = 12000,
    val outline: String = "",
    val stage: String = StoryStage.Draft.name,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "story_people", foreignKeys = [
    ForeignKey(entity = StoryWork::class, parentColumns = ["id"], childColumns = ["workId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("workId")])
internal data class StoryPerson(
    @PrimaryKey val id: String = storyId(),
    val workId: String,
    val position: Int,
    val name: String = "",
    val identity: String = "",
    val personality: String = "",
    val goal: String = "",
    val relations: String = "",
)

@Entity(tableName = "story_chapters", foreignKeys = [
    ForeignKey(entity = StoryWork::class, parentColumns = ["id"], childColumns = ["workId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("workId")])
internal data class StoryChapter(
    @PrimaryKey val id: String = storyId(),
    val workId: String,
    val position: Int,
    val title: String = "",
    val outline: String = "",
    val target: Int = 1500,
    val body: String = "",
    val summary: String = "",
    val words: Int = 0,
    val manual: Boolean = false,
    val error: String = "",
    @ColumnInfo(defaultValue = "'[]'") val tags: String = "[]",
)

internal data class Story(
    @Embedded val work: StoryWork,
    @Relation(parentColumn = "id", entityColumn = "workId") val people: List<StoryPerson>,
    @Relation(parentColumn = "id", entityColumn = "workId") val chapters: List<StoryChapter>,
) {
    val orderedPeople get() = people.sortedBy { it.position }
    val orderedChapters get() = chapters.sortedBy { it.position }
    val pending get() = orderedChapters.firstOrNull { it.body.isBlank() && !it.manual }
    val words get() = chapters.sumOf { it.words.toLong() }
}

internal fun storyWords(text: String): Int = text.codePoints().filter {
    !Character.isWhitespace(it) && !Character.isSpaceChar(it) && it != 0x85
}.count().toInt()

internal fun storyLimit(target: Int): Long = target.toLong() * 6 / 5


internal data class StoryBody(val body: String, val summary: String)
