package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallInteractionPolicyTest {
    @Test fun proximityOnlyAppliesToActiveEarpieceAudio() {
        assertTrue(useCallProximity(true, true, false, false, true))
        assertFalse(useCallProximity(false, true, false, false, true))
        assertFalse(useCallProximity(true, false, false, false, true))
        assertFalse(useCallProximity(true, true, true, false, true))
        assertFalse(useCallProximity(true, true, false, true, true))
        assertFalse(useCallProximity(true, true, false, false, false))
    }

    @Test fun upgradeResponseMustMatchPendingRequest() {
        val request = VideoUpgrade("request", false, 30_000)
        assertTrue(request.canAnswer("request", false, 29_999))
        assertFalse(request.canAnswer("other", false, 29_999))
        assertFalse(request.canAnswer("request", true, 29_999))
        assertFalse(request.canAnswer("request", false, 30_000))
    }
}
