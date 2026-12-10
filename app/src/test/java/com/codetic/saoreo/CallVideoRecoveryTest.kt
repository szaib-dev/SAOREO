package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallVideoRecoveryTest {
    @Test fun slowRemoteCameraStartupIsNotTreatedAsAnImmediateRtpStall() {
        val startup = RemoteVideoStartupGuard()
        val watchdog = VideoFlowWatchdog()
        val recovery = RemoteVideoRecovery()
        val requests = mutableListOf<Boolean>()
        fun sample(now: Long, lastFrame: Long = 0, expected: Boolean = true) {
            val monitor = startup.shouldMonitor(now, expected, lastFrame)
            val stalled = watchdog.sample(now, true, false, false, monitor,
                lastFrame > 0 && now - lastFrame < 4_000, null, VideoFlowSample())
            recovery.update(now, lastFrame, monitor, VideoStall.INBOUND_SILENCE in stalled) {
                requests += it
                true
            }
        }
        for (time in listOf(0L, 2_000L, 4_000L, 6_000L)) {
            sample(time)
            assertTrue("Camera was restarted before startup grace elapsed: $time", requests.isEmpty())
        }
        sample(8_000)
        assertEquals(listOf(false), requests)
        sample(12_000)
        assertEquals(listOf(false, true), requests)
        sample(14_000, lastFrame = 13_000)
        sample(18_000)
        assertEquals(listOf(false, true), requests)
    }

    @Test fun startupGraceResetsAfterCameraTurnsOffAndDoesNotReuseOldFrames() {
        val guard = RemoteVideoStartupGuard()
        assertFalse(guard.shouldMonitor(10_000, true, 0))
        assertTrue(guard.shouldMonitor(10_500, true, 10_100))
        assertFalse(guard.shouldMonitor(12_000, false, 10_100))
        assertFalse(guard.shouldMonitor(14_000, true, 10_100))
        assertFalse(guard.shouldMonitor(18_000, true, 10_100))
        assertTrue(guard.shouldMonitor(20_000, true, 10_100))
        guard.reset()
        assertFalse(guard.shouldMonitor(22_000, true, 10_100))
    }

    @Test fun pausedRemoteCancelsPendingRecoveryAndRestartsAreRateLimited() {
        val recovery = RemoteVideoRecovery()
        val requests = mutableListOf<Boolean>()
        fun sample(time: Long, expected: Boolean = true, stall: Boolean = false) {
            recovery.update(time, 0, expected, stall) { requests.add(it) }
        }
        sample(6000, stall = true)
        sample(8000, expected = false)
        sample(12000, expected = false)
        assertEquals(listOf(false), requests)
        sample(14000, stall = true)
        sample(18000)
        sample(28000)
        assertEquals(listOf(false, false, true), requests)
        sample(48000)
        assertEquals(listOf(false, false, true, true), requests)
    }

    @Test fun remoteRecoveryRequiresNewFramesAndEscalatesWithoutAnotherStallEvent() {
        val recovery = RemoteVideoRecovery()
        val sent = mutableListOf<Boolean>()
        fun update(now: Long, frame: Long = 0, expected: Boolean = true, stalled: Boolean = false) {
            recovery.update(now, frame, expected, stalled) { restart -> sent.add(restart) }
        }
        update(6_000, stalled = true)
        update(8_000)
        assertEquals(listOf(false), sent)
        update(10_000)
        update(12_000)
        assertEquals(listOf(false, true), sent)
        update(20_000, frame = 11_000)
        update(30_000)
        assertEquals(listOf(false, true), sent)
        update(32_000, expected = false, stalled = true)
        assertEquals(listOf(false, true), sent)
    }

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
        assertEquals(listOf(VideoStall.ENCODER), sample(42_000))
        assertTrue(sample(44_000).isEmpty())
        assertTrue(sample(46_000).isEmpty())
        assertEquals(listOf(VideoStall.ENCODER), sample(48_000, bandwidth = null))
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

    @Test fun encodedFramesWithoutOutboundRtpTriggerTheirOwnRecovery() {
        val watch = VideoFlowWatchdog()
        val flow = VideoFlowSample(encodedFrames = 20.0, sentBytes = 0.0)
        assertTrue(watch.sample(2000, true, true, true, false, true, 500_000.0, flow).isEmpty())
        assertEquals(listOf(VideoStall.OUTBOUND_SILENCE),
            watch.sample(4000, true, true, true, false, true, 500_000.0, flow))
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
