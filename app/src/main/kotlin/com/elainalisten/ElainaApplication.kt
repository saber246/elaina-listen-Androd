package com.elainalisten

import android.app.Application
import android.content.MutableContextWrapper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.elainalisten.browser.BrowserTabs
import com.elainalisten.ai.AiSettings
import com.elainalisten.ai.AiClient
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.CoverImages
import com.elainalisten.mcp.McpActions
import com.elainalisten.mcp.McpBridge
import com.elainalisten.playback.ReadingViewModel
import com.elainalisten.playback.ReadingFiles
import com.elainalisten.tts.AppSpeech
import com.elainalisten.tts.AzureDownloads
import com.elainalisten.tts.SpeechSynthesizer

open class ElainaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Thread { ReadingFiles.clearOldSessions(this) }.start()
        comicDownloads
    }
    internal open val speech: SpeechSynthesizer get() = AppSpeech
    private val models = ViewModelStore()
    internal val browserContext by lazy { MutableContextWrapper(this) }
    internal var activityForeground = false
    internal val mcp by lazy { McpBridge(McpActions(this)) }
    internal val tabs by lazy { BrowserTabs(browserContext) }
    internal val browser get() = tabs.current
    internal val downloads by lazy { AzureDownloads(this, speech) }
    internal val coverImages by lazy { CoverImages(this) }
    internal val comics by lazy {
        com.elainalisten.comic.data.ComicLibraryRepository(com.elainalisten.comic.data.ComicDatabase.open(this).comics())
    }
    internal val comicSettings by lazy { getSharedPreferences("comic-settings", MODE_PRIVATE) }
    internal val comicImages by lazy {
        com.elainalisten.comic.data.ComicImages(this) { page ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                com.elainalisten.comic.source.EhComicSource(browser).image(page)
            }
        }
    }
    internal val comicDownloads by lazy { com.elainalisten.comic.data.ComicDownloads(this, comics.dao, comicImages) }
    internal val comicSync by lazy {
        com.elainalisten.comic.source.ComicFavoriteSync(comics, getSharedPreferences("comic-sync", MODE_PRIVATE))
    }
    internal val database by lazy { BookmarkDatabase.open(this) }
    internal val aiSettings by lazy { AiSettings(this) }
    internal val aiClient by lazy { AiClient(aiSettings) }
    internal val storyGeneration by lazy {
        com.elainalisten.ai.StoryGenerationController(database.stories(), { aiSettings.enabled.value }, { prompt ->
            val use = com.elainalisten.ai.AiUse.Writing
            aiClient.complete(use, aiSettings.endpoint(use), prompt)
        })
    }
    internal val fullTranslations by lazy {
        com.elainalisten.ai.FullTranslationStore(database.translations()) { endpoint, prompt ->
            aiClient.complete(com.elainalisten.ai.AiUse.Translation, endpoint, prompt)
        }
    }
    internal val reading by lazy {
        ViewModelProvider.create(models, ViewModelProvider.AndroidViewModelFactory.getInstance(this))
            .get(ReadingViewModel::class)
    }
}
