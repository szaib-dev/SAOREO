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

internal const val EXTRA_PAIR_ANSWER = "com.codetic.saoreo.PAIR_ANSWER"
internal const val EXTRA_SHOW_RING = "com.codetic.saoreo.SHOW_RING"

internal fun togetherCallAlertsAllowed(context: Context): Boolean =
    context.getSystemService(NotificationManager::class.java).currentInterruptionFilter ==
        NotificationManager.INTERRUPTION_FILTER_ALL &&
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
        TogetherIncomingNotifications.clear(context, id)
        TogetherMessagingService.scheduleWake(context, id, decline = true)
    }
}

internal object TogetherIncomingNotifications {
    private data class Presentation(val id: String, val kind: PairKind, val name: String,
        val quiet: Boolean, val accent: Int)
    private var displayed: Presentation? = null

    fun clear(context: Context, expectedId: String? = null) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (expectedId != null && !isPosted(manager, expectedId)) return
        manager.cancel(RING_ID)
        displayed = null
    }

    fun show(context: Context, pairing: TogetherPairing, ring: PairRing, partner: String, allowFullscreen: Boolean = true): Boolean {
        if (!ring.incoming || ring.until <= SystemClock.elapsedRealtime() ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled()) return false
        notifications.createNotificationChannel(NotificationChannel(SILENT_RING, "Silent Together calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        })
        notifications.createNotificationChannel(NotificationChannel(RING, "Together calls and invites", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
            enableVibration(true)
        })
        // Let SystemUI apply DND and priority exceptions to the regular ringtone channel.
        val quiet = ring.silent || pairing.state.value.visible ||
            context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT
        val channel = if (quiet) SILENT_RING else RING
        if (notifications.getNotificationChannel(channel).importance == NotificationManager.IMPORTANCE_NONE) return false
        val accent = pairing.appearance.theme.value.accent
        val presentation = Presentation(ring.id, ring.kind, partner, quiet, accent)
        val alreadyPosted = isPosted(notifications, ring.id)
        if (displayed == presentation && alreadyPosted) return true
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
        val builder = Notification.Builder(context, channel)
            .addExtras(android.os.Bundle().apply { putString(RING_KEY, ring.id) })
            .setSmallIcon(incomingCallIcon(ring.kind))
            .setPublicVersion(Notification.Builder(context, channel)
                .setSmallIcon(incomingCallIcon(ring.kind)).setContentTitle("SAOREO")
                .setContentText(if (ring.kind == PairKind.WATCH) "Together invitation" else "Incoming ${ring.kind.title.lowercase()}")
                .build())
            .setColor(accent)
            .setOnlyAlertOnce(alreadyPosted || displayed?.id == ring.id)
            .setContentTitle(if (ring.kind == PairKind.WATCH) ring.kind.title else partner)
            .setContentText(if (ring.kind == PairKind.WATCH) partner else "Incoming ${ring.kind.title.lowercase()}")
            .setCategory(if (ring.kind == PairKind.WATCH) Notification.CATEGORY_EVENT else Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(openTogether(5, showRing = ring.kind != PairKind.WATCH))
            .setTimeoutAfter((ring.until - SystemClock.elapsedRealtime()).coerceAtLeast(1))
        if (quiet) builder.setGroup(SILENT_RING).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
            .setSound(null).setVibrate(null)
        if (ring.kind == PairKind.WATCH) {
            builder.addAction(Notification.Action.Builder(null, "Decline", decline).build())
                .addAction(Notification.Action.Builder(null, "Accept", answer).build())
        } else {
            builder.setStyle(Notification.CallStyle.forIncomingCall(PairedChatNotifications.partner(context, partner), decline, answer)
                .setIsVideo(ring.kind == PairKind.VIDEO).setAnswerButtonColorHint(accent)
                .setDeclineButtonColorHint(0xffff4f51.toInt()))
            if (allowFullscreen && !quiet && !alreadyPosted && togetherCallAlertsAllowed(context) &&
                notifications.getNotificationChannel(channel).importance >= NotificationManager.IMPORTANCE_HIGH &&
                (Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent())) {
                builder.setFullScreenIntent(openTogether(6, showRing = true), true)
            }
        }
        return try {
            notifications.notify(RING_ID, builder.build())
            val posted = isPosted(notifications, ring.id)
            if (posted) displayed = presentation
            posted
        } catch (_: SecurityException) { false }
    }

    private fun isPosted(manager: NotificationManager, id: String) = manager.activeNotifications.any {
        it.id == RING_ID && it.notification.extras.getString(RING_KEY) == id
    }

    private const val RING_KEY = "saoreo.ring-id"
    private const val RING = "together-incoming"
    private const val SILENT_RING = "together-incoming-silent-v2"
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
