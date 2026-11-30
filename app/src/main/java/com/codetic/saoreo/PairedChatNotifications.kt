package com.codetic.saoreo

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.Person as CompatPerson
import androidx.core.app.RemoteInput
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal const val EXTRA_OPEN_PAIRED_CHAT = "openPairedChat"

private const val LEGACY_MESSAGE_CHANNEL = "paired-chat-v1"
private const val MESSAGE_CHANNEL = "paired-chat-heads-up"
private const val NOTIFICATION_SIGNATURE = "together.notification.signature"
private const val NOTIFICATION_THROUGH = "together.notification.through"
private const val REPLY = "com.codetic.saoreo.chat.REPLY"
private const val READ = "com.codetic.saoreo.chat.READ"
private const val DISMISS = "com.codetic.saoreo.chat.DISMISS"
private const val REPLY_TEXT = "reply"
private const val MESSAGE_NOTIFICATION = 71
internal const val TOGETHER_NOTIFY_LIME = 0xffc9ee65.toInt()

internal object PairedChatNotifications {
    private fun prefs(context: Context) = context.getSharedPreferences("chat-notifications", Context.MODE_PRIVATE)
    fun muted(context: Context, conversation: String) = prefs(context).getBoolean(conversation, false)
    fun mute(context: Context, conversation: String, value: Boolean) {
        prefs(context).edit().putBoolean(conversation, value).apply()
    }

    fun partner(context: Context, name: String, peer: String? = null): Person {
        val person = Person.Builder().setName(name).setImportant(true)
        if (peer != null) person.setKey(peer)
        val accent = (context.applicationContext as? SaoreoApp)?.pairing?.appearance?.theme?.value?.accent
            ?: TOGETHER_NOTIFY_LIME
        person.setIcon(android.graphics.drawable.Icon.createWithBitmap(avatar(context, name, accent)))
        return person.build()
    }

    private fun partnerPhoto(context: Context): android.graphics.Bitmap? {
        val app = context.applicationContext as? SaoreoApp ?: return null
        val photo = app.pairing.appearance.partnerPhoto(app.pairing.conversationId)
        return photo?.takeIf { it.isFile }?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
    }

