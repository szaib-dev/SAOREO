package com.codetic.saoreo

internal enum class VideoStall { ENCODER, OUTBOUND_SILENCE, DECODER, INBOUND_SILENCE, TRACK_DELIVERY }

internal enum class PeerVideoRepair { DeferForNetwork, RefreshSender, RestartCamera }

/** A remote decoder cannot establish that our camera capture has failed. */
internal fun peerVideoRepair(captureStalled: Boolean, networkLimited: Boolean, manual: Boolean): PeerVideoRepair = when {
    captureStalled -> PeerVideoRepair.RestartCamera
    manual || !networkLimited -> PeerVideoRepair.RefreshSender
    else -> PeerVideoRepair.DeferForNetwork
}

/** Start the initial ICE timeout after verification, not while waiting for the signed handshake. */
internal class InitialMediaTimeout {
    private var armed = false
    fun arm(now: Long, active: Boolean, authenticated: Boolean, connected: Boolean): Long? {
        if (!active || !authenticated || connected || armed) return null
        armed = true
        return now + 15_000
    }
    fun reset() { armed = false }
}

internal data class VideoFlowSample(
    val encodedFrames: Double? = null, val decodedFrames: Double? = null,
    val sentBytes: Double? = null, val receivedBytes: Double? = null,
    val route: String = "Unavailable",
)

/** Use track freshness as a fallback when an expected inbound RTP stream disappears. */
internal class VideoFlowWatchdog {
    private val consecutive = IntArray(VideoStall.entries.size)
    private val observedSince = LongArray(VideoStall.entries.size) { -1L }
    private val lastRecovery = LongArray(VideoStall.entries.size) { -30_000L }

    fun sample(now: Long, healthyTransport: Boolean, sending: Boolean, captureFresh: Boolean,
        incoming: Boolean, trackFresh: Boolean, bandwidth: Double?, flow: VideoFlowSample,
        mediaReady: Boolean = true, encoderNetworkLimited: Boolean = false): List<VideoStall> {
        // ICE connectivity alone does not mean the initial RTP media path is established.
        val healthyMedia = healthyTransport && mediaReady
        val observed = booleanArrayOf(
            healthyMedia && sending && captureFresh && !encoderNetworkLimited && (bandwidth == null || bandwidth >= 180_000) &&
                flow.encodedFrames == 0.0,
            healthyMedia && sending && (flow.encodedFrames ?: 0.0) > 0 && flow.sentBytes == 0.0,
            healthyMedia && incoming && (flow.receivedBytes ?: 0.0) > 0 &&
                (flow.decodedFrames == 0.0 || flow.decodedFrames == null && !trackFresh),
            healthyMedia && incoming && !trackFresh &&
                (flow.receivedBytes ?: 0.0) == 0.0 && (flow.decodedFrames ?: 0.0) == 0.0,
            healthyMedia && incoming && !trackFresh && (flow.decodedFrames ?: 0.0) > 0,
        )
        return buildList {
            VideoStall.entries.forEachIndexed { index, reason ->
                consecutive[index] = if (observed[index]) (consecutive[index] + 1).coerceAtMost(5) else 0
                if (!observed[index]) observedSince[index] = -1L
                else if (observedSince[index] < 0) observedSince[index] = now
                val threshold = 2
                // Audio startup polls every 200ms; two such samples are not a video stall.
                if (consecutive[index] >= threshold && now - observedSince[index] >= 2_000 &&
                    now - lastRecovery[index] >= 6_000) {
                    lastRecovery[index] = now
                    consecutive[index] = 0
                    add(reason)
                }
            }
        }
    }

    fun reset() { consecutive.fill(0); observedSince.fill(-1L) }
}

internal class RemoteVideoRecovery {
    private var requestedAt: Long? = null
    private var restartAt: Long? = null

    fun update(now: Long, lastFrame: Long, expected: Boolean, stalled: Boolean, send: (Boolean) -> Boolean) {
        val request = requestedAt
        if (!expected || request != null && lastFrame > request) reset()
        if (!expected) return
        val restart = restartAt
        if (requestedAt == null) {
            if (stalled && send(false)) requestedAt = now
        } else if (now - checkNotNull(requestedAt) >= 4_000 &&
            (restart == null || now - restart >= 30_000) && send(true)) {
            restartAt = now
        }
    }

    fun reset() {
        requestedAt = null
        restartAt = null
    }
}

internal object CameraRecoveryPolicy {
    const val stallMillis = 7_000L
    fun stalled(requested: Boolean, now: Long, lastFrame: Long): Boolean =
        requested && lastFrame > 0 && now - lastFrame >= stallMillis
    fun backoff(attempt: Int): Long = longArrayOf(750, 1500, 3000, 6000, 12_000, 20_000)[attempt.coerceIn(0, 5)]
}

/** Warning timing must remain the same during fast audio-startup and normal polling. */
internal class CallWarningFilter {
    private var pending: String? = null
    private var since = 0L
    fun update(warning: String?, now: Long): String? {
        if (warning != pending) { pending = warning; since = now }
        return warning?.takeIf { now - since >= 2_000 }
    }
    fun reset() { pending = null; since = 0L }
}

/** Only locally generated event codes and coarse numeric/context data are recorded. */
internal class CallDiagnosticJournal(private val limit: Int = 80) {
    private val events = ArrayDeque<String>()
    fun record(elapsed: Long, event: String, details: String = "") {
        require(event.matches(Regex("[A-Z0-9_]{1,48}")))
        if (events.size >= limit) events.removeFirstOrNull()
        events.addLast("${elapsed}ms $event ${details.take(300)}".trimEnd())
    }
    fun recent(): String = events.joinToString("\n")
    fun clear() = events.clear()
}
