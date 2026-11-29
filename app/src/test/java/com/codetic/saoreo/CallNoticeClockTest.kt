package com.codetic.saoreo

import org.junit.Assert.assertEquals
import org.junit.Test

class CallNoticeClockTest {
    @Test fun startsAtVerifiedConnectionOnlyAndKeepsDurationDuringReconnect() {
        val clock = CallNoticeClock()
        assertEquals(0L, clock.eventTime(0, 950, 100_000))
        assertEquals(100_000L, clock.eventTime(1_000, 1_250, 100_250))
        assertEquals(100_000L, clock.eventTime(0, 2_500, 101_500))
        assertEquals(100_000L, clock.eventTime(2_800, 2_800, 101_800))
        assertEquals(0L, CallNoticeClock().eventTime(0, 2_900, 101_900))
    }
}
