package com.codetic.saoreo

import androidx.work.*
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.TimeUnit

/** Push carries a wake-up identifier only. Room and call information comes from authenticated HTTPS. */
class TogetherMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        getSharedPreferences("together-push", MODE_PRIVATE).edit().putString("token", token).apply()
        scheduleRegistration(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] == "chat_wake") {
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
        if (!pairing.resumeAvailabilityAtBoot) return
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

        internal fun scheduleInbox(context: android.content.Context, expedite: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork("paired-chat-inbox", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<PairedChatWakeWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .apply { if (expedite) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                    .build())
        }

        internal fun register(app: android.app.Application) {
            if (com.google.firebase.FirebaseApp.getApps(app).isEmpty()) return
            scheduleRegistration(app)
        }
        private fun scheduleRegistration(context: android.content.Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("call-push-registration", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<CallPushRegistrationWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }
}

class CallPushRegistrationWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result { return try {
        val pairing = (applicationContext as SaoreoApp).pairing
        val prefs = applicationContext.getSharedPreferences("together-push", 0)
        if (com.google.firebase.FirebaseApp.getApps(applicationContext).isEmpty()) return Result.failure()
        if (prefs.getString("token", null) == null) {
            val token = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.google.android.gms.tasks.Tasks.await(FirebaseMessaging.getInstance().token, 10, TimeUnit.SECONDS)
            }
            prefs.edit().putString("token", token).apply()
        }
        if (pairing.registerPush()) {
            val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val messaging = FirebaseMessaging.getInstance()
                com.google.android.gms.tasks.Tasks.await(messaging.deleteToken(), 10, TimeUnit.SECONDS)
                com.google.android.gms.tasks.Tasks.await(messaging.token, 10, TimeUnit.SECONDS)
            }
            applicationContext.getSharedPreferences("together-push", 0).edit().putString("token", fresh).apply()
            if (pairing.registerPush()) throw java.io.IOException("FCM registration was rejected")
        }
        Result.success()
    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
    catch (_: Exception) { if (runAttemptCount < 5) Result.retry() else Result.failure() }
    }
}

class CallPushWakeWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SaoreoApp
        val id = inputData.getString("ring") ?: return Result.failure()
        return try {
            if (inputData.getBoolean("decline", false)) app.pairing.respondRing(id, false)
            else app.pairing.refreshIncoming(id, notify = true)
            Result.success()
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (http: ChatHttpError) {
            if (http.code in setOf(403, 404, 409, 410)) Result.success()
            else if (runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (_: java.io.IOException) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }
}

class PairedChatWakeWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SaoreoApp
        return try {
            app.pairing.refreshMessages()
            TogetherMessagingService.scheduleMediaSync(applicationContext)
            Result.success()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: java.io.IOException) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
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