    private fun avatar(context: Context, name: String, accent: Int): android.graphics.Bitmap {
        partnerPhoto(context)?.let { bitmap ->
            val edge = maxOf(bitmap.width, bitmap.height)
            if (edge <= 96) return bitmap
            return android.graphics.Bitmap.createScaledBitmap(bitmap,
                (bitmap.width * 96 / edge).coerceAtLeast(1), (bitmap.height * 96 / edge).coerceAtLeast(1), true)
        }
        val initial = name.codePoints().findFirst().orElse('T'.code)
        return android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888).also {
            val canvas = android.graphics.Canvas(it)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = accent
            }
            canvas.drawCircle(48f, 48f, 46f, paint)
            paint.color = 0xff141a0a.toInt()
            paint.textSize = 42f
            paint.textAlign = android.graphics.Paint.Align.CENTER
            canvas.drawText(String(Character.toChars(Character.toUpperCase(initial))), 48f,
                48f - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    fun previews(context: Context) = prefs(context).getBoolean("showPreviews", true)

    fun setPreviews(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("showPreviews", enabled).apply()
    }

    private fun togetherLocked(context: Context) =
        context.getSharedPreferences("together-lock", Context.MODE_PRIVATE).getBoolean("enabled", false)

    fun actionsAllowed(context: Context) = !togetherLocked(context) &&
        !context.getSystemService(KeyguardManager::class.java).isDeviceLocked

    fun dismissed(context: Context, conversation: String) = prefs(context).getLong("dismissed:$conversation", 0L)
    fun announced(context: Context, conversation: String): Long {
        val manager = context.getSystemService(NotificationManager::class.java)
        val active = manager.activeNotifications.firstOrNull { it.tag == conversation && it.id == MESSAGE_NOTIFICATION }
        return maxOf(prefs(context).getLong("announced:$conversation", 0L),
            active?.notification?.extras?.getLong(NOTIFICATION_THROUGH) ?: 0L)
    }

    fun dismiss(context: Context, conversation: String, through: Long) {
        if (through > dismissed(context, conversation)) {
            prefs(context).edit().putLong("dismissed:$conversation", through).apply()
        }
    }

    private fun rememberAnnounced(context: Context, conversation: String, through: Long) {
        val preferences = prefs(context)
        if (through > preferences.getLong("announced:$conversation", 0L)) {
            preferences.edit().putLong("announced:$conversation", through).apply()
        }
    }

    private fun channel(context: Context, manager: NotificationManager): String {
        val preferences = prefs(context)
        preferences.getString("messageChannel", null)?.let { selected ->
            if (manager.getNotificationChannel(selected) != null) return selected
        }
        val legacy = manager.getNotificationChannel(LEGACY_MESSAGE_CHANNEL)
        val defaults = NotificationChannel(LEGACY_MESSAGE_CHANNEL, "Together messages", NotificationManager.IMPORTANCE_DEFAULT)
        val customized = legacy != null && (legacy.hasUserSetImportance() || legacy.hasUserSetSound() ||
            legacy.importance != defaults.importance || legacy.shouldVibrate() != defaults.shouldVibrate() ||
            legacy.shouldShowLights() != defaults.shouldShowLights() || legacy.canBypassDnd() ||
            legacy.canShowBadge() != defaults.canShowBadge() || legacy.lockscreenVisibility != defaults.lockscreenVisibility ||
            legacy.sound != defaults.sound)
        val selected = if (customized && manager.getNotificationChannel(MESSAGE_CHANNEL) == null) LEGACY_MESSAGE_CHANNEL
            else MESSAGE_CHANNEL
        if (selected == MESSAGE_CHANNEL) manager.createNotificationChannel(
            NotificationChannel(selected, "Together messages", NotificationManager.IMPORTANCE_HIGH),
        )
        preferences.edit().putString("messageChannel", selected).apply()
        return selected
    }

    fun show(context: Context, peer: ChatPeer, name: String, accent: Int, snapshot: ChatNotificationSnapshot, quiet: Boolean = false) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val muted = muted(context, peer.conversation)
        if (muted) rememberAnnounced(context, peer.conversation, snapshot.through)
        if (snapshot.lines.isEmpty() || muted || !manager.areNotificationsEnabled() ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            clear(context, peer.conversation)
            return
        }
        val channel = channel(context, manager)
        val selected = manager.getNotificationChannel(channel) ?: return
        if (selected.importance == NotificationManager.IMPORTANCE_NONE) return
        val locked = togetherLocked(context)
        val showPreviews = !locked && previews(context)
        val signature = listOf(name, accent, snapshot.after, snapshot.through, snapshot.unreadCount, locked, quiet,
            if (showPreviews) snapshot.lines else null).hashCode()
        val active = manager.activeNotifications
        if (active.any {
                it.tag == peer.conversation && it.id == MESSAGE_NOTIFICATION &&
                    it.notification.extras.getInt(NOTIFICATION_SIGNATURE) == signature
            }) return
        val alert = !quiet && snapshot.alert && active.none { it.id == MESSAGE_NOTIFICATION && it.tag == null }

        val open = PendingIntent.getActivity(context, MESSAGE_NOTIFICATION, Intent(context, TogetherActivity::class.java)
            .setData(Uri.Builder().scheme("saoreo").authority("notification").appendPath(peer.conversation).build())
            .putExtra(EXTRA_OPEN_PAIRED_CHAT, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        fun action(operation: String, mutable: Boolean = false): PendingIntent {
            val data = Uri.Builder().scheme("saoreo").authority("notification-action").appendPath(peer.conversation)
                .appendPath(snapshot.after.toString()).appendPath(snapshot.through.toString()).build()
            val intent = Intent(context, PairedChatActionReceiver::class.java).setAction(operation).setData(data)
            return PendingIntent.getBroadcast(context, 0, intent,
                if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        }

        val generic = if (snapshot.unreadCount == 1) "New message" else "${snapshot.unreadCount} unread messages"
        val latestTime = snapshot.lines.last().time
        val publicVersion = Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_together_notification)
            .setContentTitle("Together").setContentText("New message")
            .setWhen(latestTime).setShowWhen(true).setContentIntent(open).build()
        val builder = NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_together_notification)
            .setColor(accent).setCategory(Notification.CATEGORY_MESSAGE)
            .setSubText(if (snapshot.unreadCount > 1) "Together · ${snapshot.unreadCount} unread" else "Together")
            .setWhen(latestTime).setShowWhen(true).setNumber(snapshot.unreadCount)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
            .setContentIntent(open).setDeleteIntent(action(DISMISS))
            .setOnlyAlertOnce(!alert).setSilent(!alert).setAllowSystemGeneratedContextualActions(false)
            .addExtras(android.os.Bundle().apply {
                putInt(NOTIFICATION_SIGNATURE, signature)
                putLong(NOTIFICATION_THROUGH, snapshot.through)
            })

        if (showPreviews) {
            val style = NotificationCompat.MessagingStyle(CompatPerson.Builder().setName("You").build())
                .setGroupConversation(false)
            val sender = CompatPerson.Builder().setName(name).setKey(peer.partner).setImportant(true)
                .setIcon(IconCompat.createWithBitmap(avatar(context, name, accent))).build()
            for (line in snapshot.lines) style.addMessage(line.text, line.time, sender)
            builder.setStyle(style)
            val reply = NotificationCompat.Action.Builder(R.drawable.ic_notification_reply, "Reply", action(REPLY, mutable = true))
                .setAuthenticationRequired(true).setAllowGeneratedReplies(false)
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                .addRemoteInput(RemoteInput.Builder(REPLY_TEXT).setLabel("Reply").build()).build()
            builder.addAction(reply)
        } else {
            builder.setContentTitle("Together").setContentText(generic)
        }
        if (!locked) builder.addAction(NotificationCompat.Action.Builder(R.drawable.ic_chat_ticks, "Mark as read", action(READ))
            .setAuthenticationRequired(true)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).build())
        builder.addAction(NotificationCompat.Action.Builder(R.drawable.ic_notification_dismiss, "Dismiss", action(DISMISS)).build())
        manager.cancel(MESSAGE_NOTIFICATION) // Remove the untagged notification left by the previous version.
        try {
            manager.notify(peer.conversation, MESSAGE_NOTIFICATION, builder.build())
            android.util.Log.i("TogetherDelivery", "Chat notification posted")
        } catch (_: SecurityException) {
            return // The user can revoke notification permission while this snapshot is built.
        }
        rememberAnnounced(context, peer.conversation, snapshot.through)
    }

