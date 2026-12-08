package com.elainalisten.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.elainalisten.R

internal enum class Destination(
    val route: String,
    @StringRes val title: Int,
    @DrawableRes val icon: Int,
) {
    Home("home", R.string.nav_home, R.drawable.ic_home),
    Comic("comic", R.string.nav_comic, R.drawable.ic_article),
    ComicReader("comic-reader/{comicId}", R.string.nav_comic, R.drawable.ic_article),
    ComicManagement("comic-management", R.string.comic_management, R.drawable.ic_settings),
    NovelManagement("novel-management", R.string.novel_management, R.drawable.ic_bookmark),
    Browser("browser", R.string.nav_browser, R.drawable.ic_browser),
    My("my", R.string.nav_my, R.drawable.ic_bookmark),
    Storage("storage", R.string.storage_title, R.drawable.ic_download),
    Creative("creative", R.string.nav_creative, R.drawable.ic_article),
    AiSettings("ai-settings", R.string.ai_settings, R.drawable.ic_settings),
    SavedArticle("saved-article", R.string.read_original, R.drawable.ic_bookmark),
    ReadingArticle("reading-article", R.string.read_original, R.drawable.ic_browser),
    Article("article", R.string.article_title, R.drawable.ic_browser),
    Player("player", R.string.nav_player, R.drawable.ic_player),
    Queue("queue", R.string.nav_queue, R.drawable.ic_queue),
    Downloads("downloads", R.string.nav_downloads, R.drawable.ic_download),
    Interests("interests", R.string.interest_title, R.drawable.ic_star),
    Recommendations("recommendations", R.string.nav_recommendations, R.drawable.ic_star),
    Favorites("favorites", R.string.nav_favorites, R.drawable.ic_heart),
    DownloadArticle("download-article", R.string.read_original, R.drawable.ic_article),
    Bookmarks("bookmarks", R.string.nav_bookmarks, R.drawable.ic_bookmark),
    Voices("voices", R.string.nav_voices, R.drawable.ic_headphones),
    Mcp("mcp", R.string.mcp_title, R.drawable.ic_settings),
    Azure("azure", R.string.azure_title, R.drawable.ic_settings),
    Settings("settings", R.string.nav_settings, R.drawable.ic_settings),
    About("about", R.string.about_title, R.drawable.ic_witch_hat),
}

internal val topLevelDestinations = listOf(
    Destination.Home,
    Destination.Comic,
    Destination.Browser,
    Destination.My,
)
