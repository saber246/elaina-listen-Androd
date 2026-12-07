package com.elainalisten

import android.content.res.Configuration
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.article.Chapter
import com.elainalisten.article.ReadableArticle
import com.elainalisten.playback.SleepTimer
import com.elainalisten.playback.ReadingFiles
import com.elainalisten.tts.Voice
import com.elainalisten.ui.theme.AppearancePreferences
import com.elainalisten.ui.theme.DarkMode
import com.elainalisten.ui.theme.ThemeColor
import com.elainalisten.ui.theme.colorScheme
import java.util.UUID
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ListeningPolishTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun storageCleanupReportsOrphanedWavAndPreservesActiveFileAndBookmarks() {
        val activity = compose.activity
        val reading = activity.reading
        val orphan = File(activity.cacheDir, "reading-${UUID.randomUUID()}-${UUID.randomUUID()}.wav")
            .apply { writeBytes(ByteArray(80_000)) }
        val active = ReadingFiles.newSession(activity).apply { writeBytes(ByteArray(16_000)) }
        val article = ReadableArticle("清理保留收藏 ${UUID.randomUUID()}", null,
            listOf(Chapter("清理保留收藏", listOf("河水静静地流。"))))
        val id = runBlocking { reading.putBookmark(article) }
        try {
            compose.onNodeWithTag("tab-my").performClick()
            compose.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
            openStorage()
            compose.onNodeWithTag("clear-reading-cache").performScrollTo().performClick()
            compose.waitUntil(timeoutMillis = 15_000) { !orphan.exists() }
            assertTrue(active.exists())
            assertEquals(article, runBlocking { reading.findBookmark(id)?.readArticle() })
        } finally {
            orphan.delete()
            active.delete()
            runBlocking { reading.removeBookmark(id) }
        }
    }

    @Test
    fun chapterTimerPausesInTheBackgroundAndDoesNotAutoTurnUntilResumed() {
        val reading = compose.activity.reading
        val original = reading.automatic.value
        val article = ReadableArticle("睡眠定时测试", null,
            listOf(Chapter("第一章", listOf("风吹过山谷。")), Chapter("第二章", listOf("月亮缓缓升起。"))))
        try {
            compose.runOnIdle {
                reading.setAutomatic(true)
                reading.setSpeed(2.5f)
                reading.playArticle(article, voice = Voice.AzureXiaoxiao)
                reading.sleepAfterChapter()
            }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            compose.waitUntil(timeoutMillis = 25_000) {
                reading.sleepTimer.value == null && !reading.state.value.playRequested
            }
            assertEquals(0, reading.state.value.chapterIndex)
            assertTrue(reading.state.value.positionMs > 0)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.runOnIdle { reading.togglePlayback() }
            compose.waitUntil(timeoutMillis = 25_000) { reading.state.value.chapterIndex == 1 }
        } finally {
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.runOnIdle {
                reading.pause()
                reading.cancelSleepTimer()
                reading.setSpeed(1f)
                reading.setAutomatic(original)
            }
        }
    }

    @Test
    fun countdownCanExtendCancelAndExpiresThroughTheNormalPausePath() {
        val reading = compose.activity.reading
        val article = ReadableArticle("倒计时暂停", null, listOf(Chapter("倒计时暂停", listOf("故事还在继续。".repeat(8)))))
        compose.runOnIdle { reading.playArticle(article, voice = Voice.AzureXiaoxiao) }
        try {
            compose.onNodeWithTag("mini-player").performClick()
            compose.onNodeWithContentDescription(text(R.string.sleep_title)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.sleep_start)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.sleep_extend)).performScrollTo().performClick()
            compose.onNodeWithTag("sleep-confirm-extension").performClick()
            val extended = reading.sleepTimer.value as SleepTimer.Countdown
            assertTrue(extended.remainingMs > 59 * 60_000)
            compose.onNodeWithText(text(R.string.sleep_cancel)).performScrollTo().performClick()
            assertEquals(null, reading.sleepTimer.value)
            compose.waitUntil(timeoutMillis = 20_000) { reading.state.value.playing && reading.state.value.positionMs > 500 }
            compose.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                reading.setSleepTimer(15)
                readerFadeAndExpire(reading, now)
            }
            compose.waitUntil(timeoutMillis = 10_000) {
                !reading.state.value.playRequested && reading.resume.value?.bookmark?.let {
                    it.title == article.title && it.offsetMs > 0
                } == true
            }
        } finally {
            compose.runOnIdle { reading.pause(); reading.cancelSleepTimer() }
        }
    }

    private fun readerFadeAndExpire(reading: com.elainalisten.playback.ReadingViewModel, start: Long) {
        reading.updateSleepTimer(start + 15 * 60_000 - 400)
        assertTrue(reading.mediaPlayer.volume < 1f && reading.state.value.playRequested)
        reading.updateSleepTimer(start + 15 * 60_000 + 100)
        assertEquals(null, reading.sleepTimer.value)
    }

    @Test
    fun savedReadingHighlightsExactSentencesAfterSeekingAndScrollsToTheMatch() {
        val reading = compose.activity.reading
        val beginning = "第一句很安静。第二句开始了。第三句读完了。"
        val end = "故事结束了。"
        val article = ReadableArticle("逐句高亮 ${UUID.randomUUID()}", null, listOf(
            Chapter("高亮测试", listOf(beginning, "很长的段落不断往下延伸。".repeat(60) + end)),
        ))
        val id = runBlocking { reading.putBookmark(article) }
        try {
            compose.runOnIdle { reading.playArticle(article, voice = Voice.AzureXiaoxiao) }
            compose.waitUntil(timeoutMillis = 20_000) { reading.state.value.readyParts == reading.state.value.totalParts }
            compose.runOnIdle {
                reading.pause()
                reading.seekTo(3_100)
            }
            compose.waitUntil(timeoutMillis = 12_000) { reading.state.value.sentenceRange?.first == 7 }
            compose.onNodeWithTag("mini-player").performClick()
            compose.onNodeWithTag("player-original").performScrollTo().performClick()
            assertHighlighted("第二句开始了。")
            compose.runOnIdle { reading.seekTo(4_900) }
            assertHighlighted("第三句读完了。")
            compose.runOnIdle { reading.seekTo(reading.state.value.readyDurationMs - 500) }
            assertHighlighted(end)
            compose.onNodeWithText(text(R.string.reader_return_to_playback)).assertDoesNotExist()
            compose.waitUntil(timeoutMillis = 5_000, conditionDescription = "the final highlighted word is in the reading viewport") {
                val pixels = compose.onNodeWithTag("article-body").captureToImage().toPixelMap()
                (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y] == Color(0xFFFFF176) } }
            }
        } finally {
            compose.runOnIdle { reading.pause() }
            runBlocking { reading.removeBookmark(id) }
        }
    }

    @Test
    fun legacyThemeAndDarkModePersistIndependentlyAndStarlightStillApplies() {
        val preferences = AppearancePreferences(compose.activity)
        val previous = preferences.darkMode.value
        val previousColor = preferences.color.value
        try {
            compose.onNodeWithText("轻语听书").assertDoesNotExist()
            compose.onNodeWithTag("tab-my").performClick()
            compose.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
            openTheme()
            listOf(R.string.theme_pink, R.string.theme_lavender, R.string.theme_mint, R.string.theme_blue).forEach { label ->
                compose.onNodeWithText(text(label)).assertIsDisplayed()
            }
            compose.onNodeWithText(text(R.string.theme_mint)).performClick().assertIsSelected()
            closeDialog()
            chooseOption(R.string.theme_dark_mode, R.string.theme_dark)
            openStorage()
            compose.onNodeWithTag("clear-reading-cache").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.activityRule.scenario.recreate()
            assertEquals(DarkMode.On, AppearancePreferences(compose.activity).darkMode.value)
            assertEquals(ThemeColor.Mint, AppearancePreferences(compose.activity).color.value)
            openTheme()
            compose.onNodeWithText(text(R.string.theme_mint)).assertIsSelected()
            compose.onNodeWithText(text(R.string.theme_journey_starlight)).performClick().assertIsSelected()
            closeDialog()
            compose.onNodeWithText(text(R.string.theme_dark_mode)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.theme_dark)).assertIsSelected()
            closeDialog()
            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.onNodeWithTag("tab-home").performClick()
            compose.runOnIdle {
                val reader = compose.activity.reading
                reader.playArticle(ReadableArticle("深色阅读", null,
                    listOf(Chapter("深色阅读", listOf("月光落在窗外。")))), voice = Voice.AzureXiaoxiao)
                reader.pause()
            }
            compose.onNodeWithTag("home-bookmarks").performClick()
            assertBackground("bookmarks")
            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            listOf("home", "browser", "player").forEach { page ->
                if (page == "browser") {
                    compose.runOnIdle { (compose.activity.application as ElainaApplication).browser.showHome() }
                    compose.onNodeWithTag("tab-browser").performClick()
                } else if (page == "player") {
                    compose.onNodeWithTag("mini-player").performClick()
                    compose.onNodeWithTag("player-cover").assertIsDisplayed()
                } else compose.onNodeWithTag("tab-$page").performClick()
                if (page != "player") assertBackground(page)
            }
            compose.onNodeWithTag("player-original").performScrollTo().performClick()
            assertBackground("article")
        } finally {
            preferences.setColor(previousColor)
            preferences.setDarkMode(previous)
        }
    }

    private fun assertBackground(page: String, expected: Color = Color(0xFF221E2E)) {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val background = pixels[4, pixels.height / 2]
        assertEquals("$page background", expected, background)
    }

    @Test
    fun darkSettingsRenderTheSelectedAccentOnThePageAndButtons() {
        val preferences = AppearancePreferences(compose.activity)
        val previousColor = preferences.color.value
        val previousMode = preferences.darkMode.value
        try {
            compose.onNodeWithTag("tab-my").performClick()
            compose.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
            chooseOption(R.string.theme_dark_mode, R.string.theme_dark)
            val backgrounds = mapOf(
                ThemeColor.Journey to Color(0xFF221E2E),
                ThemeColor.Pink to Color(0xFF3B2331),
                ThemeColor.Lavender to Color(0xFF2F2647),
                ThemeColor.Mint to Color(0xFF16302B),
                ThemeColor.Blue to Color(0xFF192D43),
            )
            backgrounds.forEach { (accent, background) ->
                chooseOption(R.string.theme_color, accent.label)
                assertBackground(accent.name, background)
            }
            compose.onNodeWithText(text(R.string.theme_dark_mode)).performScrollTo().performClick()
            assertFill(compose.onNodeWithText(text(R.string.theme_system)), Color(0xFF21364C))
            closeDialog()
            openTheme()
            assertFill(compose.onNodeWithText(text(R.string.theme_blue)), Color(0xFF1C456A))
            closeDialog()
            assertCleanupButtonFill(Color(0xFFA0CAFF))
            chooseOption(R.string.theme_dark_mode, R.string.theme_light)
            assertBackground("blue light settings", Color(0xFFFAF9FC))
            assertCleanupButtonFill(Color(0xFF285C87))
        } finally {
            preferences.setColor(previousColor)
            preferences.setDarkMode(previousMode)
        }
    }

    @Test
    fun blackThemePersistsAndArticleHighlightColorsFollowEveryPalette() {
        val preferences = AppearancePreferences(compose.activity)
        val previousColor = preferences.color.value
        val previousMode = preferences.darkMode.value
        try {
            compose.onNodeWithTag("tab-my").performClick()
            compose.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
            chooseOption(R.string.theme_dark_mode, R.string.theme_dark)
            chooseOption(R.string.theme_color, ThemeColor.Black.label)
            assertBackground("black dark settings", Color.Black)
            assertCleanupButtonFill(Color(0xFF232323))
            openTheme()
            assertFill(compose.onNodeWithText("纯黑"), Color(0xFF1E1E1E))
            closeDialog()
            compose.activityRule.scenario.recreate()
            openTheme()
            compose.onNodeWithText("纯黑").assertIsSelected()
            closeDialog()
            chooseOption(R.string.theme_dark_mode, R.string.theme_light)
            assertBackground("black light settings", Color(0xFFFAFAFA))
            assertCleanupButtonFill(Color(0xFF111111))

            listOf(true, false).forEach { dark ->
                ThemeColor.entries.forEach { accent ->
                    val actual = colorScheme(dark, accent)
                    val expected = when (accent) {
                        ThemeColor.Journey -> if (dark) Color(0xFF4A3F6B) else Color(0xFFDCD2F2)
                        ThemeColor.Black -> if (dark) Color(0xFF333333) else Color(0xFFE4E4E4)
                        else -> if (dark) accent.deep else accent.pale
                    }
                    assertEquals("${accent.name} dark=$dark highlight", expected, actual.tertiaryContainer)
                }
            }
        } finally {
            preferences.setColor(previousColor)
            preferences.setDarkMode(previousMode)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun systemNightUsesNativeThemeAndPreservesComposeButtonColors() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun nightCommand(mode: String = ""): String =
            AutoCloseInputStream(automation.executeShellCommand("cmd uimode night $mode"))
                .bufferedReader().use { it.readText().trim() }
        val previousNight = nightCommand().substringAfter("Night mode: ")
        val preferences = AppearancePreferences(compose.activity)
        val previousColor = preferences.color.value
        val previousMode = preferences.darkMode.value
        try {
            preferences.setColor(ThemeColor.Journey)
            preferences.setDarkMode(DarkMode.System)
            assertEquals("Night mode: yes", nightCommand("yes"))
            compose.activityRule.scenario.recreate()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
            }
            compose.runOnIdle {
                val attributes = compose.activity.obtainStyledAttributes(
                    intArrayOf(android.R.attr.isLightTheme, android.R.attr.forceDarkAllowed),
                )
                try {
                    assertEquals(false, attributes.getBoolean(0, true))
                    assertEquals(false, attributes.getBoolean(1, true))
                } finally {
                    attributes.recycle()
                }
            }
            compose.onNodeWithTag("tab-my").performClick()
            compose.onNodeWithContentDescription(text(R.string.nav_settings)).performClick()
            assertCleanupButtonFill(Color(0xFFA789D1))
            chooseOption(R.string.theme_color, R.string.theme_mint)
            assertCleanupButtonFill(Color(0xFF8BD7B7))
            chooseOption(R.string.theme_dark_mode, R.string.theme_light)
            assertCleanupButtonFill(Color(0xFF246750))
        } finally {
            preferences.setColor(previousColor)
            preferences.setDarkMode(previousMode)
            nightCommand(previousNight)
        }
    }

    private fun openStorage() {
        compose.onNodeWithText(text(R.string.storage_title)).performScrollTo().performClick()
    }

    private fun openTheme() {
        compose.onNodeWithText(text(R.string.theme_color)).performScrollTo().performClick()
    }

    private fun closeDialog() {
        compose.onNodeWithText(text(R.string.dismiss)).performClick()
    }

    private fun chooseOption(row: Int, option: Int) {
        compose.onNodeWithText(text(row)).performScrollTo().performClick()
        compose.onNodeWithText(text(option)).performClick().assertIsSelected()
        closeDialog()
    }

    private fun assertCleanupButtonFill(expected: Color) {
        openStorage()
        val button = compose.onNodeWithTag("clear-reading-cache").performScrollTo()
        assertFill(button, expected)
        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
    }

    private fun assertFill(node: SemanticsNodeInteraction, expected: Color) {
        compose.waitUntil(timeoutMillis = 3_000, conditionDescription = "button fill settles to $expected") {
            val pixels = node.captureToImage().toPixelMap()
            (pixels.width / 4..pixels.width * 3 / 4).any { x -> pixels[x, pixels.height / 4] == expected }
        }
    }

    private fun assertHighlighted(expected: String) {
        val playback = compose.activity.reading.state.value
        val highlighted = compose.onNodeWithTag("article-paragraph-${playback.chapterIndex}-${playback.paragraphIndex}")
        compose.waitUntil(timeoutMillis = 5_000, conditionDescription = "highlight becomes visible for $expected") {
            highlighted.isDisplayed()
        }
        val node = highlighted.fetchSemanticsNode()
        val styled = node.config[SemanticsProperties.Text].first()
        assertEquals(2, styled.spanStyles.size)
        val (sentence, current) = styled.spanStyles
        assertEquals(expected, styled.text.substring(sentence.start, sentence.end))
        assertEquals(Color(0xFFFFF176), current.item.background)
        assertEquals(Color(0xFF252100), current.item.color)
        val character = checkNotNull(playback.currentCharacter)
        val width = minOf(3, expected.length)
        val start = (character - 1).coerceIn(sentence.start, sentence.end - width)
        assertEquals(start, current.start)
        assertEquals(start + width, current.end)
    }

    private fun text(id: Int) = compose.activity.getString(id)
}
