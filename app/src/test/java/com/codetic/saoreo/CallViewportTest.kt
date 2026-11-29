package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallViewportTest {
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
