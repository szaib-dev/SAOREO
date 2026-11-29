package com.codetic.saoreo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TogetherPresentationPolicyTest {
    @Test fun foregroundAndPipClearLegacyBackground() {
        assertTrue(partnerIsAway("background", false))
        for (state in listOf("foreground", "in_app", "pip", "disconnected", "unknown")) {
            assertFalse(partnerIsAway(state, true))
        }
        assertTrue(partnerIsAway("", true))
        assertFalse(presentPartnerActivity(false, true))
        assertTrue(presentPartnerActivity(true, true))
    }

    @Test fun overscrollAccumulatesActualUnconsumedDistance() {
        assertEquals(0.5f, vanishPullProgress(0f, -50f, 100f))
        assertEquals(1f, vanishPullProgress(0.5f, -80f, 100f))
        assertEquals(0f, vanishPullProgress(0.5f, 80f, 100f))
    }
}
