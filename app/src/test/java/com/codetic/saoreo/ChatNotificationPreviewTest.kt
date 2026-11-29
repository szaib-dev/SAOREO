package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class ChatNotificationPreviewTest {
    private fun message(sequence: Long, text: String = "Message $sequence", media: NotificationMedia? = null,
        album: String? = null, known: Boolean = false) =
        NotificationMessage(sequence, sequence.toString(), sequence * 10, text, media, album, known)

    @Test fun fullUnreadCountsAreIndependentOfPreviewLimit() {
        for (size in listOf(1, 8, 20, 50)) {
            val unread = (1L..size.toLong()).map { message(it) }
            val snapshot = chatNotificationSnapshot(unread, size, 0, 0)
            assertEquals(size, snapshot.unreadCount)
            assertEquals(unread.takeLast(10).map { it.text }, snapshot.lines.map { it.text })
            assertEquals(size.toLong(), snapshot.through)
            assertTrue(snapshot.alert)
        }
    }

    @Test fun authenticatedMediaGroupsUpdateSilentlyAndDeduplicateAttachments() {
        val first = message(1, "private.jpg", NotificationMedia.Photo, "bulk")
        assertEquals("🖼️ Photo", chatNotificationSnapshot(listOf(first), 1, 0, 0).lines.single().text)
        val second = message(2, "private2.jpg", NotificationMedia.Photo, "bulk", known = true)
        val third = message(3, "private.mp4", NotificationMedia.Video, "bulk", known = true)
        val mixed = chatNotificationSnapshot(listOf(first, second, third, third), 3, 0, 1)
        assertEquals("🖼️ 2 Photos  ·  🎥 1 Video", mixed.lines.single().text)
        assertFalse(mixed.alert)
        val voice = message(4, "recording.m4a", NotificationMedia.Voice)
        val updated = chatNotificationSnapshot(listOf(first, second, third, voice), 4, 0, 3)
        assertEquals("🎙️ Voice message", updated.lines.last().text)
        assertTrue(updated.alert)
    }

    @Test fun progressiveAlbumsKeepOnePreviewThroughFiftyAttachments() {
        for (medium in listOf(NotificationMedia.Photo, NotificationMedia.Video)) {
            val album = mutableListOf<NotificationMessage>()
            var announced = 0L
            for (i in 1L..50L) {
                album += message(i, media = medium, album = "album", known = i > 1)
                val preview = chatNotificationSnapshot(album, album.size, 0L, announced)
                assertEquals(medium.label(i.toInt(), mixed = false), preview.lines.single().text)
                assertEquals(i.toInt(), preview.unreadCount)
                assertEquals(i == 1L, preview.alert)
                announced = preview.through
            }
        }
    }

    @Test fun dismissalPreservesUnreadCountAndNeverHidesLaterArrivals() {
        val dismissed = message(1)
        val later = message(2, "Line one\nLine two 👀")
        val resync = chatNotificationSnapshot(listOf(dismissed), 1, 1, 1)
        assertTrue(resync.lines.isEmpty())
        assertEquals(1, resync.unreadCount)
        val snapshot = chatNotificationSnapshot(listOf(dismissed, later), 2, 1, 1)
        assertEquals(later.text, snapshot.lines.single().text)
        assertEquals(1L, snapshot.after)
        assertTrue(snapshot.alert)
        assertFalse(chatNotificationSnapshot(listOf(dismissed, later), 2, 1, 2).alert)
    }
}
