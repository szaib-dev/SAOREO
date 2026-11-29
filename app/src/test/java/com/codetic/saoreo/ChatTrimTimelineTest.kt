package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class ChatTrimTimelineTest {
    @Test fun handlesCannotCrossAndShortClipsRemainValid() {
        assertEquals(DraftTrimRange(3500, 4000), moveTrimEdge(DraftTrimRange(0, 4000), DraftTrimEdge.START, 3900, 4000))
        assertEquals(DraftTrimRange(1000, 1500), moveTrimEdge(DraftTrimRange(1000, 4000), DraftTrimEdge.END, 200, 4000))
        assertEquals(DraftTrimRange(0, 200), moveTrimEdge(DraftTrimRange(0, 200), DraftTrimEdge.START, 100, 200))
        assertEquals(DraftTrimRange(0, 4000), moveTrimEdge(DraftTrimRange(0, 4000), DraftTrimEdge.SCRUB, 2000, 4000))
    }

    @Test fun losslessStartUsesPreviousKeyframe() {
        assertEquals(1000L, previousTrimKeyframe(1900, listOf(0, 1000, 2000)))
        assertEquals(0L, previousTrimKeyframe(300, listOf(0, 1000)))
        assertEquals("0:00.5", draftTrimTime(500))
        assertEquals("1:04", draftTrimTime(64_000))
    }

    @Test fun sizeEstimateReflectsActualSampleDistribution() {
        val buckets = longArrayOf(1000, 9000)
        assertEquals(1500L, estimateTrimBytes(11_000, 2000, DraftTrimRange(0, 1000), buckets, 1000))
        assertEquals(9500L, estimateTrimBytes(11_000, 2000, DraftTrimRange(1000, 2000), buckets, 1000))
        assertEquals(11_000L, estimateTrimBytes(11_000, 2000, DraftTrimRange(0, 2000), buckets, 1000))
    }
}
