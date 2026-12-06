package com.codetic.saoreo

import android.content.Context
import android.util.Log
import androidx.work.*
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.TimeUnit

/** Push carries a wake-up identifier only. Room and call information comes from authenticated HTTPS. */
class TogetherMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        scheduleRegistration(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] == "chat_wake") {
            Log.i("TogetherDelivery", "Chat push received")
            scheduleInbox(applicationContext, expedite = message.priority == RemoteMessage.PRIORITY_HIGH)
            return
        }
        val type = message.data["type"]
        if (type !in setOf("call_wake", "call_resolved")) return
        val id = message.data["ring"]?.takeIf { it.matches(Regex("[a-f0-9]{16}")) } ?: return
        val pairing = (application as SaoreoApp).pairing
        if (type == "call_resolved") {
            scheduleWake(applicationContext, id, expedite = false, resolved = true)
            return
        }
        if (!pairing.resumeAvailabilityAtBoot) {
            Log.i("TogetherDelivery", "Call push ignored: background calling disabled")
            return
        }
        Log.i("TogetherDelivery", "Call push received priority=${message.priority}")
        scheduleWake(applicationContext, id, expedite = message.priority == RemoteMessage.PRIORITY_HIGH)
    }

    companion object {
        internal fun resumePairing(context: android.content.Context) {
            val app = context.applicationContext as SaoreoApp
            if (app.pairing.server == null) return
            register(app)
            scheduleChatSync(context)
        }

        internal fun scheduleWake(context: android.content.Context, id: String, expedite: Boolean = true, decline: Boolean = false, resolved: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork("call-${if (decline) "decline" else if (resolved) "resolved" else "wake"}-$id", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CallPushWakeWorker>()
                    .setInputData(workDataOf("ring" to id, "decline" to decline))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                    .apply { if (expedite) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }.build())
        }

        internal fun scheduleChatSync(context: android.content.Context, expedite: Boolean = false) {
            scheduleInbox(context, expedite)
            scheduleMediaSync(context)
        }

        internal fun scheduleCallEnd(context: android.content.Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("paired-call-termination", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CallEndWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS).build())
        }

        internal fun scheduleVoiceDownloads(context: android.content.Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("paired-chat-voice", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<PairedVoiceDownloadWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }

        internal fun scheduleMediaSync(context: android.content.Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("paired-chat-media", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PairedMediaWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }

        internal fun scheduleInbox(context: Context, expedite: Boolean = false) {
            InboxWake.signal(context)
            val work = WorkManager.getInstance(context)
            val workName = if (expedite) "paired-chat-inbox-urgent" else "paired-chat-inbox-v2"
            work.enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP,
                InboxWake.request(expedite).build())
            // KEEP can drop a wake-up just as a running worker returns. This
            // second slot drains the persisted signal after the active run ends.
            work.enqueueUniqueWork("paired-chat-inbox-follow-up", ExistingWorkPolicy.REPLACE,
                InboxWake.request(false).setInitialDelay(3, TimeUnit.SECONDS).build())
        }

        internal fun register(app: android.app.Application) {
            if (!FirebaseApp.getApps(app).any { it.name == FirebaseApp.DEFAULT_APP_NAME }) {
                Log.w("TogetherDelivery", "Default Firebase configuration unavailable")
                return
            }
            Log.i("TogetherDelivery", "Default Firebase initialized")
            scheduleRegistration(app)
            WorkManager.getInstance(app).enqueueUniquePeriodicWork("paired-push-recovery",
                ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<CallPushRegistrationWorker>(12, TimeUnit.HOURS)
                    .setInitialDelay(12, TimeUnit.HOURS).setInputData(workDataOf("periodic" to true))
                    .setConstraints(InboxWake.network).build())
        }

        internal fun scheduleRegistration(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("call-push-registration-v2", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CallPushRegistrationWorker>()
                    .setConstraints(InboxWake.network)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }
}

private object InboxWake {
    val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val drain = Mutex()
    private const val REQUESTED = "inbox-requested"
    private const val COMPLETED = "inbox-completed"

    private fun prefs(context: Context) = context.getSharedPreferences("together-push", Context.MODE_PRIVATE)

    @Synchronized
    fun signal(context: Context) {
        val prefs = prefs(context)
        prefs.edit().putLong(REQUESTED, prefs.getLong(REQUESTED, 0) + 1).apply()
    }

    fun requested(context: Context) = prefs(context).getLong(REQUESTED, 0)
    fun completed(context: Context) = prefs(context).getLong(COMPLETED, 0)
    fun finish(context: Context, generation: Long) {
        prefs(context).edit().putLong(COMPLETED, generation).apply()
    }

    fun request(expedite: Boolean) = OneTimeWorkRequestBuilder<PairedChatWakeWorker>()
        .setConstraints(network).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
        .apply { if (expedite) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
}

internal enum class PushRegistration { REGISTERED, NOT_PAIRED, INVALID_TOKEN }

class CallPushRegistrationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = registration.withLock {
        if (!FirebaseApp.getApps(applicationContext).any { it.name == FirebaseApp.DEFAULT_APP_NAME }) {
            Log.w("TogetherDelivery", "Push registration skipped: Firebase unavailable")
            return@withLock Result.failure()
        }
        val pairing = (applicationContext as SaoreoApp).pairing
        if (pairing.server == null) return@withLock Result.success()
        try {
            var status = pairing.registerPush(firebaseToken(renew = false))
            if (status == PushRegistration.INVALID_TOKEN) status = pairing.registerPush(firebaseToken(renew = true))
            Log.i("TogetherDelivery", "Push registration status=${status.name}")
            when (status) {
                PushRegistration.INVALID_TOKEN -> Result.retry()
                PushRegistration.NOT_PAIRED -> Result.success()
                PushRegistration.REGISTERED -> {
                    if (isPeriodic || runAttemptCount > 0) TogetherMessagingService.scheduleInbox(applicationContext)
                    Result.success()
                }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            Log.w("TogetherDelivery", "Push registration failed; retry scheduled")
            Result.retry()
        }
    }

    private val isPeriodic get() = inputData.getBoolean("periodic", false)

    private suspend fun firebaseToken(renew: Boolean): String =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val messaging = FirebaseMessaging.getInstance()
            if (renew) com.google.android.gms.tasks.Tasks.await(messaging.deleteToken(), 10, TimeUnit.SECONDS)
            com.google.android.gms.tasks.Tasks.await(messaging.token, 10, TimeUnit.SECONDS)
        }

    companion object {
        private val registration = Mutex()
    }
}

class CallPushWakeWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SaoreoApp
        val id = inputData.getString("ring") ?: return Result.failure()
        return try {
            if (inputData.getBoolean("decline", false)) app.pairing.respondRing(id, false)
            else {
                try {
                    app.pairing.refreshIncoming(id, notify = true)
                } catch (error: java.io.IOException) {
                    // A call lasts 30 seconds. Give the first lookup one quick
                    // retry before handing it back to WorkManager's backoff.
                    if (runAttemptCount != 0) throw error
                    kotlinx.coroutines.delay(500)
                    app.pairing.refreshIncoming(id, notify = true)
                }
            }
            Result.success()
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (http: ChatHttpError) {
            if (http.code in setOf(403, 404, 409, 410)) Result.success()
            else if (runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (_: java.io.IOException) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }
}

class PairedChatWakeWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = InboxWake.drain.withLock {
        val app = applicationContext as SaoreoApp
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            // Persist completion only after the inbox and receipt reconciliation succeeds.
            while (true) {
                val generation = InboxWake.requested(applicationContext)
                if (generation == InboxWake.completed(applicationContext)) break
                app.pairing.refreshMessages()
                TogetherMessagingService.scheduleMediaSync(applicationContext)
                InboxWake.finish(applicationContext, generation)
            }
            Log.i("TogetherDelivery", "Inbox worker complete ms=${android.os.SystemClock.elapsedRealtime() - started}")
            Result.success()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: java.io.IOException) {
            Log.w("TogetherDelivery", "Inbox worker retry")
            Result.retry()
        }
    }
}


class PairedVoiceDownloadWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as SaoreoApp).pairing.refreshVoiceDownloads()
        return Result.success()
    }
}

class PairedMediaWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        (applicationContext as SaoreoApp).pairing.refreshMedia()
        Result.success()
    } catch (cancel: kotlinx.coroutines.CancellationException) {
        throw cancel
    } catch (_: java.io.IOException) {
        if (runAttemptCount < 5) Result.retry() else Result.failure()
    }
}


class CallEndWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val pairing = (applicationContext as SaoreoApp).pairing
        return if (pairing.syncCallEnds()) Result.success() else if (runAttemptCount < 6) Result.retry() else Result.failure()
    }
}
