package com.elainalisten

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.elainalisten.data.Recommendation
import com.elainalisten.ui.RecommendationsPage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RecommendationsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeOpensTheRecommendationsPage() {
        compose.onNodeWithTag("home-recommendations").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.interest_title)).assertIsDisplayed()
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
        compose.onNodeWithText("岛上的灯").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_source, "pixiv.net")).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_tags, "悬疑")).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.recommend_cancel)).assertIsDisplayed()
    }
}
