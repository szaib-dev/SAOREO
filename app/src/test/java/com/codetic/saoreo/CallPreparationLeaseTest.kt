package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallPreparationLeaseTest {
    @Test fun ringingPreparationLivesUntilRingExpiryWithAcceptanceGrace() {
        assertEquals(25_000L, CallPreparationLease("a", "a", 30_000, null).cleanupDelay(10_000))
        assertEquals(5_000L, CallPreparationLease("a", "a", 30_000, null).cleanupDelay(31_000))
    }

    @Test fun rejectionAndReplacedRingReleaseOnlyTheOldPreparation() {
        assertEquals(5_000L, CallPreparationLease("a", null, 0, null).cleanupDelay(10_000))
        assertEquals(5_000L, CallPreparationLease("a", "b", 80_000, null).cleanupDelay(10_000))
    }

    @Test fun acceptanceAndActiveCallsCannotBeExpiredByPreparation() {
        assertNull(CallPreparationLease("a", null, 0, "a").cleanupDelay(10_000))
        assertNull(CallPreparationLease(null, "a", 30_000, null).cleanupDelay(10_000))
    }
}
