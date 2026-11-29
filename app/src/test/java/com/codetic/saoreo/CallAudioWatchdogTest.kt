package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallAudioWatchdogTest {
    @Test fun sustainedOneWayAudioTriggersBoundedRecovery() {
        val watchdog = CallAudioWatchdog()
        val oneWay = CallAudioFlow(sentPerSecond = 35.0, receivedPerSecond = 0.0)
        assertNull(watchdog.sample(1_000, true, true, true, true, oneWay))
        assertNull(watchdog.sample(6_999, true, true, true, true, oneWay))
        assertEquals(AudioStall.Receive, watchdog.sample(7_000, true, true, true, true, oneWay))
        assertTrue(watchdog.impaired)
        assertNull(watchdog.sample(12_000, true, true, true, true, oneWay))
        assertNull(watchdog.sample(13_000, true, true, true, true, oneWay.copy(receivedPerSecond = 35.0)))
        assertFalse(watchdog.impaired)
    }

    @Test fun intentionalMuteAndUnavailableCountersDoNotTriggerRecovery() {
        val watchdog = CallAudioWatchdog()
        val muted = CallAudioFlow(sentPerSecond = 0.0, receivedPerSecond = 0.0)
        watchdog.sample(0, true, false, false, false, muted)
        assertNull(watchdog.sample(10_000, true, false, false, false, muted))
        assertNull(watchdog.sample(20_000, true, true, true, true, CallAudioFlow()))
        assertFalse(watchdog.impaired)
    }

    @Test fun stalledPlayoutRequiresActualRtpAndStopsWhenOutputIsDisabled() {
        val watchdog = CallAudioWatchdog()
        val stalled = CallAudioFlow(receivedPerSecond = 50.0, emittedSamplesPerSecond = 0.0)
        watchdog.sample(0, true, false, true, true, stalled)
        assertEquals(AudioStall.Playout, watchdog.sample(6_000, true, false, true, true, stalled))
        assertNull(watchdog.sample(8_000, true, false, true, false, stalled))
        assertFalse(watchdog.impaired)
    }
}
