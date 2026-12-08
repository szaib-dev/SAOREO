package com.codetic.saoreo

import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.rememberSaveable
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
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

    @Test fun attachmentEditorGrabsBothVisibleHandles() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val (file, uri) = chatDraftFile(instrumentation.targetContext, ".mp4")
        instrumentation.context.assets.open("playback-fixture.mp4").use { source ->
            file.outputStream().use { source.copyTo(it) }
        }
        val exported = AtomicReference<Uri?>(null)
        try {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    var hd by rememberSaveable { mutableStateOf(false) }
                    ChatAttachmentDraftView(listOf(uri), "", {}, false, null,
                        add = {}, remove = {}, replace = { _, result -> exported.set(result) }, close = {}, send = {},
                        originalQuality = hd, changeQuality = { hd = it })
                }
            }
            val quality = compose.onNodeWithContentDescription("HD original quality")
            quality.assertIsOff().performClick().assertIsOn()
            quality.performClick().assertIsOff()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("chat-trim-timeline").fetchSemanticsNodes().isNotEmpty() }
            val timeline = compose.onNodeWithTag("chat-trim-timeline")
            fun label() = timeline.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
            val initial = label()
            timeline.performTouchInput { swipe(Offset(width * .02f, centerY), Offset(width * .23f, centerY), 420) }
            val movedStart = label()
            assertNotEquals(initial, movedStart)
            assertEquals(initial.substringAfter(" to "), movedStart.substringAfter(" to "))
            timeline.performTouchInput { swipe(Offset(width * .98f, centerY), Offset(width * .76f, centerY), 420) }
            val movedEnd = label()
            assertEquals(movedStart.substringBefore(" to "), movedEnd.substringBefore(" to "))
            assertNotEquals(movedStart.substringAfter(" to "), movedEnd.substringAfter(" to "))
            compose.onNodeWithContentDescription("Apply trim").assertIsEnabled()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            try {
                val output = java.io.File(instrumentation.targetContext.filesDir, "saoreo-trim-editor.png")
                assertTrue(output.outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) })
            } finally {
                screenshot.recycle()
            }
            compose.onNodeWithContentDescription("Apply trim").performClick()
            compose.waitUntil(35_000) { exported.get() != null }
            MediaMetadataRetriever().use { reader ->
                reader.setDataSource(instrumentation.targetContext, exported.get()!!)
                val duration = requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
                assertTrue("Exported duration was $duration ms", duration in 2200L..3200L)
            }
        } finally {
            file.delete()
            exported.get()?.let { instrumentation.targetContext.contentResolver.delete(it, null, null) }
        }
    }
}
