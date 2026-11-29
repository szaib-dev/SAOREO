package com.codetic.saoreo

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class VoiceTransferStateTest {
    @Test fun reportsOnlyKnownByteProgress() {
        assertNull(voiceDownloadFraction(null, 800))
        assertNull(voiceDownloadFraction(400, 0))
        assertEquals(.5f, voiceDownloadFraction(400, 800)!!, 0f)
        assertEquals(1f, voiceDownloadFraction(900, 800)!!, 0f)
    }

    @Test fun onlyTransientErrorsAreAutomaticallyRetried() {
        assertTrue(retryableVoiceTransfer(SocketTimeoutException()))
        assertTrue(retryableVoiceTransfer(ChatHttpError(404)))
        assertTrue(retryableVoiceTransfer(ChatHttpError(503)))
        assertFalse(retryableVoiceTransfer(ChatHttpError(410)))
        assertFalse(retryableVoiceTransfer(ChatHttpError(401)))
        assertFalse(retryableVoiceTransfer(IOException("Attachment integrity check failed")))
    }
}
