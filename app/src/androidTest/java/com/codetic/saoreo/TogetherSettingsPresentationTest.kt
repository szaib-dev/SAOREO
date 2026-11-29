package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class TogetherSettingsPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun allFiltersFitAndCompactSwitchStillWorksInBothThemes() {
        for (mode in listOf(ChatMode.Dark, ChatMode.Light)) {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    PairedConversationTheme(ChatThemeOption(mode = mode)) {
                        PairedDetailsTheme {
                            var filter by remember { mutableStateOf("All") }
                            var enabled by remember { mutableStateOf(false) }
                            Box(Modifier.width(320.dp)) {
                                Column {
                                    CallHistoryFilters(filter) { filter = it }
                                    TogetherSettingRow("Fingerprint lock", R.drawable.ic_together_fingerprint, trailing = {
                                        TogetherSettingToggle("Fingerprint lock", enabled, { enabled = it })
                                    })
                                }
                            }
                        }
                    }
                }
            }
            for (label in listOf("All", "Missed", "Incoming", "Outgoing")) compose.onNodeWithText(label).assertIsDisplayed()
            compose.onNodeWithText("Outgoing").performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Fingerprint lock").performClick().assertIsOn()
        }
    }
}
