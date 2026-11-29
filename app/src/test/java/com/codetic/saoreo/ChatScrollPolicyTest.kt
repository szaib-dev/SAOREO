package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class ChatScrollPolicyTest {
    @Test fun nearBottomIncludesPartiallyVisibleLastBubbleButNotOlderMessages() {
        assertTrue(chatNearBottom(20, 19, 800, 800, 96))
        assertTrue(chatNearBottom(20, 18, 850, 800, 96))
        assertFalse(chatNearBottom(20, 18, 1200, 800, 96))
        assertFalse(chatNearBottom(20, 10, 800, 800, 96))
        assertFalse(chatNearBottom(0, -1, 0, 800, 96))
    }
}
