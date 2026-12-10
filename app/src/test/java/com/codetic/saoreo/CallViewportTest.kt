package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallViewportTest {
    @Test fun cameraFramingStaysInFillModeAcrossChatPanelResizing() {
        val fill = mainCallVideoFill(portraitWindow = true, screenSharing = false)
        assertTrue(fill)
        val fullScreen = callViewport(1080, 1920, 9f / 16f, fill)
        val chatOpen = callViewport(1080, 1100, 9f / 16f, fill)
        assertEquals(1f, fullScreen.scaleX, 0f)
        assertEquals(1f, fullScreen.scaleY, 0f)
        assertEquals(1f, chatOpen.scaleX, 0f)
        assertEquals(1f, chatOpen.scaleY, 0f)
        assertFalse(mainCallVideoFill(portraitWindow = false, screenSharing = false))
        assertFalse(mainCallVideoFill(portraitWindow = true, screenSharing = true))
    }

    @Test fun resolutionChangesDoNotChangeFraming() {
        val sizes = listOf(640 to 360, 854 to 480, 1280 to 720, 1920 to 1080, 2560 to 1440)
        val first = callViewport(1080, 1920, 16f / 9f, false)
        repeat(100) {
            for ((w,h) in sizes) {
                val geometry = callViewport(1080, 1920, w.toFloat()/h, false)
                assertEquals(first.scaleX, geometry.scaleX, .002f)
                assertEquals(first.scaleY, geometry.scaleY, .002f)
                assertEquals(1f, callViewport(1080, 1920, w.toFloat()/h, true).scaleX, 0f)
            }
        }
    }
}
