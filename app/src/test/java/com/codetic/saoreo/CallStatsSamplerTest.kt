package com.codetic.saoreo

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class CallStatsSamplerTest {
    private fun report(us: Long, sent: Long, received: Long, frames: Long): RTCStatsReport {
        fun stat(type: String, id: String, vararg fields: Pair<String, Any>) =
            RTCStats(us, type, id, fields.toMap())
        val stats = listOf(
            stat("outbound-rtp", "out", "kind" to "video", "bytesSent" to sent,
                "framesEncoded" to frames, "frameWidth" to 1920, "frameHeight" to 1080),
            stat("inbound-rtp", "in", "kind" to "video", "bytesReceived" to received,
                "framesDecoded" to frames, "frameWidth" to 1280, "frameHeight" to 720),
            stat("transport", "transport", "selectedCandidatePairId" to "pair"),
            stat("candidate-pair", "pair", "localCandidateId" to "local", "remoteCandidateId" to "remote"),
            stat("local-candidate", "local", "candidateType" to "host", "protocol" to "udp"),
            stat("remote-candidate", "remote", "candidateType" to "relay", "protocol" to "udp"),
        )
        return RTCStatsReport(us, stats.associateBy { it.id })
    }

    @Test fun reportsSeparateMeasuredRatesAndDetectsRemoteRelay() {
        val sampler = CallStatsSampler()
        sampler.read(report(1_000_000, 0, 0, 0))
        val result = sampler.read(report(2_000_000, 500_000, 250_000, 24)).diagnostic
        assertTrue(result.contains("Outgoing: 1920×1080 · 24.0 fps · 4000.0 kbps"))
        assertTrue(result.contains("Incoming: 1280×720 · 24.0 fps · 2000.0 kbps"))
        assertTrue(result.contains("TURN relay · UDP"))
        assertTrue(result.contains("Encoder: Unavailable"))
    }

    @Test fun frameDeltasDistinguishStallsFromCounterResets() {
        val sampler = CallStatsSampler()
        assertNull(sampler.read(report(1_000_000, 100, 100, 10)).flow.encodedFrames)
        val moving = sampler.read(report(2_000_000, 500, 800, 24)).flow
        assertEquals(14.0, moving.encodedFrames ?: Double.NaN, 0.0)
        assertEquals(700.0, moving.receivedBytes ?: Double.NaN, 0.0)
        val still = sampler.read(report(3_000_000, 500, 900, 24)).flow
        assertEquals(0.0, still.decodedFrames ?: Double.NaN, 0.0)
        assertEquals(100.0, still.receivedBytes ?: Double.NaN, 0.0)
        val reset = sampler.read(report(4_000_000, 0, 0, 0)).flow
        assertNull(reset.encodedFrames)
        assertNull(reset.receivedBytes)
    }

    @Test fun audioPacketRatesDistinguishMissingStatsFromIdleStreams() {
        fun audioReport(us: Long, sent: Long, received: Long): RTCStatsReport {
            val outbound = RTCStats(us, "outbound-rtp", "send", mapOf("kind" to "audio", "packetsSent" to sent))
            val inbound = RTCStats(us, "inbound-rtp", "receive", mapOf("mediaType" to "audio", "packetsReceived" to received))
            return RTCStatsReport(us, mapOf(outbound.id to outbound, inbound.id to inbound))
        }
        val sampler = CallStatsSampler()
        val first = sampler.read(audioReport(1_000_000, 0, 0))
        assertTrue(!first.receivedAudio)
        assertTrue(first.diagnostic.contains("Audio packets/s (send / receive): Unavailable / Unavailable"))
        val flowing = sampler.read(audioReport(2_000_000, 40, 25))
        assertTrue(flowing.receivedAudio)
        assertTrue(flowing.diagnostic.contains("Audio packets/s (send / receive): 40.0 / 25.0"))
        assertTrue(sampler.read(audioReport(3_000_000, 40, 0)).diagnostic
            .contains("Audio packets/s (send / receive): 0.0 / Unavailable"))
    }
}
