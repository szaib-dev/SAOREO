package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class ChatTransferProgressTest {
    @Test fun estimatesTimeFromActualTransferredBytes() {
        assertEquals(14L, ChatTransferProgress(320, 0, 1000, 7500).remainingSeconds(1000))
        assertEquals(10L, ChatTransferProgress(600, 400, 0, 5000).remainingSeconds(1000))
        assertNull(ChatTransferProgress(400, 400, 0, 1000).remainingSeconds(1000))
        assertNull(ChatTransferProgress(1000, 0, 0, 1000).remainingSeconds(1000))
    }
}
