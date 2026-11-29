package com.codetic.saoreo

internal enum class CallPhase {
    Idle, Requesting, Ringing, Accepted, Attaching, Verifying, Connecting, Connected, Reconnecting, Ending, Ended, Failed;

    val terminal get() = this == Ended || this == Failed

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

internal data class PairedCallState(val id: String, val phase: CallPhase, val revision: Long = 0)

/** All callbacks, including late HTTP responses, must still belong to the current call. */
internal class PairedCallLifecycle {
    private val finished = LinkedHashSet<String>()
    var current: PairedCallState? = null
        private set

    fun observe(next: PairedCallState): Boolean {
        val previous = current
        if (next.id in finished) return false
        if (next.phase.terminal) {
            finished += next.id
            if (finished.size > 64) finished.remove(finished.first())
        }
        if (previous != null && !previous.phase.terminal && previous.id != next.id) return false
        if (previous?.id == next.id && !next.phase.terminal) {
            if (next.revision < previous.revision || previous.phase == CallPhase.Ending) return false
            if (next.revision == previous.revision && next.phase.ordinal < previous.phase.ordinal) return false
        }
        current = next
        return true
    }

    fun isFinished(id: String): Boolean = id in finished
}

/** Android's startForegroundService request is only a reservation until promotion succeeds. */
internal class CallServiceGate<T : Any> {
    data class Claim<T>(val id: String, val call: T)

    var pending: Claim<T>? = null
        private set
    var active: Claim<T>? = null
        private set

    fun reserve(id: String, call: T): Claim<T>? {
        if (pending != null || active != null) return null
        return Claim(id, call).also { pending = it }
    }

    fun promote(claim: Claim<T>): Boolean {
        if (pending !== claim) return false
        active = claim
        pending = null
        return true
    }

    fun discard(claim: Claim<T>): Boolean {
        if (pending !== claim) return false
        pending = null
        return true
    }

    fun release(call: T): Boolean {
        val matched = pending?.call === call || active?.call === call
        if (pending?.call === call) pending = null
        if (active?.call === call) active = null
        return matched
    }
}
