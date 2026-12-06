package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallVideoRecoveryTest {
    @Test fun cameraStallRequiresLocalConsentAndHasBoundedBackoff() {
        assertFalse(CameraRecoveryPolicy.stalled(false, 100_000, 1))
        assertFalse(CameraRecoveryPolicy.stalled(true, 100_000, 0))
        assertFalse(CameraRecoveryPolicy.stalled(true, 7999, 1000))
        assertTrue(CameraRecoveryPolicy.stalled(true, 8000, 1000))
        assertEquals(750L, CameraRecoveryPolicy.backoff(0))
        assertEquals(20_000L, CameraRecoveryPolicy.backoff(100))
    }

    @Test fun encoderStallRequiresFreshCaptureAndUsableTransport() {
        val watch = VideoFlowWatchdog()
        val flow = VideoFlowSample(encodedFrames = 0.0)
        fun sample(now: Long, transport: Boolean = true, sending: Boolean = true, capture: Boolean = true, bandwidth: Double? = 500_000.0) =
            watch.sample(now, transport, sending, capture, false, true, bandwidth, flow)
        repeat(5) { assertTrue(sample(it * 2000L, bandwidth = 50_000.0).isEmpty()) }
        repeat(5) { assertTrue(sample(10_000 + it * 2000L, transport = false).isEmpty()) }
        repeat(5) { assertTrue(sample(20_000 + it * 2000L, sending = false).isEmpty()) }
        repeat(5) { assertTrue(sample(30_000 + it * 2000L, capture = false).isEmpty()) }
        assertTrue(sample(40_000).isEmpty())
        assertTrue(sample(42_000).isEmpty())
        assertEquals(listOf(VideoStall.ENCODER), sample(44_000))
        repeat(5) { assertTrue(sample(46_000 + it * 2000L).isEmpty()) }
        assertEquals(listOf(VideoStall.ENCODER), sample(56_000, bandwidth = null))
    }

    @Test fun distinguishesDecoderFromMissingPacketsAndMissingTrackDelivery() {
        fun run(flow: VideoFlowSample, fresh: Boolean, incoming: Boolean = true): Set<VideoStall> {
            val watch = VideoFlowWatchdog()
            return (1..5).flatMap {
                watch.sample(it * 2000L, true, false, false, incoming, fresh, null, flow)
            }.toSet()
        }
        assertEquals(setOf(VideoStall.DECODER), run(VideoFlowSample(decodedFrames = 0.0, receivedBytes = 5000.0), false))
        assertEquals(setOf(VideoStall.INBOUND_SILENCE), run(VideoFlowSample(decodedFrames = 0.0, receivedBytes = 0.0), false))
        assertEquals(setOf(VideoStall.TRACK_DELIVERY), run(VideoFlowSample(decodedFrames = 20.0, receivedBytes = 5000.0), false))
        assertEquals(setOf(VideoStall.INBOUND_SILENCE), run(VideoFlowSample(), false))
        assertTrue(run(VideoFlowSample(), true).isEmpty())
        assertTrue(run(VideoFlowSample(), false, false).isEmpty())
        assertTrue(run(VideoFlowSample(decodedFrames = 0.0, receivedBytes = 0.0), false, false).isEmpty())
    }

    @Test fun longHealthyCallAndTransientLossDoNotTriggerRefresh() {
        val watch = VideoFlowWatchdog()
        repeat(1800) { i ->
            val interrupted = i % 25 in 0..1
            val flow = if (interrupted) VideoFlowSample(0.0, 0.0, 0.0, 0.0)
                else VideoFlowSample(48.0, 48.0, 800_000.0, 800_000.0)
            assertTrue(watch.sample(i * 2000L, !interrupted, true, true, true, !interrupted, 5_000_000.0, flow).isEmpty())
        }
    }

    @Test fun diagnosticsAreBounded() {
        val journal = CallDiagnosticJournal(3)
        repeat(100) { journal.record(it * 1000L, "TEST_EVENT", "sample=$it") }
        assertEquals(3, journal.recent().lines().size)
        assertTrue(journal.recent().contains("sample=99"))
        assertFalse(journal.recent().contains("sample=0"))
    }
}
