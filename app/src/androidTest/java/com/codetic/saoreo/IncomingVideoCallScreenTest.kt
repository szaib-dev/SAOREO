package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IncomingVideoCallScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun fallbackShowsCallerAndOnlyCallActionsThenTransitionsToConnecting() {
        val ringing = mutableStateOf(true)
        var declined = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                AppTheme(Settings()) {
                    IncomingVideoCallScreen("Alex", null, 0, Color(0xffa176ff),
                        ringing = ringing.value, actionsEnabled = true, decline = { declined++ },
                        accept = { ringing.value = false })
                }
            }
        }
        compose.onNodeWithText("SAOREO").assertIsDisplayed()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.onNodeWithText("Incoming video call").assertIsDisplayed()
        compose.onNodeWithContentDescription("Decline").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mute microphone").assertDoesNotExist()
        compose.onNodeWithContentDescription("Switch camera").assertDoesNotExist()
        compose.onNodeWithContentDescription("Accept video").performClick()
        compose.onNodeWithText("Connecting…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Accept video").assertDoesNotExist()
        compose.onNodeWithContentDescription("End call").performClick()
        compose.runOnIdle { assertEquals(1, declined) }
    }
}
