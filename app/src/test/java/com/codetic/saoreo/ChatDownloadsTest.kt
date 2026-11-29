package com.codetic.saoreo

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ChatDownloadsTest {
    @Test fun leavingPreviewDoesNotCancelSharedDownload() = runBlocking {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val downloads = ChatDownloads(owner)
            val release = CompletableDeferred<Unit>()
            val key = "pair:attachment"
            val job = downloads.start(key) { release.await(); File("completed") }
            val viewer = launch { job.await() }
            viewer.cancelAndJoin()
            assertEquals(ChatDownloads.State.Downloading, downloads.states.value[key])
            assertSame(job, downloads.start(key) { error("Duplicate transfer") })
            release.complete(Unit)
            assertEquals(File("completed"), withTimeout(3000) { job.await() })
            assertEquals(ChatDownloads.State.Ready, downloads.states.value[key])
        } finally {
            owner.cancel()
        }
    }

    @Test fun cancellationAndFailureAllowExplicitRetry() = runBlocking {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val downloads = ChatDownloads(owner)
            val key = "pair:attachment"
            val first = downloads.start(key) { CompletableDeferred<File>().await() }
            downloads.cancel(key)
            first.join()
            assertTrue(first.isCancelled)
            assertNull(downloads.states.value[key])
            val failed = downloads.start(key) { throw IOException("Transfer interrupted") }
            failed.join()
            assertEquals(ChatDownloads.State.Failed, downloads.states.value[key])
            assertEquals(File("resumed"), downloads.start(key) { File("resumed") }.await())
            assertEquals(ChatDownloads.State.Ready, downloads.states.value[key])
        } finally {
            owner.cancel()
        }
    }
}