    fun clear(context: Context) {
        val conversation = (context.applicationContext as SaoreoApp).pairing.conversationId ?: return
        clear(context, conversation)
    }

    fun clear(context: Context, conversation: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(MESSAGE_NOTIFICATION)
        manager.cancel(conversation, MESSAGE_NOTIFICATION)
    }

    fun missed(context: Context, call: PairedCallEntry, name: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ||
            !manager.areNotificationsEnabled()) return false
        val legacy = prefs(context).getString("missedIds", "").orEmpty().split(',')
        if (call.id in legacy) return true
        val channel = "together-missed-v1"
        manager.createNotificationChannel(NotificationChannel(channel, "Missed Together calls", NotificationManager.IMPORTANCE_DEFAULT))
        val selected = manager.getNotificationChannel(channel) ?: return false
        if (selected.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(context, 76, Intent(context, TogetherActivity::class.java)
            .putExtra("openCallHistory", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val originalTime = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(call.time))
        val accent = (context.applicationContext as SaoreoApp).pairing.appearance.theme.value.accent
        manager.notify(call.id, 76, Notification.Builder(context, channel).setSmallIcon(missedCallIcon(call.kind))
            .setPublicVersion(Notification.Builder(context, channel).setSmallIcon(missedCallIcon(call.kind))
                .setContentTitle("SAOREO").setContentText("Missed ${call.kind.title.lowercase()}").build())
            .setColor(accent).setCategory(Notification.CATEGORY_MISSED_CALL)
            .setContentTitle("Missed ${call.kind.title.lowercase()}").setContentText("$name · $originalTime")
            .setWhen(call.time).setShowWhen(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build())
        return true
    }
}

class PairedChatActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val operation = intent.action
        if (operation != REPLY && operation != READ && operation != DISMISS) return
        val data = intent.data ?: return
        val segments = data.pathSegments
        if (data.scheme != "saoreo" || data.authority != "notification-action" || segments.size != 3) return
        val (conversation, afterValue, throughValue) = segments
        val after = afterValue.toLongOrNull() ?: return
        val through = throughValue.toLongOrNull() ?: return
        val app = context.applicationContext as SaoreoApp
        if (app.pairing.conversationId != conversation || after < 0 || through <= after) return
        if (operation == DISMISS) PairedChatNotifications.dismiss(context, conversation, through)
        val text = if (operation == REPLY) RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(REPLY_TEXT)?.toString()?.trim()?.take(2000)
            ?.dropLastWhile { it.isHighSurrogate() } else null
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                if (operation == DISMISS) app.pairing.updateChatNotification()
                else if (PairedChatNotifications.actionsAllowed(context) &&
                    (operation != REPLY || PairedChatNotifications.previews(context) && !text.isNullOrBlank())) {
                    app.pairing.handleNotificationAction(conversation, after, through, text)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the notification available when the action could not be committed.
            } finally {
                pending.finish()
            }
        }
    }
}
