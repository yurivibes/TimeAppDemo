package com.blackjackfruit.timeappdemo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The system back (back gesture / Back key; the edge swipe on iOS goes through
 * the same handler) leaves the time screen like the Back button, and is left to
 * the system on the landing screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemBackTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun systemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun systemBackOnTheTimeScreenGoesBack() {
        var backs = 0
        compose.setContent {
            AppContent(
                state = AppState.ShowingTime(time = "10:22 PM", date = "Saturday, November 14"),
                onShowTime = {},
                onBack = { backs++ },
            )
        }
        compose.waitForIdle()

        systemBack()

        assertEquals(1, backs)
        assertFalse(compose.activity.isFinishing)
    }

    @Test
    fun systemBackOnTheLandingScreenIsLeftToTheSystem() {
        var backs = 0
        compose.setContent {
            AppContent(state = AppState.Landing, onShowTime = {}, onBack = { backs++ })
        }
        compose.waitForIdle()

        systemBack()

        assertEquals(0, backs)
        assertTrue(compose.activity.isFinishing)
    }
}
