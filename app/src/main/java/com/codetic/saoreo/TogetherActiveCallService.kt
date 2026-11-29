package com.codetic.saoreo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.os.Bundle
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.UUID
import androidx.core.content.ContextCompat

internal const val EXTRA_RESTORE_ACTIVE_CALL = "com.codetic.saoreo.RESTORE_ACTIVE_CALL"

internal class CallNoticeClock {
    private var connectedWallTime = 0L

    fun eventTime(verifiedAt: Long, nowElapsed: Long, nowWall: Long): Long {
        if (verifiedAt <= 0) return connectedWallTime
        if (connectedWallTime == 0L) connectedWallTime = nowWall - (nowElapsed - verifiedAt).coerceAtLeast(0L)
        return connectedWallTime
    }
}

/** Keeps the accepted call eligible to capture audio when another Android activity is visible. */
class TogetherActiveCallService : Service() {
    private var cameraAllowed = false
    private var notificationOwner: String? = null
    private var startingVideo = false
    private var notificationClock = CallNoticeClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updates: Job? = null
    private var dismissPending: PendingIntent? = null
    private var returnPending: PendingIntent? = null
    private var lastNotice: Notice? = null

    private data class Notice(val video: Boolean, val state: String, val since: Long,
        val name: String, val accent: Int, val photoRevision: Int)
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent.action == "start") {
            val request = ownership.pending?.takeIf { it.id == intent.getStringExtra("owner") }
            if (request == null) {
                if (ownership.active == null && ownership.pending == null) stopSelf(startId)
                return START_NOT_STICKY
            }
            cameraAllowed = intent.getBooleanExtra("cameraAllowed", false)
            notificationOwner = request.id
            startingVideo = intent.getBooleanExtra("video", false)
            notificationClock = CallNoticeClock()
            lastNotice = null
            try {
                ChatRecorder.interruptForCall()
                promote(false, request.call)
                request.call.start(startingVideo,
                    !intent.getBooleanExtra("muted", false), intent.getBooleanExtra("speaker", false))
                check(request.call.state.value.active)
                check(ownership.promote(request))
                activeService = this
                callInProgress.value = true
                request.call.notificationRingId()?.let { TogetherIncomingNotifications.clear(this, it) }
                watchNotice(request.id, request.call)
            } catch (_: RuntimeException) {
                ownership.discard(request)
                notificationOwner = null
                request.call.startupFailed("Couldn’t start the calling service. Open Together and try again.")
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        val claim = ownership.active ?: run {
            if (ownership.pending == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent.getStringExtra("owner") != claim.id) return START_NOT_STICKY
        val call = claim.call
        if (intent.action == "hangup") {
            if (intent.data == Uri.fromParts("saoreo-call", claim.id, null) && call.state.value.active) call.hangUp()
            return START_NOT_STICKY
        }
        val projection = intent.getParcelableExtra("projection", Intent::class.java)
        cameraAllowed = cameraAllowed || intent.getBooleanExtra("cameraAllowed", false)
        try {
            promote(projection != null || call.state.value.sharing, call)
            if (projection != null) call.shareScreen(projection)
        } catch (_: RuntimeException) {
            if (projection != null) call.reportError("Couldn’t start screen sharing. Open the call and try again.")
            else call.reportError("Couldn’t enable the camera. Open Together and try again.")
        }
        return START_NOT_STICKY
    }

    private val manager get() = getSystemService(NotificationManager::class.java)
    private val pairing get() = (application as SaoreoApp).pairing
    private val notificationChannel = "together-active-call"

    private fun presentation(state: TogetherCallState): Notice {
        val now = notificationClock.eventTime(state.connectedAtMs, SystemClock.elapsedRealtime(), System.currentTimeMillis())
        val connection = when {
            now == 0L -> "Connecting"
            state.connection == "Connected" -> ""
            else -> "Reconnecting"
        }
        val protectName = getSharedPreferences("together-lock", MODE_PRIVATE).getBoolean("enabled", false)
        return Notice(startingVideo || state.videoUpgraded, connection, now,
            if (protectName) "" else pairing.state.value.partner.orEmpty(),
            pairing.appearance.theme.value.accent, if (protectName) 0 else pairing.appearance.photoRevision.value)
    }

    private fun watchNotice(owner: String, call: TogetherCall) {
        updates?.cancel()
        updates = scope.launch {
            launch {
                while (isActive && ownership.active?.id == owner) {
                    ensureNotice(owner, call)
                    delay(2500)
                }
            }
            combine(call.state, pairing.state, pairing.appearance.theme, pairing.appearance.photoRevision) { state, _, _, _ ->
                if (state.active) presentation(state) else null
            }.distinctUntilChanged().collect { notice ->
                if (notice != null) ensureNotice(owner, call)
            }
        }
    }

    private fun ensureNotice(owner: String, call: TogetherCall) {
        if (!call.state.value.active || ownership.active?.id != owner) return
        val issue = when {
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED ->
                "Allow notifications to see the ongoing call."
            !manager.areNotificationsEnabled() -> "SAOREO notifications are turned off."
            manager.getNotificationChannel(notificationChannel)?.importance == NotificationManager.IMPORTANCE_NONE ->
                "The Active Together calls notification channel is turned off."
            else -> null
        }
        if (issue != null) {
            noticeIssue.value = issue
            return
        }
        val notice = presentation(call.state.value)
        if (lastNotice != notice || manager.activeNotifications.none { it.id == NOTIFICATION_ID }) {
            runCatching { manager.notify(NOTIFICATION_ID, notification(owner, notice)) }
                .onSuccess { lastNotice = notice }
                .onFailure { android.util.Log.w("TogetherCallNotice", "Could not post ongoing call", it) }
        }
        noticeIssue.value = if (manager.activeNotifications.any { it.id == NOTIFICATION_ID }) null
            else "Android is withholding the ongoing call notification. Check notification settings."
    }

    private fun notification(owner: String, notice: Notice): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, TogetherActivity::class.java)
            .setAction(EXTRA_RESTORE_ACTIVE_CALL).setData(Uri.fromParts("saoreo-open-call", owner, null))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val hangup = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction("hangup")
            .setData(Uri.fromParts("saoreo-call", owner, null)).putExtra("owner", owner), flags)
        dismissPending = hangup
        returnPending = open
        val icon = ongoingCallIcon(notice.video)
        val type = if (notice.video) "Video call" else "Audio call"
        val body = if (notice.state.isBlank()) type else "$type · ${notice.state}"
        val publicNotice = Notification.Builder(this, notificationChannel).setSmallIcon(icon)
            .setContentTitle("SAOREO").setContentText(body).build()
        val name = notice.name.ifBlank { "SAOREO" }
        val person = if (notice.name.isBlank()) android.app.Person.Builder().setName(name).build()
            else PairedChatNotifications.partner(this, name)
        val builder = Notification.Builder(this, notificationChannel).setSmallIcon(icon)
            .setContentTitle(name).setContentText(body).setContentIntent(open)
            .setColor(notice.accent).setOnlyAlertOnce(true).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setShowWhen(notice.since > 0).setUsesChronometer(notice.since > 0)
            .setCategory(Notification.CATEGORY_CALL).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotice).setAllowSystemGeneratedContextualActions(false)
            .setStyle(Notification.CallStyle.forOngoingCall(person, hangup).setIsVideo(notice.video)
                .setDeclineButtonColorHint(0xffff4f51.toInt()))
        if (notice.since > 0) {
            builder.setWhen(notice.since)
            if (Build.VERSION.SDK_INT >= 36 && manager.canPostPromotedNotifications()) {
                builder.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
            }
        }
        return builder.build()
    }

    private fun promote(sharing: Boolean, call: TogetherCall) {
        val owner = notificationOwner ?: return
        manager.createNotificationChannel(NotificationChannel(
            notificationChannel, "Active Together calls", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
        })
        val notice = presentation(call.state.value)
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            (if (cameraAllowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0) or
            (if (sharing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
        startForeground(NOTIFICATION_ID, notification(owner, notice), types)
        lastNotice = notice
    }

    private fun removeNotification() {
        updates?.cancel()
        noticeIssue.value = null
        dismissPending?.cancel()
        returnPending?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        scope.cancel()
        removeNotification()
        if (activeService === this) {
            activeService = null
            ownership.active?.call?.let { call ->
                ownership.release(call)
                callInProgress.value = false
                call.stop()
            }
        }
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 84
        private val noticeIssue = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        internal val notificationIssue: kotlinx.coroutines.flow.StateFlow<String?> = noticeIssue
        private val callInProgress = kotlinx.coroutines.flow.MutableStateFlow(false)
        internal val inCall: kotlinx.coroutines.flow.StateFlow<Boolean> = callInProgress
        internal fun microphoneReserved(): Boolean = ownership.pending != null || ownership.active != null
        internal fun activeChatSession(): String? = ownership.active?.call?.activeChatSession()
        internal fun revokePairedCall() {
            (ownership.active ?: ownership.pending)?.call?.revokePairedSession()
        }
        internal fun terminatePairedCall(id: String) {
            (ownership.active ?: ownership.pending)?.call?.terminatePairedCall(id)
        }
        private val ownership = CallServiceGate<TogetherCall>()
        private var activeService: TogetherActiveCallService? = null
        private val main = Handler(Looper.getMainLooper())

        internal fun begin(context: Context, call: TogetherCall, cameraAllowed: Boolean, video: Boolean, muted: Boolean = false, speaker: Boolean = false): Boolean {
            ownership.active?.let { return it.call === call }
            ownership.pending?.let { return it.call === call }
            val request = ownership.reserve(UUID.randomUUID().toString(), call) ?: return false
            val scheduled = runCatching {
                ContextCompat.startForegroundService(context, Intent(context, TogetherActiveCallService::class.java)
                    .setAction("start").putExtra("owner", request.id).putExtra("cameraAllowed", cameraAllowed)
                    .putExtra("video", video).putExtra("muted", muted).putExtra("speaker", speaker))
            }.isSuccess
            if (!scheduled) {
                ownership.discard(request)
                return false
            }
            main.postDelayed({
                if (ownership.discard(request)) {
                    context.stopService(Intent(context, TogetherActiveCallService::class.java))
                    call.startupFailed("The calling service did not start.")
                }
            }, 5_000)
            return true
        }

        internal fun project(context: Context, call: TogetherCall, data: Intent): Boolean = ownership.active?.call === call && runCatching {
            context.startService(Intent(context, TogetherActiveCallService::class.java)
                .putExtra("owner", ownership.active?.id).putExtra("projection", data))
        }.isSuccess

        internal fun updateCamera(context: Context, call: TogetherCall) {
            if (ownership.active?.call === call) runCatching {
                context.startService(Intent(context, TogetherActiveCallService::class.java)
                    .putExtra("owner", ownership.active?.id).putExtra("cameraAllowed", true))
            }
        }

        internal fun projectionEnded(call: TogetherCall) {
            if (ownership.active?.call === call) runCatching { activeService?.promote(false, call) }
        }

        internal fun end(context: Context, call: TogetherCall) {
            if (ownership.release(call)) {
                activeService?.removeNotification()
                callInProgress.value = false
                context.stopService(Intent(context, TogetherActiveCallService::class.java))
            }
        }
    }
}
