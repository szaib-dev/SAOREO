package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class PairedCallLifecycleTest {
    @Test fun cancelledAttemptCannotBeRevivedByLaunchOrAnotherTerminalEvent() {
        val lifecycle = PairedCallLifecycle()
        assertTrue(lifecycle.observe(PairedCallState("old", CallPhase.Requesting)))
        assertTrue(lifecycle.observe(PairedCallState("old", CallPhase.Ended)))
        assertTrue(lifecycle.observe(PairedCallState("new", CallPhase.Requesting)))
        assertFalse(lifecycle.observe(PairedCallState("old", CallPhase.Attaching, 99)))
        assertFalse(lifecycle.observe(PairedCallState("old", CallPhase.Failed, 100)))
        assertEquals("new", lifecycle.current?.id)
        assertTrue(lifecycle.observe(PairedCallState("new", CallPhase.Accepted, 1)))
    }

    @Test fun onlyNewServerRevisionsAdvanceAndRecoverTheSameCall() {
        val lifecycle = PairedCallLifecycle()
        for ((index, phase) in listOf(CallPhase.Accepted, CallPhase.Attaching,
            CallPhase.Verifying, CallPhase.Connecting, CallPhase.Connected).withIndex()) {
            assertTrue(lifecycle.observe(PairedCallState("call", phase, index.toLong())))
        }
        assertTrue(lifecycle.observe(PairedCallState("call", CallPhase.Reconnecting, 5)))
        assertFalse(lifecycle.observe(PairedCallState("call", CallPhase.Connected, 4)))
        assertTrue(lifecycle.observe(PairedCallState("call", CallPhase.Connected, 6)))
        assertFalse(lifecycle.observe(PairedCallState("other", CallPhase.Attaching, 7)))
        assertTrue(lifecycle.observe(PairedCallState("call", CallPhase.Failed)))
        assertFalse(lifecycle.observe(PairedCallState("call", CallPhase.Attaching, 9)))
    }

    @Test fun failedServiceReservationCannotClaimOwnershipDuringRedial() {
        val gate = CallServiceGate<Any>()
        val first = Any()
        val second = Any()
        val failed = checkNotNull(gate.reserve("first", first))
        assertNull(gate.active)
        assertTrue(gate.discard(failed))
        val redial = checkNotNull(gate.reserve("second", second))
        assertFalse(gate.promote(failed))
        assertFalse(gate.release(first))
        assertEquals(redial, gate.pending)
        assertTrue(gate.promote(redial))
        assertSame(second, gate.active?.call)
        assertNull(gate.pending)
        assertTrue(gate.release(second))
        assertNull(gate.active)
    }
}
