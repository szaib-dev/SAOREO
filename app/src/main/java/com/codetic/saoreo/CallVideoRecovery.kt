package com.codetic.saoreo

internal enum class VideoStall { ENCODER, DECODER, INBOUND_SILENCE, TRACK_DELIVERY }

internal data class VideoFlowSample(
    val encodedFrames: Double? = null, val decodedFrames: Double? = null,
    val sentBytes: Double? = null, val receivedBytes: Double? = null,
    val route: String = "Unavailable",
)

/** Use track freshness as a fallback when an expected inbound RTP stream disappears. */
internal class VideoFlowWatchdog {
    private val consecutive = IntArray(VideoStall.entries.size)
    private val lastRecovery = LongArray(VideoStall.entries.size) { -30_000L }

    fun sample(now: Long, healthyTransport: Boolean, sending: Boolean, captureFresh: Boolean,
        incoming: Boolean, trackFresh: Boolean, bandwidth: Double?, flow: VideoFlowSample): List<VideoStall> {
        val observed = booleanArrayOf(
            healthyTransport && sending && captureFresh && (bandwidth == null || bandwidth >= 180_000) &&
                flow.encodedFrames == 0.0,
            healthyTransport && incoming && (flow.receivedBytes ?: 0.0) > 0 && flow.decodedFrames == 0.0,
            healthyTransport && incoming && !trackFresh &&
                (flow.receivedBytes ?: 0.0) == 0.0 && (flow.decodedFrames ?: 0.0) == 0.0,
            healthyTransport && incoming && !trackFresh && (flow.decodedFrames ?: 0.0) > 0,
        )
        return buildList {
            VideoStall.entries.forEachIndexed { index, reason ->
                consecutive[index] = if (observed[index]) (consecutive[index] + 1).coerceAtMost(5) else 0
                val threshold = if (reason == VideoStall.INBOUND_SILENCE) 5 else 3
                if (consecutive[index] >= threshold && now - lastRecovery[index] >= 12_000) {
                    lastRecovery[index] = now
                    consecutive[index] = 0
                    add(reason)
                }
            }
        }
    }

    fun reset() { consecutive.fill(0) }
}

internal object CameraRecoveryPolicy {
    const val stallMillis = 7_000L
    fun stalled(requested: Boolean, now: Long, lastFrame: Long): Boolean =
        requested && lastFrame > 0 && now - lastFrame >= stallMillis
    fun backoff(attempt: Int): Long = longArrayOf(750, 1500, 3000, 6000, 12_000, 20_000)[attempt.coerceIn(0, 5)]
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
