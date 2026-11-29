package com.codetic.saoreo

internal data class CallAudioFlow(
    val sentPerSecond: Double? = null,
    val receivedPerSecond: Double? = null,
    val capturedSecondsPerSecond: Double? = null,
    val emittedSamplesPerSecond: Double? = null,
    val loss: Double? = null,
    val jitterMs: Double? = null,
)

internal enum class AudioStall { Capture, Send, Receive, Playout }

/** Unknown counters and deliberately muted directions are never treated as stalled. */
internal class CallAudioWatchdog {
    private val stalledSince = mutableMapOf<AudioStall, Long>()
    private var lastRepair = -30_000L
    var impaired: Boolean = false
        private set

    fun reset() {
        stalledSince.clear()
        lastRepair = -30_000L
        impaired = false
    }

    fun sample(now: Long, transportReady: Boolean, microphone: Boolean, expectRemote: Boolean,
        outputEnabled: Boolean, flow: CallAudioFlow): AudioStall? {
        val stalled = if (transportReady) buildList {
            when {
                microphone && flow.capturedSecondsPerSecond == 0.0 -> add(AudioStall.Capture)
                microphone && flow.sentPerSecond == 0.0 -> add(AudioStall.Send)
            }
            when {
                expectRemote && flow.receivedPerSecond == 0.0 -> add(AudioStall.Receive)
                expectRemote && outputEnabled && (flow.receivedPerSecond ?: 0.0) > 0 &&
                    flow.emittedSamplesPerSecond == 0.0 -> add(AudioStall.Playout)
            }
        } else emptyList()
        stalledSince.keys.retainAll(stalled.toSet())
        stalled.forEach { stalledSince.putIfAbsent(it, now) }
        val sustained = stalled.firstOrNull { now - stalledSince.getValue(it) >= 6_000 }
        impaired = sustained != null
        if (sustained == null || now - lastRepair < 20_000) return null
        lastRepair = now
        return sustained
    }
}
