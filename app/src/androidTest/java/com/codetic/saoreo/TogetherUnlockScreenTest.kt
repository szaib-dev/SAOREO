package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class TogetherUnlockScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun unlockActionIsAvailableInBothThemes() {
        val taps = AtomicInteger()
        for (scheme in listOf(lightColorScheme(), darkColorScheme())) {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent { MaterialTheme(colorScheme = scheme) { TogetherUnlockScreen(null) { taps.incrementAndGet() } } }
            }
            compose.onNodeWithText("Unlock Together").assertIsDisplayed()
            compose.onNodeWithText("Unlock", substring = false).assertIsDisplayed().performClick()
        }
        assertEquals(2, taps.get())
    }
}
