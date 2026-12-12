package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test
import org.webrtc.RTCStats
import org.webrtc.RTCStatsReport

class CallStatsSamplerTest {
    @Test fun diagnosticsDistinguishDirectUdpFromTurnTcpAndReadSelectedPairsBandwidth() {
        fun report(relay: Boolean): RTCStatsReport {
            fun stat(id: String, type: String, vararg fields: Pair<String, Any>) =
                RTCStats(1_000_000L, type, id, mapOf(*fields))
            val stats = listOf(
                stat("video", "outbound-rtp", "kind" to "video", "transportId" to "transport",
                    "bytesSent" to 1000L, "framesEncoded" to 10L, "qualityLimitationReason" to "bandwidth"),
                stat("transport", "transport", "selectedCandidatePairId" to "pair"),
                stat("pair", "candidate-pair", "localCandidateId" to "local", "remoteCandidateId" to "remote",
                    "availableOutgoingBitrate" to 900_000.0, "currentRoundTripTime" to .25),
                stat("local", "local-candidate", "candidateType" to if (relay) "relay" else "srflx",
                    "protocol" to "udp", "relayProtocol" to if (relay) "tcp" else "udp"),
                stat("remote", "remote-candidate", "candidateType" to "srflx", "protocol" to "udp"))
            return RTCStatsReport(1_000_000L, stats.associateBy { it.id })
        }
        val direct = CallStatsSampler().read(report(false))
        assertEquals("Direct P2P", direct.flow.route)
        assertTrue(direct.diagnostic.contains("Route: Direct P2P · UDP"))
        val relay = CallStatsSampler().read(report(true))
        assertEquals("TURN relay", relay.flow.route)
        assertTrue(relay.diagnostic.contains("Route: TURN relay · TCP"))
        assertEquals(900_000.0, relay.availableVideoBps!!, 0.0)
        assertEquals(250.0, relay.rttMs!!, 0.0)
    }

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
