package com.codetic.saoreo

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal const val EXTRA_PAIR_ANSWER = "com.codetic.saoreo.PAIR_ANSWER"
internal const val EXTRA_SHOW_RING = "com.codetic.saoreo.SHOW_RING"

internal fun togetherCallPopupAllowed(context: Context): Boolean =
    context.getSystemService(NotificationManager::class.java).currentInterruptionFilter ==
        NotificationManager.INTERRUPTION_FILTER_ALL

internal fun togetherCallAlertsAllowed(context: Context): Boolean =
    togetherCallPopupAllowed(context) &&
        context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_NORMAL

class TogetherBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        TogetherMessagingService.resumePairing(context)
    }
}

class TogetherRingActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.codetic.saoreo.DECLINE_RING") return
        val id = intent.getStringExtra("id")?.takeIf { it.matches(Regex("[a-f0-9]{16}")) } ?: return
        val app = context.applicationContext as SaoreoApp
        app.pairing.declineIncomingNotification(id)
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                app.pairing.respondRing(id, false)
            } catch (failure: IOException) {
                if (failure !is PairDeliveryHttpError || failure.retryable)
                    TogetherMessagingService.scheduleWake(app, id, decline = true)
            } finally {
                pending.finish()
            }
        }
    }
}

internal object TogetherIncomingNotifications {
    private data class Presentation(val id: String, val kind: PairKind, val name: String,
        val quiet: Boolean, val accent: Int)
    private var displayed: Presentation? = null

