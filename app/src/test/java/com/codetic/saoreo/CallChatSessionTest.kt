package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallChatSessionTest {
    @Test fun freshCallFiltersHistoryWithoutChangingMainChat() {
        val old = "a".repeat(16)
        val current = "b".repeat(16)
        val history = listOf(
            PairedMessage("1", "old", false, 1, 2, callSession = old),
            PairedMessage("2", "current", true, 2, 2, callSession = current),
            PairedMessage("3", "normal", false, 3, 2),
        )
        assertEquals(listOf(history[1]), messagesForCall(history, current))
        assertEquals(history, messagesForCall(history, null))
        assertTrue(messagesForCall(history, "c".repeat(16)).isEmpty())
        assertTrue(validCallChatSession(current))
        assertFalse(validCallChatSession("invalid"))
    }
}
