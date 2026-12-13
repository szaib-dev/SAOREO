package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallDiagnosticTimelineTest {
    @Test fun longCallsRetainStartupLatestMeasurementsAndBoundedSamples() {
        val timeline = CallDiagnosticTimeline(10)
        repeat(3000) { timeline.sample(it * 10_000L, "Route sample=$it") }
        val text = timeline.render()
        assertTrue(text.contains("At 0ms\nRoute sample=0"))
        assertTrue(text.contains("Route sample=2999"))
        assertTrue(Regex("At \\d+ms").findAll(text).count() <= 10)
    }

    @Test fun eventBudgetPreservesStartupAndLatestDropWithoutRecordingUnboundedText() {
        val timeline = CallDiagnosticTimeline()
        timeline.event(0, "CALL_STARTED", "")
        repeat(500) { timeline.event(it * 1000L, "NETWORK_CHANGED", "x".repeat(1000)) }
        timeline.event(501_000, "REMOTE_OR_REVOKED_CALL_END", "")
        val text = timeline.render()
        assertTrue(text.contains("0ms CALL_STARTED"))
        assertTrue(text.contains("501000ms REMOTE_OR_REVOKED_CALL_END"))
        assertTrue(text.length < 55_000)
    }
}
