package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test
import org.webrtc.portraitFrameCrop
import org.webrtc.portraitFrameRotation
import org.webrtc.stableDeviceAngle

class PortraitCameraFramesTest {
    @Test fun frontAndRearUseOppositeCorrectionsForAllPhysicalRotations() {
        val physical = listOf(0, 90, 180, 270)
        assertEquals(listOf(270, 180, 90, 0), physical.map { portraitFrameRotation(270, true, it) })
        assertEquals(listOf(90, 180, 270, 0), physical.map { portraitFrameRotation(90, false, it) })
        assertEquals(listOf(0, 90, 180, 270), physical.map { portraitFrameRotation(0, false, it) })
    }

    @Test fun portraitCropIsCenteredEvenAndNativelySizedForEveryRotation() {
        for ((width, height) in listOf(1920 to 1080, 1280 to 720, 640 to 480, 720 to 1280)) {
            for (rotation in listOf(0, 90, 180, 270)) {
                val crop = checkNotNull(portraitFrameCrop(width, height, rotation))
                val quarterTurn = rotation % 180 != 0
                val outputWidth = if (quarterTurn) crop.height else crop.width
                val outputHeight = if (quarterTurn) crop.width else crop.height
                assertEquals(outputHeight * 9, outputWidth * 16)
                assertTrue(crop.width <= width && crop.height <= height)
                assertEquals(0, (crop.x or crop.y or crop.width or crop.height) % 2)
                assertTrue(kotlin.math.abs(width - crop.width - crop.x * 2) <= 3)
                assertTrue(kotlin.math.abs(height - crop.height - crop.y * 2) <= 3)
            }
        }
        val upright = checkNotNull(portraitFrameCrop(1920, 1080, 90))
        assertEquals(1920, upright.width)
        assertEquals(1080, upright.height)
    }

    @Test fun orientationHoldsWhileFlatAndDoesNotChatterAcrossABoundary() {
        assertEquals(-1, stableDeviceAngle(-1, -1))
        assertEquals(0, stableDeviceAngle(358, -1))
        assertEquals(0, stableDeviceAngle(51, 0))
        assertEquals(90, stableDeviceAngle(56, 0))
        assertEquals(90, stableDeviceAngle(44, 90))
        assertEquals(90, stableDeviceAngle(-1, 90))
        assertEquals(180, stableDeviceAngle(181, 90))
        assertEquals(270, stableDeviceAngle(270, 180))
    }
}
