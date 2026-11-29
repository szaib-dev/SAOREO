package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PremiumAudioGestureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun incompleteSwipeDoesNotAnswerAndFullSwipeAnswersOnce() {
        val accepted = AtomicInteger()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { AppTheme(Settings()) { PremiumSwipeAnswer(R.drawable.ic_call) { accepted.incrementAndGet(); true } } }
        }
        val handle = compose.onNodeWithTag("audio-answer-gesture")
        handle.performTouchInput { swipe(Offset(centerX, height * .85f), Offset(centerX, height * .72f), 250) }
        compose.runOnIdle { assertEquals(0, accepted.get()) }
        handle.performTouchInput { swipe(Offset(centerX, height * .85f), Offset(centerX, height * .13f), 450) }
        compose.runOnIdle { assertEquals(1, accepted.get()) }
        handle.performTouchInput { swipe(Offset(centerX, height * .85f), Offset(centerX, height * .13f), 450) }
        compose.runOnIdle { assertEquals(1, accepted.get()) }
    }
}
