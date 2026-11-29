package com.codetic.saoreo

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns received attachment jobs independently of the screens and workers that await them. */
internal class ChatDownloads(private val scope: CoroutineScope) {
    enum class State { Downloading, Ready, Failed }

    private val jobs = mutableMapOf<String, Deferred<File>>()
    private val mutable = MutableStateFlow<Map<String, State>>(emptyMap())
    val states = mutable.asStateFlow()

    @Synchronized
    fun start(key: String, download: suspend () -> File): Deferred<File> {
        jobs[key]?.takeUnless { it.isCancelled }?.let { return it }
        val job = scope.async(start = CoroutineStart.LAZY) { download() }
        jobs[key] = job
        mutable.value += key to State.Downloading
        job.invokeOnCompletion { failure ->
            synchronized(this) {
                if (jobs[key] === job) {
                    jobs.remove(key)
                    val next = mutable.value - key
                    mutable.value = when (failure) {
                        null -> {
                            val ready = next.filterValues { it == State.Ready }.keys
                            (if (ready.size >= 256) next - ready.first() else next) + (key to State.Ready)
                        }
                        is CancellationException, is AttachmentDownloadPaused -> next
                        else -> next + (key to State.Failed)
                    }
                }
            }
        }
        job.start()
        return job
    }

    @Synchronized
    fun cancel(key: String) {
        jobs[key]?.cancel()
    }

    @Synchronized
    fun retainConversation(conversation: String?) {
        val prefix = conversation?.let { "$it:" }
        jobs.keys.filter { prefix == null || !it.startsWith(prefix) }.forEach { jobs[it]?.cancel() }
        mutable.value = mutable.value.filterKeys { prefix != null && it.startsWith(prefix) }
    }
}

internal fun retryableVoiceTransfer(error: java.io.IOException): Boolean = when (error) {
    is ChatHttpError -> error.code == 404 || error.code == 408 || error.code == 429 || error.code in 500..599
    is java.io.InterruptedIOException, is java.net.SocketException, is java.net.UnknownHostException,
    is java.io.EOFException -> true
    else -> false
}

internal fun voiceDownloadFraction(bytes: Long?, total: Long): Float? =
    bytes?.takeIf { total > 0 }?.let { it.coerceIn(0, total).toFloat() / total.toFloat() }
