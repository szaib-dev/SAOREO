package com.codetic.saoreo

/** Only an unaccepted preparation may expire; an accepted call belongs to its normal lifecycle. */
internal data class CallPreparationLease(
    val warmingId: String?,
    val ringingId: String?,
    val ringingUntil: Long,
    val launchId: String?,
) {
    fun cleanupDelay(now: Long): Long? {
        val id = warmingId ?: return null
        if (launchId == id) return null
        return if (ringingId == id) (ringingUntil - now).coerceAtLeast(0L) + 5_000L else 5_000L
    }
}
