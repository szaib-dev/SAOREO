package com.codetic.saoreo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingRingDeliveryTest {
    @Test
    fun resolvedPushSuppressesAnInFlightLookupAndLaterWakeForTheSameCall() {
        val delivery = IncomingRingDelivery()
        val revision = delivery.socketRevision
        delivery.resolve("first")

        assertFalse(delivery.canApplyLookup("first", revision, null))
        assertFalse(delivery.canApplyLookup("first", delivery.socketRevision, null))
        assertTrue(delivery.canApplyLookup("second", delivery.socketRevision, null))
    }

    @Test
    fun lookupCannotReplaceNewerSocketState() {
        val delivery = IncomingRingDelivery()
        val revision = delivery.socketRevision
        delivery.socketState()

        assertFalse(delivery.canApplyLookup("first", revision, "second"))
        assertFalse(delivery.canApplyLookup("first", revision, null))
        assertTrue(delivery.canApplyLookup("first", revision, "first"))
    }

    @Test
    fun acknowledgementIsScopedToOneCall() {
        val delivery = IncomingRingDelivery()
        assertFalse(delivery.isAcknowledged("first"))
        delivery.acknowledge("first")
        assertTrue(delivery.isAcknowledged("first"))
        assertFalse(delivery.isAcknowledged("second"))
    }
}