    fun clear(context: Context, expectedId: String? = null) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (expectedId != null) {
            val submittedId = displayed?.id
            if (submittedId != null && submittedId != expectedId) return
            if (submittedId == null && !isPosted(manager, expectedId)) return
        }
        manager.cancel(RING_ID)
        displayed = null
    }

    fun show(context: Context, pairing: TogetherPairing, ring: PairRing, partner: String, allowFullscreen: Boolean = true): Boolean {
        if (!ring.incoming || ring.until <= SystemClock.elapsedRealtime() ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Log.i("TogetherDelivery", "event=notification_skipped call_id=${ring.id} reason=expired_or_permission")
            return false
        }
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) {
            Log.i("TogetherDelivery", "event=notification_skipped call_id=${ring.id} reason=app_blocked")
            return false
        }
        notifications.createNotificationChannel(NotificationChannel(SILENT_RING, "Silent Together calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        })
        notifications.createNotificationChannel(NotificationChannel(RING_CHANNEL, "Together calls and invites", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
            enableVibration(true)
        })
        val watch = ring.kind == PairKind.WATCH
        val quiet = ring.silent || pairing.state.value.visible || (!watch && !togetherCallPopupAllowed(context))
        val ringerMode = context.getSystemService(AudioManager::class.java).ringerMode
        val channel = when {
            quiet || (watch && ringerMode == AudioManager.RINGER_MODE_SILENT) -> SILENT_RING
            !watch && ringerMode == AudioManager.RINGER_MODE_SILENT -> MUTED_CALL
            !watch && ringerMode == AudioManager.RINGER_MODE_VIBRATE -> VIBRATING_CALL
            else -> RING_CHANNEL
        }
        if (channel == MUTED_CALL || channel == VIBRATING_CALL) {
            val name = if (channel == MUTED_CALL) "Together calls in Silent mode" else "Together calls in Vibrate mode"
            notifications.createNotificationChannel(NotificationChannel(channel, name, NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                if (channel == VIBRATING_CALL) vibrationPattern = TogetherVibration.incomingPattern
                enableVibration(channel == VIBRATING_CALL)
            })
        }
        if (notifications.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE) {
            Log.i("TogetherDelivery", "event=notification_skipped call_id=${ring.id} reason=channel_blocked")
            return false
        }
        val accent = pairing.appearance.theme.value.accent
        val presentation = Presentation(ring.id, ring.kind, partner, quiet, accent)
        val alreadyPosted = isPosted(notifications, ring.id)
        if (displayed == presentation && alreadyPosted) return true
        // A process restart can leave the existing notification and its answer grant intact.
        if (displayed == null && alreadyPosted) return true
        val decline = PendingIntent.getBroadcast(context, 3, Intent(context, TogetherRingActionReceiver::class.java)
            .setAction("com.codetic.saoreo.DECLINE_RING").setData(Uri.fromParts("saoreo-ring", ring.id, null))
            .putExtra("id", ring.id), pendingFlags)
        fun openTogether(request: Int, answer: String? = null, showRing: Boolean = false) =
            PendingIntent.getActivity(context, request, Intent(context, TogetherActivity::class.java)
                .setData(Uri.fromParts("saoreo-ring", ring.id, null))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PAIR_ANSWER, answer)
                .putExtra("pairAnswerNonce", answer?.let(pairing::notificationAnswerToken))
                .putExtra(EXTRA_SHOW_RING, showRing), pendingFlags)
        val answer = openTogether(4, ring.id)
        val fullScreen = !watch && allowFullscreen && !quiet && !alreadyPosted && togetherCallPopupAllowed(context) &&
            notifications.getNotificationChannel(channel).importance >= NotificationManager.IMPORTANCE_HIGH &&
            (Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent())
        fun buildNotification(useFullScreen: Boolean): Notification {
            val builder = Notification.Builder(context, channel)
            .addExtras(android.os.Bundle().apply {
                putString(RING_KEY, ring.id)
                putBoolean(RING_QUIET_KEY, quiet)
            })
            .setSmallIcon(incomingCallIcon(ring.kind))
            .setPublicVersion(Notification.Builder(context, channel)
                .setSmallIcon(incomingCallIcon(ring.kind)).setContentTitle("SAOREO")
                .setContentText(if (watch) "Together invitation" else "Incoming ${ring.kind.title.lowercase()}")
                .build())
            .setColor(accent)
            .setOnlyAlertOnce(alreadyPosted || displayed?.id == ring.id)
            .setContentTitle(if (watch) ring.kind.title else partner)
            .setContentText(if (watch) partner else "Incoming ${ring.kind.title.lowercase()}")
            .setCategory(if (watch) Notification.CATEGORY_EVENT else Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(!watch)
            .setContentIntent(openTogether(5, showRing = !watch))
            .setTimeoutAfter((ring.until - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            if (quiet) builder.setGroup(SILENT_RING).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
                .setSound(null).setVibrate(null)
            if (useFullScreen) {
                builder.setStyle(Notification.CallStyle.forIncomingCall(PairedChatNotifications.partner(context, partner), decline, answer)
                    .setIsVideo(ring.kind == PairKind.VIDEO).setAnswerButtonColorHint(accent)
                    .setDeclineButtonColorHint(0xffff4f51.toInt()))
                    .setFullScreenIntent(openTogether(6, showRing = true), true)
            } else {
                // Android rejects CallStyle without a full-screen intent, a foreground
                // service, or a user-initiated job. Keep both actions on the call channel.
                builder.addAction(Notification.Action.Builder(null, "Decline", decline).build())
                    .addAction(Notification.Action.Builder(null, if (watch) "Accept" else "Answer", answer).build())
            }
            return builder.build().also { notification ->
                if (!quiet && !watch)
                    notification.flags = notification.flags or Notification.FLAG_INSISTENT
            }
        }
        fun submit(useFullScreen: Boolean) {
            val notification = buildNotification(useFullScreen)
            notifications.notify(RING_ID, notification)
        }
        return try {
            val usedFullScreen = try {
                submit(fullScreen)
                fullScreen
            } catch (failure: IllegalArgumentException) {
                if (!fullScreen) throw failure
                // Android may change full-screen access between the check and notify.
                submit(false)
                false
            }
            displayed = presentation
            Log.i("TogetherDelivery", "event=notification_submitted call_id=${ring.id} full_screen_requested=$usedFullScreen")
            true
        } catch (failure: RuntimeException) {
            Log.w("TogetherDelivery", "event=notification_failed call_id=${ring.id} reason=${failure.javaClass.simpleName}")
            false
        }
    }

    fun permitsLockScreen(context: Context, id: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.activeNotifications.any {
            it.id == RING_ID && it.notification.extras.getString(RING_KEY) == id &&
                !it.notification.extras.getBoolean(RING_QUIET_KEY, true)
        }
    }

    fun isPosted(context: Context, id: String) =
        isPosted(context.getSystemService(NotificationManager::class.java), id)

    fun vibratingNotificationPosted(context: Context, id: String): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any {
            it.id == RING_ID && it.notification.channelId == VIBRATING_CALL &&
                it.notification.extras.getString(RING_KEY) == id
        }

    private fun isPosted(manager: NotificationManager, id: String) = manager.activeNotifications.any {
        it.id == RING_ID && it.notification.extras.getString(RING_KEY) == id
    }

    private const val RING_KEY = "saoreo.ring-id"
    private const val RING_QUIET_KEY = "saoreo.ring-quiet"
    const val RING_CHANNEL = "together-incoming"
    private const val SILENT_RING = "together-incoming-silent-v2"
    private const val MUTED_CALL = "together-incoming-muted"
    private const val VIBRATING_CALL = "together-incoming-vibrating"
    private const val RING_ID = 83
    private const val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
}

internal fun incomingCallIcon(kind: PairKind): Int = when (kind) {
    PairKind.AUDIO -> R.drawable.ic_notification_call_received
    PairKind.VIDEO -> R.drawable.ic_notification_call_video
    PairKind.WATCH -> R.drawable.ic_together_notification
}

internal fun missedCallIcon(kind: PairKind): Int =
    if (kind == PairKind.VIDEO) R.drawable.ic_notification_call_video_missed else R.drawable.ic_notification_call_missed

internal fun ongoingCallIcon(video: Boolean): Int =
    if (video) R.drawable.ic_notification_call_video else R.drawable.ic_call_ongoing_notification
