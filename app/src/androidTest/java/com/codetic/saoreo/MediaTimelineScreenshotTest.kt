package com.codetic.saoreo

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaTimelineScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun thumbAndTrackHaveTheSameVerticalCenter() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Surface(Modifier.fillMaxSize(), color = Color.Black) {
                        Box(Modifier.padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
                            VideoSeekBar(.25f, true, Modifier.fillMaxWidth().testTag("video-seek"),
                                active = Color.White, track = Color.Red, onScrub = {}, onFinished = {})
                        }
                    }
                }
            }
        }
        val pixels = compose.onNodeWithTag("video-seek").captureToImage().toPixelMap()
        val track = (0 until pixels.height).filter { y ->
            val color = pixels[pixels.width / 2, y]
            color.red > .8f && color.green < .2f
        }
        val thumb = (0 until pixels.height).filter { y ->
            val color = pixels[pixels.width / 4, y]
            color.red > .8f && color.green > .8f
        }
        assertTrue(track.isNotEmpty() && thumb.size > track.size)
        assertTrue(kotlin.math.abs((track.first() + track.last()) - (thumb.first() + thumb.last())) <= 1)
    }

    @Test fun capturePlaybackProgress() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
                            MediaTimeline(37_000, 100_000, true, onSeek = {})
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenshot = instrumentation.uiAutomation.takeScreenshot()
        val output = File(instrumentation.targetContext.filesDir, "together-playback-progress.png")
        try {
            assertTrue(output.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) })
        } finally {
            screenshot.recycle()
        }
    }
}
