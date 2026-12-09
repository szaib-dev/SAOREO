package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChatLongMessageTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun expansionRetainsStableMessageAfterReceiptAndDoesNotJumpToBottom() {
        val body = (1..50).joinToString("\n") { "Paragraph $it" }
        val start = mutableStateOf("Sent")
        lateinit var list: LazyListState
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    list = rememberLazyListState(initialFirstVisibleItemIndex = 9)
                    LazyColumn(Modifier.width(260.dp), state = list) {
                        items((0..35).toList(), key = { it }) { index ->
                            if (index == 9) {
                                ChatLongMessage(body, MaterialTheme.typography.bodyMedium,
                                    Color.Blue, Color.White, Modifier.testTag("long-message-frame"))
                                Text(start.value)
                            } else Text("Message $index")
                        }
                    }
                }
            }
        }
        val message = compose.onNodeWithText("Read more", substring = true)
        val show = message.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Read more" }
        compose.runOnIdle { show.action() }
        compose.onNodeWithText("Paragraph 50", substring = true).assertExists()
        compose.runOnIdle {
            assertEquals(9, list.firstVisibleItemIndex)
            start.value = "Delivered"
        }
        compose.onNodeWithText("Read less", substring = true).assertExists()
        val hide = compose.onNodeWithText("Read less", substring = true)
            .fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Read less" }
        compose.runOnIdle { hide.action() }
        compose.onNodeWithText("Read more", substring = true).assertExists()
        compose.onNodeWithTag("long-message-frame").assertExists()
    }
}
