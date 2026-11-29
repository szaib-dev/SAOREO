package com.codetic.saoreo

import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressiveMediaOrderTest {
    @Test fun mediaSlotsKeepOriginalOrderEvenWhenPhotosArriveBeforeVideo() {
        fun item(id: String, slot: Int, time: Long) = PairedMessage(id, id, false, time, 2,
            ChatAttachment(id, "media", "video/mp4", 100, "a".repeat(64), false, 0, emptyList(),
                album = "b".repeat(32), albumIndex = slot, albumCount = 3))
        val first = item("large", 0, 3)
        val second = item("small", 1, 1)
        val third = item("photo", 2, 2)
        assertEquals(listOf(first, second, third), progressiveMediaOrder(listOf(second, third, first, second)))
    }
}
