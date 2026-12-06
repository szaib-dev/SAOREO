package com.codetic.saoreo

/** Used on the main thread to reconcile authenticated socket and push paths. */
internal class IncomingRingDelivery {
    private val resolved = linkedSetOf<String>()
    private val acknowledged = linkedSetOf<String>()
    var socketRevision = 0L
        private set

    fun socketState() {
        socketRevision++
    }

    fun canApplyLookup(id: String, revision: Long, currentId: String?): Boolean =
        id !in resolved && (revision == socketRevision || currentId == id)

    fun isResolved(id: String) = id in resolved
    fun isAcknowledged(id: String) = id in acknowledged

    fun resolve(id: String) = remember(resolved, id)
    fun acknowledge(id: String) = remember(acknowledged, id)

    private fun remember(ids: MutableSet<String>, id: String) {
        ids.add(id)
        if (ids.size > 128) ids.remove(ids.first())
    }
}
