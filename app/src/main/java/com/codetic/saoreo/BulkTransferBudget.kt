package com.codetic.saoreo

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Share the bulk part pacing budget across uploads and downloads while media is active. */
internal object BulkTransferBudget {
    private val watchSessions = java.util.concurrent.atomic.AtomicInteger()
    private val pace = Mutex()
    fun watchChanged(active: Boolean) {
        if (active) watchSessions.incrementAndGet() else watchSessions.decrementAndGet()
    }
    fun realtime(): Boolean = TogetherActiveCallService.inCall.value || watchSessions.get() > 0
    suspend fun beforePart(bytes: Int) {
        if (realtime()) pace.withLock { if (realtime()) delay(350L * bytes / (48 * 1024)) }
    }
}
