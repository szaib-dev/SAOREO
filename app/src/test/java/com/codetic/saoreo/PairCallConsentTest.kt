package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class PairCallConsentTest {
    @Test fun consentIsBoundAndSingleUse() {
        val consent = PairCallConsent()
        consent.allow("peer-a", "call-a", PairKind.AUDIO, 100)
        assertFalse(consent.consume("peer-b", "call-a", PairKind.AUDIO, 10))
        assertFalse(consent.consume("peer-a", "call-b", PairKind.AUDIO, 10))
        assertFalse(consent.consume("peer-a", "call-a", PairKind.VIDEO, 10))
        assertTrue(consent.consume("peer-a", "call-a", PairKind.AUDIO, 10))
        assertFalse(consent.consume("peer-a", "call-a", PairKind.AUDIO, 11))
    }

    @Test fun consentExpiresAndCanBeRevoked() {
        val consent = PairCallConsent()
        consent.allow("peer", "call", PairKind.VIDEO, 100)
        assertFalse(consent.consume("peer", "call", PairKind.VIDEO, 100))
        consent.allow("peer", "call", PairKind.VIDEO, 200)
        consent.clear()
        assertFalse(consent.consume("peer", "call", PairKind.VIDEO, 101))
    }
}
