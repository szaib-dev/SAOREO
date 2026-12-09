package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class CallStatsSamplerTest {
    @Test fun activeSsrcWinsOverFrozenOlderStreamWithMoreLifetimeFrames() {
        val sampler = CallStatsSampler()
        fun report(time: Long, activeFrames: Long, activeBytes: Long): RTCStatsReport {
            fun stream(id: String, frames: Long, bytes: Long) =
                RTCStats(time, "inbound-rtp", id, mapOf<String, Any>(
                    "kind" to "video", "framesDecoded" to frames, "bytesReceived" to bytes))
            return RTCStatsReport(time, linkedMapOf(
                "old" to stream("old", 10000, 1000000),
                "new" to stream("new", activeFrames, activeBytes)))
        }
        sampler.read(report(1000000, 10, 1000))
        val sample = sampler.read(report(3000000, 50, 6000))
        assertEquals(40.0, sample.flow.decodedFrames!!, 0.0)
        assertEquals(5000.0, sample.flow.receivedBytes!!, 0.0)
        val next = sampler.read(report(5000000, 90, 11000))
        assertEquals(40.0, next.flow.decodedFrames!!, 0.0)
    }
}
