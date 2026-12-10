package com.codetic.saoreo

import org.junit.Assert.assertEquals
import org.junit.Test
import org.webrtc.CallCaptureSize
import org.webrtc.preferredCallCaptureSize

class CallCaptureFormatsTest {
    @Test fun landscapeSensorKeeps1080pInsteadOfSilentlyFallingBackTo720p() {
        val supported = listOf(
            CallCaptureSize(640, 480),
            CallCaptureSize(1280, 720),
            CallCaptureSize(1920, 1080),
        )
        assertEquals(CallCaptureSize(1920, 1080), preferredCallCaptureSize(supported, 1920, 1080))
    }

    @Test fun portraitNativeSizesAreAlsoSupported() {
        val supported = listOf(
            CallCaptureSize(720, 1280),
            CallCaptureSize(1080, 1920),
            CallCaptureSize(1920, 1080),
        )
        assertEquals(CallCaptureSize(1080, 1920), preferredCallCaptureSize(
            supported.filter { it.width < it.height }, 1920, 1080,
        ))
    }

    @Test fun availableResolutionCeilingIsRespectedWithoutForcingHighBandwidth() {
        val supported = listOf(
            CallCaptureSize(3840, 2160),
            CallCaptureSize(2560, 1440),
            CallCaptureSize(1920, 1080),
            CallCaptureSize(1280, 720),
        )
        assertEquals(CallCaptureSize(1920, 1080), preferredCallCaptureSize(supported, 1920, 1080))
        assertEquals(CallCaptureSize(1280, 720), preferredCallCaptureSize(supported, 1280, 720))
    }

    @Test fun choosesAvailableFourByThreeWithoutUnnecessaryDownscaleWhenNoWidescreenSizeExists() {
        assertEquals(CallCaptureSize(1440, 1080), preferredCallCaptureSize(
            listOf(CallCaptureSize(640, 480), CallCaptureSize(1440, 1080)), 1920, 1080,
        ))
    }

    @Test fun requestsOriginalSizeWhenCameraEnumerationCannotProvideACompatibleFormat() {
        assertEquals(CallCaptureSize(1920, 1080), preferredCallCaptureSize(
            listOf(CallCaptureSize(3840, 2160)), 1920, 1080,
        ))
        assertEquals(CallCaptureSize(1920, 1080), preferredCallCaptureSize(
            emptyList(), 1920, 1080,
        ))
    }

    @Test fun widescreenSelectionUsesLongMathInsteadOfOverflowingInt() {
        val large = CallCaptureSize(80000, 45000)
        assertEquals(large, preferredCallCaptureSize(
            listOf(CallCaptureSize(40000, 30000), large), 80000, 45000,
        ))
    }
}
