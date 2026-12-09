package com.codetic.saoreo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateChatMediaTest {
    private val photo = ChatAttachment("a".repeat(32), "photo.jpg", "image/jpeg",
        256, "b".repeat(64), false, 0, emptyList())

    @Test fun privateMediaUsesAnOpaqueMimeForOlderClientsAndRetainsTheOriginalType() {
        val wire = photo.copy(privateMedia = true).json()
        assertEquals("application/x-saoreo-private", wire.getString("mime"))
        assertEquals("image/jpeg", wire.getString("privateMime"))
        assertEquals(photo.copy(privateMedia = true), ChatAttachment.parse(wire))
        assertEquals(NotificationMedia.Private, NotificationMedia.from(wire.getString("mime"), false))
    }

    @Test fun privateMediaIgnoresPreviewFieldsAndRejectsNonVisualTypes() {
        val wire = photo.copy(privateMedia = true).json()
            .put("thumbnail", "AAAA")
            .put("preview", AttachmentPreview("c".repeat(32), 20, "d".repeat(64), 4, 4).json())
        val decoded = requireNotNull(ChatAttachment.parse(wire))
        assertTrue(decoded.privateMedia)
        assertNull(decoded.thumbnail)
        assertNull(decoded.preview)
        assertNull(ChatAttachment.parse(wire.put("privateMime", "audio/mp4")))
    }

    @Test fun existingAttachmentsRetainTheirLegacyEncoding() {
        val wire = photo.json()
        assertFalse(wire.has("privateMime"))
        assertEquals(photo, ChatAttachment.parse(wire))
    }

    @Test fun attachmentDescriptorsAcceptTwoGigabytesOnlyWithTheNewChunkSize() {
        val large = photo.copy(size = CHAT_ATTACHMENT_MAX, partBytes = 512 * 1024)
        assertEquals(3815, large.parts)
        assertEquals(large, ChatAttachment.parse(large.json()))
        assertNull(ChatAttachment.parse(large.json().put("size", CHAT_ATTACHMENT_MAX + 1)))
        assertNull(ChatAttachment.parse(large.json().put("partBytes", 48 * 1024)))
        assertNull(ChatAttachment.parse(large.json().put("partBytes", 1)))
    }

    @Test fun stickerDescriptorsRemainCompatibleWithImageAttachments() {
        val sticker = photo.copy(sticker = true)
        assertEquals(sticker, ChatAttachment.parse(sticker.json()))
        assertEquals("image/jpeg", sticker.json().getString("mime"))
        assertFalse(requireNotNull(ChatAttachment.parse(sticker.json().put("mime", "video/mp4"))).sticker)
    }
}
