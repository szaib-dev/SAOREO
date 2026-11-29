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
import java.util.UUID
import androidx.core.content.ContextCompat

/** Keeps the accepted call eligible to capture audio when another Android activity is visible. */
class TogetherActiveCallService : Service() {
    private var cameraAllowed = false
    private var notificationOwner: String? = null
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
            try {
                promote(false)
                request.call.start(intent.getBooleanExtra("video", false),
                    !intent.getBooleanExtra("muted", false), intent.getBooleanExtra("speaker", false))
                check(request.call.state.value.active)
                check(ownership.promote(request))
                activeService = this
                callInProgress.value = true
            } catch (_: RuntimeException) {
                ownership.discard(request)
                notificationOwner = null
                request.call.startupFailed("Couldn’t start the calling service. Open Together and try again.")
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }

        val claim = ownership.active ?: return START_NOT_STICKY
        if (intent.getStringExtra("owner") != claim.id) return START_NOT_STICKY
        val call = claim.call
        if (intent.action == "hangup") {
            call.hangUp()
            return START_NOT_STICKY
        }
        val projection = intent.getParcelableExtra("projection", Intent::class.java)
        cameraAllowed = cameraAllowed || intent.getBooleanExtra("cameraAllowed", false)
        try {
            promote(projection != null || call.state.value.sharing)
            if (projection != null) call.shareScreen(projection)
        } catch (_: RuntimeException) {
            if (projection != null) call.reportError("Couldn’t start screen sharing. Open the call and try again.")
            else call.reportError("Couldn’t enable the camera. Open Together and try again.")
        }
        return START_NOT_STICKY
    }

    private fun promote(sharing: Boolean) {
        val channel = "together-active-call"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Active Together calls", NotificationManager.IMPORTANCE_LOW)
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, TogetherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val session = notificationOwner ?: return
        val hangup = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction("hangup")
            .setData(android.net.Uri.fromParts("saoreo-call", session, null)).putExtra("owner", session), flags)
        val pairing = (application as SaoreoApp).pairing
        val notice = Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_call_ongoing_notification)
            .setContentTitle(if (sharing) "Sharing your screen" else "Together call in progress")
            .setColor(pairing.appearance.theme.value.accent)
            .setContentIntent(open).setOngoing(true).setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setStyle(Notification.CallStyle.forOngoingCall(
                PairedChatNotifications.partner(this, pairing.state.value.partner ?: "Together call"),
                hangup).setDeclineButtonColorHint(0xffff4f51.toInt()))
            .build()
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            (if (cameraAllowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0) or
            (if (sharing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
        startForeground(84, notice, types)
    }

    override fun onDestroy() {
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
        private val callInProgress = kotlinx.coroutines.flow.MutableStateFlow(false)
        internal val inCall: kotlinx.coroutines.flow.StateFlow<Boolean> = callInProgress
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
            if (ownership.active?.call === call) runCatching { activeService?.promote(false) }
        }

        internal fun end(context: Context, call: TogetherCall) {
            if (ownership.release(call)) {
                callInProgress.value = false
                context.stopService(Intent(context, TogetherActiveCallService::class.java))
            }
        }
    }
}
