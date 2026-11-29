package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class ChatTrimHandleTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun draggingThumbnailHandlesUpdatesSelectionAndPreview() {
        val selected = AtomicReference(DraftTrimRange(0, 4000))
        val preview = AtomicReference<Long?>(null)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                AppTheme(Settings()) {
                    var range by remember { mutableStateOf(DraftTrimRange(0, 4000)) }
                    ChatTrimTimeline(emptyList(), 4000, range, true,
                        onRangeChange = { next, edge ->
                            range = next; selected.set(next)
                            preview.set(if (edge == DraftTrimEdge.START) next.start else next.end)
                        }, onSeek = { preview.set(it) }, onFinish = { _, _ -> })
                }
            }
        }
        val timeline = compose.onNodeWithTag("chat-trim-timeline")
        timeline.performTouchInput { swipe(Offset(3f, centerY), Offset(width * .25f, centerY), 400) }
        compose.runOnIdle {
            assertTrue(selected.get().start in 500L..1500L)
            assertEquals(selected.get().start, preview.get())
        }
        timeline.performTouchInput { swipe(Offset(width - 3f, centerY), Offset(width * .7f, centerY), 400) }
        compose.runOnIdle {
            assertTrue(selected.get().end in 2300L..3200L)
            assertTrue(selected.get().duration >= 500L)
            assertEquals(selected.get().end, preview.get())
        }
    }
}
