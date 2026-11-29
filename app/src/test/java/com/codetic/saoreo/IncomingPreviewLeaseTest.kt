package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class IncomingPreviewLeaseTest {
    @Test fun previewCanTransferOnlyToTheMatchingAcceptedCall() {
        val lease = IncomingPreviewLease()
        assertTrue(lease.open("incoming"))
        assertFalse(lease.open("other"))
        assertFalse(lease.takeForCall("old"))
        assertFalse(lease.takeForCall(null))
        assertEquals("incoming", lease.id)
        assertTrue(lease.takeForCall("incoming"))
        assertNull(lease.id)
        assertFalse(lease.takeForCall("incoming"))
    }

    @Test fun releasingOrFailingPreviewDoesNotAffectADifferentCall() {
        val lease = IncomingPreviewLease()
        assertTrue(lease.open("first"))
        lease.clear()
        assertFalse(lease.takeForCall("first"))
        assertTrue(lease.open("second"))
        lease.fail("first")
        assertEquals("second", lease.id)
        lease.fail("second")
        assertNull(lease.id)
        assertFalse(lease.open("second"))
        assertTrue(lease.open("third"))
    }

    @Test fun previewRequiresEveryPrivacyAndForegroundGate() {
        assertTrue(canPreviewIncomingVideo(true, true, true, true, true))
        for (missing in 0..4) {
            val allowed = List(5) { it != missing }
            assertFalse(canPreviewIncomingVideo(allowed[0], allowed[1], allowed[2], allowed[3], allowed[4]))
        }
    }

    @Test fun ringingExpiresAndStaleCallStateCannotAffectIt() {
        assertEquals(IncomingVideoStage.Ringing, stage(ringing = "ring"))
        assertEquals(IncomingVideoStage.Ringing, stage(ringing = "ring", failed = "old"))
        assertEquals(IncomingVideoStage.Finished, stage(ringing = "ring", now = 30))
        assertEquals(IncomingVideoStage.Finished, stage(failed = "ring"))
        assertEquals(IncomingVideoStage.Finished, stage())
    }

    @Test fun acceptanceBridgesTheRingToRoomGapButTerminationWinsOverAnAttachedRoom() {
        assertEquals(IncomingVideoStage.Connecting, stage(ringing = "ring", accepted = true))
        assertEquals(IncomingVideoStage.Connecting, stage(accepted = true))
        assertEquals(IncomingVideoStage.Finished, stage(accepted = true, now = 30))
        assertEquals(IncomingVideoStage.Connecting, stage(accepted = true, room = "ring", now = 31))
        assertEquals(IncomingVideoStage.Finished, stage(accepted = true, room = "ring", failed = "ring"))
    }

    private fun stage(
        ringing: String? = null, accepted: Boolean = false, room: String? = null,
        failed: String? = null, now: Long = 10,
    ) = incomingVideoStage("ring", ringing, accepted, room, failed, now, 30)
}
