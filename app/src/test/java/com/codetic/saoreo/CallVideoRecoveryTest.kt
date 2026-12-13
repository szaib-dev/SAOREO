package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class CallVideoRecoveryTest {
    @Test fun congestionControllersIntentionalFrameSuspensionIsNotAnEncoderFailure() {
        val watch = VideoFlowWatchdog()
        repeat(20) { i ->
            assertTrue(watch.sample(i * 2_000L, true, true, true, false, true, 521_800.0,
                VideoFlowSample(encodedFrames = 0.0), encoderNetworkLimited = true).isEmpty())
        }
        assertTrue(watch.sample(40_000, true, true, true, false, true, 521_800.0, VideoFlowSample(encodedFrames = 0.0)).isEmpty())
        assertEquals(listOf(VideoStall.ENCODER), watch.sample(42_000, true, true, true, false, true,
            521_800.0, VideoFlowSample(encodedFrames = 0.0)))
    }

    @Test fun lowBandwidthCannotBeMisdiagnosedAsACameraCaptureFailure() {
        assertEquals(PeerVideoRepair.DeferForNetwork, peerVideoRepair(false, true, false))
        assertEquals(PeerVideoRepair.RefreshSender, peerVideoRepair(false, true, true))
        assertEquals(PeerVideoRepair.RefreshSender, peerVideoRepair(false, false, false))
        assertEquals(PeerVideoRepair.RestartCamera, peerVideoRepair(true, true, false))
    }

    @Test fun slowIdentityHandshakeCannotConsumeTheInitialIceTimeout() {
        val timeout = InitialMediaTimeout()
        assertNull(timeout.arm(0, active = true, authenticated = false, connected = false))
        assertNull(timeout.arm(15_000, active = true, authenticated = false, connected = false))
        assertEquals(40_000L, timeout.arm(25_000, active = true, authenticated = true, connected = false))
        assertNull(timeout.arm(26_000, active = true, authenticated = true, connected = false))
        timeout.reset()
        assertNull(timeout.arm(50_000, active = false, authenticated = true, connected = false))
        assertEquals(66_000L, timeout.arm(51_000, active = true, authenticated = true, connected = false))
    }

    @Test fun iceConnectivityWithoutInitialMediaDoesNotStartVideoRecovery() {
        val watch = VideoFlowWatchdog()
        val empty = VideoFlowSample(encodedFrames = 0.0, decodedFrames = 0.0, sentBytes = 0.0, receivedBytes = 0.0)
        repeat(15) {
            assertTrue(watch.sample(it * 2_000L, true, true, true, true, false,
                300_000.0, empty, mediaReady = false).isEmpty())
        }
        assertTrue(watch.sample(30_000, true, true, true, true, false, 300_000.0, empty).isEmpty())
        assertEquals(setOf(VideoStall.ENCODER, VideoStall.INBOUND_SILENCE),
            watch.sample(32_000, true, true, true, true, false, 300_000.0, empty).toSet())
    }

    @Test fun bandwidthWarningRequiresRealElapsedTimeAndCannotBorrowAnotherWarningsSamples() {
        val filter = CallWarningFilter()
        repeat(10) { assertNull(filter.update("bandwidth", it * 200L)) }
        assertEquals("bandwidth", filter.update("bandwidth", 2_000))
        assertNull(filter.update("device", 2_200))
        assertNull(filter.update(null, 4_500))
        assertNull(filter.update("bandwidth", 4_700))
        assertEquals("bandwidth", filter.update("bandwidth", 6_700))
        filter.reset()
        assertNull(filter.update("bandwidth", 7_000))
    }

    @Test fun fastStartupPollingCannotTriggerPrematureEncoderOrReceiveRecovery() {
        val watch = VideoFlowWatchdog()
        val empty = VideoFlowSample(encodedFrames = 0.0, decodedFrames = 0.0, sentBytes = 0.0, receivedBytes = 0.0)
        repeat(10) {
            assertTrue(watch.sample(it * 200L, true, true, true, true, false, 300_000.0, empty).isEmpty())
        }
        val flowing = VideoFlowSample(2.0, 2.0, 3000.0, 3000.0)
        assertTrue(watch.sample(2_000, true, true, true, true, true, 300_000.0, flowing).isEmpty())
        assertTrue(watch.sample(4_000, true, true, true, true, false, 300_000.0, empty).isEmpty())
        assertEquals(setOf(VideoStall.ENCODER, VideoStall.INBOUND_SILENCE),
            watch.sample(6_000, true, true, true, true, false, 300_000.0, empty).toSet())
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
