package com.codetic.saoreo

import android.content.Intent
import androidx.core.content.ContextCompat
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
        if (message.data["type"] != "call_wake") return
        val id = message.data["ring"]?.takeIf { it.matches(Regex("[a-f0-9]{16}")) } ?: return
        val pairing = (application as SaoreoApp).pairing
        if (!pairing.resumeAvailabilityAtBoot) return
        if (message.priority == RemoteMessage.PRIORITY_HIGH) {
            runCatching {
                ContextCompat.startForegroundService(this, Intent(this, TogetherAvailabilityService::class.java)
                    .putExtra("pushRing", id))
            }.onFailure { scheduleWake(id) }
        } else scheduleWake(id)
    }

    private fun scheduleWake(id: String) {
        WorkManager.getInstance(this).enqueueUniqueWork("call-wake-$id", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CallPushWakeWorker>().setInputData(workDataOf("ring" to id))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
    }

    companion object {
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
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                app.getSharedPreferences("together-push", MODE_PRIVATE).edit().putString("token", token).apply()
                scheduleRegistration(app)
            }
        }
        private fun scheduleRegistration(context: android.content.Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("call-push-registration", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CallPushRegistrationWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }
}

class CallPushRegistrationWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val pairing = (applicationContext as SaoreoApp).pairing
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

class CallPushWakeWorker(context: android.content.Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SaoreoApp
        val id = inputData.getString("ring") ?: return Result.failure()
        return try {
            app.pairing.refreshIncoming(id)
            Result.success()
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { Result.failure() }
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
