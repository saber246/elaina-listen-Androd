package com.elainalisten

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.elainalisten.article.ArticleExtractor
import com.elainalisten.data.Bookmark
import com.elainalisten.data.Recommendation
import com.elainalisten.data.RecommendationFeedback
import com.elainalisten.ui.FavoritesPage
import com.elainalisten.ui.RecommendationsPage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RecommendationsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun recommendationsHaveTheirOwnTab() {
        compose.onNodeWithTag("tab-recommendations").performClick()
        compose.onNodeWithText(text(R.string.recommend_search)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.interest_title)).assertIsDisplayed()
    }

    @Test
    fun canOpenRecommendationsDirectlyFromHomeOrBookmarks() {
        compose.onNodeWithTag("home-recommendations").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.recommend_search)).assertIsDisplayed()
        compose.onNodeWithTag("tab-home").performClick()
        compose.onNodeWithTag("home-bookmarks").performClick()
        compose.onNodeWithTag("bookmark-recommendations").performClick()
        compose.onNodeWithText(text(R.string.recommend_search)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
        compose.onNodeWithTag("bookmark-list").assertIsDisplayed()
    }

    @Test
    fun wantShowsInQueueAndDismissHidesBeforeFeedbackWriteReturns() {
        val requests = AtomicInteger()
        val wanted = Recommendation("pixiv:22", "岛上的灯", "https://www.pixiv.net/novel/show.php?id=22",
            "pixiv.net", "悬疑", "悬疑", null, false, false, 70, shownAt = 1, batch = 1)
        val dismissed = wanted.copy(workKey = "pixiv:23", title = "雨夜里的门", url = "https://www.pixiv.net/novel/show.php?id=23")
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    RecommendationsPage(true, emptySet(), {}, {}, onFeedback = { _, feedback ->
                        requests.incrementAndGet()
                        if (feedback == RecommendationFeedback.Dismiss) awaitCancellation()
                        true
                    }, sampleSize = 2) { emit, _ -> emit(1, listOf(wanted, dismissed)) }
                }
            }
        }
        compose.onNodeWithText(text(R.string.recommend_small_sample)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.recommend_search)).performClick()
        compose.onNodeWithTag("recommendation-list").performScrollToNode(hasText("岛上的灯"))
        compose.onNodeWithTag("recommend-want-pixiv:22").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.recommend_in_queue)).assertIsDisplayed()
        compose.onNodeWithTag("recommendation-list").performScrollToNode(hasText("雨夜里的门"))
        compose.onNodeWithTag("recommend-dismiss-pixiv:23").performScrollTo().performClick()
        compose.onNodeWithText("雨夜里的门").assertDoesNotExist()
        assertEquals(2, requests.get())
    }

    @Test
    fun homeRetainsLikesAfterBookmarkRemovalAndLetsYouUnlikeThem() {
        val reading = compose.activity.reading
        val article = checkNotNull(ArticleExtractor.fromText("听见远处的海浪。", "喜欢回归测试"))
        val id = runBlocking { reading.putBookmark(article) }
        try {
            compose.waitUntil(timeoutMillis = 10_000) { reading.bookmarks.value.any { it.id == id } }
            compose.onNodeWithTag("home-bookmarks").performClick()
            compose.onNodeWithTag("bookmark-actions-$id").performClick()
            compose.onNodeWithText(text(R.string.favorites_add)).performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.favorites.value.any { it.bookmark.id == id } }
            compose.onNodeWithTag("bookmark-actions-$id").performClick()
            compose.onNodeWithText(text(R.string.bookmarks_remove)).performClick()
            compose.onNode(hasText(text(R.string.bookmarks_remove)) and hasClickAction()).performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.bookmarks.value.none { it.id == id } }
            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.onNodeWithTag("home-favorites").performScrollTo().performClick()
            compose.onNodeWithTag("favorite-card-$id").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.favorites_unlistened)).assertIsDisplayed()
            compose.onNodeWithTag("favorite-actions-$id").performClick()
            compose.onNodeWithText(text(R.string.read_original)).performClick()
            compose.onNodeWithText(article.title).assertIsDisplayed()
            compose.onNodeWithContentDescription(text(R.string.navigate_back)).performClick()
            compose.onNodeWithTag("favorite-actions-$id").performClick()
            compose.onNodeWithText(text(R.string.favorites_remove)).performClick()
            compose.waitUntil(timeoutMillis = 10_000) { reading.favorites.value.none { it.bookmark.id == id } }
            compose.onNodeWithTag("favorite-card-$id").assertDoesNotExist()
        } finally {
            val leftover = reading.favorites.value.firstOrNull { it.bookmark.id == id }
            leftover?.let { reading.setBookmarkLiked(it.bookmark, false) }
            runBlocking { reading.removeBookmark(id) }
        }
    }

    @Test
    fun favoritesDisplaySharedStatusAndCompletion() {
        val partial = Bookmark("partial", "部分听过", null, "{}", 0, 0, 0, 0, 180_000,
            "matcha", 1f, 0, likedAt = 1)
        val finished = partial.copy(id = "finished", title = "听完的作品", completed = true)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    val progress = listOf(partial, finished).associate {
                        it.id to com.elainalisten.data.WorkProgress.from(it, 1)
                    }
                    FavoritesPage(listOf(partial, finished), progress, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText(text(R.string.library_unfinished)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.favorites_listened)).assertIsDisplayed()
    }

    @Test
    fun emptyLibraryDoesNotStartSearching() {
        val requests = AtomicInteger()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    RecommendationsPage(false, emptySet(), {}, {}) { _, _ -> requests.incrementAndGet() }
                }
            }
        }
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_empty_library)).assertIsDisplayed()
        assertEquals(0, requests.get())
    }

    @Test
    fun firstBatchDisplaysWhileSearchIsStillRunning() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    RecommendationsPage(true, emptySet(), {}, {}) { emit, _ ->
                        emit(1, listOf(Recommendation("pixiv:22", "岛上的灯", "https://www.pixiv.net/novel/show.php?id=22",
                            "pixiv.net", "悬疑", "悬疑", null, false, false, 70, shownAt = 1, batch = 1)))
                        awaitCancellation()
                    }
                }
            }
        }
        compose.onNodeWithText(text(R.string.recommend_search)).performClick()
        compose.onNodeWithText("岛上的灯").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_source, "pixiv.net")).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_tags, "悬疑")).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_cancel)).assertIsDisplayed()
    }

    private fun text(id: Int) = compose.activity.getString(id)
}
