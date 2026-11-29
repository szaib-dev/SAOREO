package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallHistoryPresentationTest {
    @Test fun completedCallsRetainDurationEvenAtZeroSeconds() {
        val completed = PairedCallEntry("test", PairKind.AUDIO, true, 0, "completed")
        assertEquals("0:00 · Completed", historyCallStatus(completed))
        assertEquals("9:20 · Completed", historyCallStatus(completed.copy(duration = 560_000)))
        assertTrue(successfulHistoryCall(completed.outcome))
        assertTrue(successfulHistoryCall(completed.copy(incoming = false).outcome))
    }

    @Test fun unsuccessfulCallsHaveDistinctStatus() {
        val missed = PairedCallEntry("test", PairKind.VIDEO, true, 0, "missed")
        assertEquals("Missed", historyCallStatus(missed))
        assertEquals("Unavailable", historyCallStatus(missed.copy(outcome = "unavailable")))
        assertFalse(successfulHistoryCall("missed"))
        assertFalse(successfulHistoryCall("unavailable"))
        assertFalse(successfulHistoryCall("declined"))
        assertTrue(successfulHistoryCall("connected"))
    }
}
