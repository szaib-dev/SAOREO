package com.codetic.saoreo

/** Local, single-use permission to enter a specific paired session. */
internal class PairCallConsent {
    private data class Grant(val peer: String, val id: String, val kind: PairKind, val until: Long)
    private var grant: Grant? = null

    fun allow(peer: String, id: String, kind: PairKind, until: Long) {
        grant = Grant(peer, id, kind, until)
    }

    fun consume(peer: String, id: String, kind: PairKind, now: Long): Boolean {
        val current = grant ?: return false
        if (current.until <= now) { clear(); return false }
        if (current.peer != peer || current.id != id || current.kind != kind) return false
        clear()
        return true
    }

    fun clear() { grant = null }
}
