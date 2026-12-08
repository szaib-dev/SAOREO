package com.codetic.saoreo

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.semantics.onClick
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun shareTogetherLink(context: Context, link: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
    context.startActivity(Intent.createChooser(send, title))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PairedTogetherActions(pairing: TogetherPairing, state: PairState, showHeader: Boolean = true, compactRows: Boolean = false) {
    val partner = state.partner ?: return
    var confirmUnpair by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun startAvailability() {
        pairing.setAvailabilityPreference(true)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startAvailability() else pairing.error("Allow notifications to receive calls when Together is closed.")
    }
    if (showHeader) {
    Text(partner, style = MaterialTheme.typography.headlineSmall)
    Text(when {
        !state.connected -> "Connecting to Together…"
        state.online -> "Available"
        else -> "Offline"
    }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    val updateAvailability: (Boolean) -> Unit = { enabled ->
        if (!enabled) pairing.setAvailabilityPreference(false)
        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) startAvailability()
        else notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (compactRows) TogetherSettingRow("Background calls and invites", R.drawable.ic_call,
        "Ring when Together is closed", emphasized = state.availableInBackground, trailing = {
            TogetherSettingToggle("Background calls and invites", state.availableInBackground, updateAvailability)
        })
    else Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Background calls and invites", style = MaterialTheme.typography.titleSmall)
            Text("Ring when Together is closed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = state.availableInBackground, onCheckedChange = updateAvailability,
            modifier = Modifier.semantics { contentDescription = "Background calls and invites" })
    }
    val notificationsManager = context.getSystemService(android.app.NotificationManager::class.java)
    if (state.availableInBackground && android.os.Build.VERSION.SDK_INT >= 34 && !notificationsManager.canUseFullScreenIntent()) {
        TextButton({
            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                android.net.Uri.parse("package:${context.packageName}")))
        }) { Text("Allow fullscreen incoming calls") }
    }
    if (compactRows) {
        Spacer(Modifier.height(5.dp))
        TogetherSettingRow("Unpair device", R.drawable.ic_together_unpair, destructive = true, action = { confirmUnpair = true })
    } else TextButton({ confirmUnpair = true }) { Text("Unpair device") }
    if (confirmUnpair) AlertDialog(onDismissRequest = { confirmUnpair = false }, title = { Text("Unpair $partner?") },
        text = { Text("You’ll need a new pairing link to call or watch together again.") },
        confirmButton = {
            TextButton({
                confirmUnpair = false
                scope.launch {
                    try { pairing.unpair(); pairing.setAvailabilityPreference(false) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { pairing.error(error.message ?: "Couldn’t unpair these devices.") }
                }
            }) { Text("Unpair", color = if (compactRows) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
        }, dismissButton = { TextButton({ confirmUnpair = false }) { Text("Cancel") } })
}

@Composable
internal fun TogetherPairDialogs(pairing: TogetherPairing, state: PairState, link: PairLink?, closeLink: () -> Unit,
    session: TogetherSession) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (link != null) {
        var inviter by remember(link) { mutableStateOf<String?>(null) }
        var error by remember(link) { mutableStateOf<String?>(null) }
        var accepting by remember(link) { mutableStateOf(false) }
        var name by rememberSaveable(link.code) { mutableStateOf(session.preferences.getString("name", "").orEmpty()) }
        LaunchedEffect(link) {
            try { inviter = pairing.preview(link) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "Couldn’t open this pairing link." }
        }
        AlertDialog(onDismissRequest = { if (!accepting) closeLink() }, title = { Text("Pair devices") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when {
                        error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        inviter == null -> CircularProgressIndicator(Modifier.size(24.dp))
                        else -> Text("${inviter.orEmpty()} wants to pair with you for calls and watch invites.")
                    }
                    if (inviter != null) OutlinedTextField(name, { name = it.take(32) }, singleLine = true,
                        label = { Text("Your name") }, enabled = !accepting)
                }
            }, confirmButton = {
                Button({
                    accepting = true
                    scope.launch {
                        try {
                            pairing.accept(link, name)
                            session.preferences.edit().putString("name", name.trim()).apply()
                            closeLink()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: "Couldn’t accept pairing." }
                        finally { accepting = false }
                    }
                }, enabled = inviter != null && name.isNotBlank() && !accepting) { Text("Accept pairing") }
            }, dismissButton = { TextButton(closeLink, enabled = !accepting) { Text("Cancel") } })
        return
    }

    val ring = state.ring?.takeIf { it.kind == PairKind.WATCH }
    var expired by remember(ring?.id) { mutableStateOf(false) }
    LaunchedEffect(ring?.id, ring?.until) {
        if (ring != null) {
            delay((ring.until - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            expired = true
        }
    }
    val incoming = ring?.takeIf { it.incoming && !expired && state.visible }
    DisposableEffect(incoming?.id) {
        incoming?.let { pairing.acknowledgeIncomingAlert(it.id) }
        val stop = incoming?.let { startForegroundRing(context, it) }
        onDispose { stop?.invoke() }
    }
    if (ring == null || expired) return
    val partner = state.partner ?: "Your partner"
    if (ring.incoming) {
        AlertDialog(onDismissRequest = { pairing.answer(ring.id, false) }, title = { Text(ring.kind.title) },
            text = { Text(if (ring.kind == PairKind.WATCH) "$partner invited you to watch together." else "$partner is calling you.") },
            confirmButton = { Button({ pairing.answer(ring.id, true) }) { Text("Accept") } },
            dismissButton = { TextButton({ pairing.answer(ring.id, false) }) { Text("Decline") } })
    } else {
        AlertDialog(onDismissRequest = { pairing.cancel(ring.id) }, title = { Text(if (ring.silent) "Calling $partner silently…" else if (ring.delivered) "Ringing $partner…" else "Calling $partner…") },
            text = { Text(ring.kind.title) }, confirmButton = { TextButton({ pairing.cancel(ring.id) }) { Text("Cancel request") } })
    }
}

@Composable
internal fun IncomingCallAlert(ring: PairRing, alertActive: () -> Unit) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(ring.id) {
        alertActive()
        val alert = !ring.silent && togetherCallPopupAllowed(context)
        activity?.setShowWhenLocked(alert)
        activity?.setTurnScreenOn(alert)
        val stop = startForegroundRing(context, ring) {
            activity?.setShowWhenLocked(false)
            activity?.setTurnScreenOn(false)
        }
        onDispose {
            stop()
            activity?.setShowWhenLocked(false)
            activity?.setTurnScreenOn(false)
        }
    }
}

private fun startForegroundRing(context: android.content.Context, ring: PairRing, onMuted: () -> Unit = {}): () -> Unit {
    if (ring.silent || ring.until <= SystemClock.elapsedRealtime()) return {}
    val vibrating = ring.kind != PairKind.WATCH && TogetherVibration.inVibrateMode(context)
    val stopAlert: () -> Unit = if (vibrating) {
        if (TogetherIncomingNotifications.vibratingNotificationPosted(context, ring.id)) return {}
        TogetherVibration.incoming(context) ?: return {}
    } else {
        if (!togetherCallAlertsAllowed(context)) return {}
        val ringtone = runCatching {
            RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            ?.apply {
                audioAttributes = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
                isLooping = true
                play()
            }
        }.getOrNull() ?: return {}
        ringtone::stop
    }
    val receiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(receiverContext: android.content.Context, intent: android.content.Intent) {
            val mayAlert = if (vibrating) TogetherVibration.allowed(receiverContext)
                else togetherCallAlertsAllowed(receiverContext)
            if (!mayAlert) stopAlert()
            if (!togetherCallPopupAllowed(receiverContext)) onMuted()
        }
    }
    val changes = android.content.IntentFilter().apply {
        addAction(android.app.NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        addAction(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION)
    }
    context.registerReceiver(receiver, changes, android.content.Context.RECEIVER_NOT_EXPORTED)
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    val timeout = Runnable { stopAlert(); onMuted() }
    handler.postDelayed(timeout, (ring.until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    return {
        handler.removeCallbacks(timeout)
        context.unregisterReceiver(receiver)
        stopAlert()
    }
}

@Composable
internal fun TogetherIncomingCall(ring: PairRing, partner: String, alertActive: () -> Unit = {}, message: (() -> Unit)? = null, photo: java.io.File? = null, photoRevision: Int = 0, answer: (Boolean) -> Boolean) {
    IncomingCallAlert(ring, alertActive)
    androidx.activity.compose.BackHandler { answer(false) }
    val callIcon = if (ring.kind == PairKind.VIDEO) R.drawable.ic_camera else R.drawable.ic_call
    if (ring.kind == PairKind.AUDIO) {
        PremiumCallBackground {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.weight(1f))
                PremiumCallAvatar(partner, photo, photoRevision, false)
                Text(partner, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(8.dp))
                Text("Audio call · Incoming", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Box(Modifier.fillMaxWidth().height(220.dp)) {
                    PremiumSwipeAnswer(callIcon, Modifier.align(Alignment.Center)) { answer(true) }
                    Box(Modifier.align(Alignment.BottomStart)) {
                        PremiumCallButton("Decline", R.drawable.ic_call_end, { answer(false) }, destructive = true)
                    }
                    if (message != null) Box(Modifier.align(Alignment.BottomEnd)) { PremiumCallButton("Message", R.drawable.ic_chat, message) }
                }
            }
        }
        return
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(42.dp))
            Icon(painterResource(callIcon), null, Modifier.size(25.dp))
            Spacer(Modifier.height(10.dp))
            Text("Incoming ${ring.kind.title.lowercase()}", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            PartnerAvatar(partner, 110, picture = photo, revision = photoRevision)
            Spacer(Modifier.height(18.dp))
            Text(partner, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.weight(2f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (message != null) InvitationAction("Message", R.drawable.ic_chat, MaterialTheme.colorScheme.surfaceContainerHighest,
                    MaterialTheme.colorScheme.onSurface, message)
                SlideToAnswer(callIcon) { answer(true) }
                InvitationAction("Decline", R.drawable.ic_call_end, Color(0xffe93641), Color.White) { answer(false) }
            }
        }
    }
}

@Composable
private fun InvitationAction(label: String, icon: Int, background: Color, foreground: Color, action: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledIconButton(onClick = action, modifier = Modifier.size(58.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = background, contentColor = foreground)) {
            Icon(painterResource(icon), label, Modifier.size(25.dp))
        }
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun TogetherOutgoingCall(kind: PairKind, partner: String, ringing: Boolean, silent: Boolean,
    call: TogetherCall, state: TogetherCallState, muted: Boolean, toggleMic: () -> Unit, speaker: Boolean,
    toggleSpeaker: () -> Unit, minimize: () -> Unit, cancel: () -> Unit,
    photo: java.io.File? = null, photoRevision: Int = 0) {
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val lifecycle by owner.lifecycle.currentStateFlow.collectAsState()
    val cameraAvailable = kind == PairKind.VIDEO && lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED
    var cameraGranted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val requestCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraGranted = it }
    LaunchedEffect(kind) { if (kind == PairKind.VIDEO && !cameraGranted) requestCamera.launch(Manifest.permission.CAMERA) }
    DisposableEffect(call, cameraAvailable, cameraGranted) {
        if (cameraAvailable && cameraGranted) call.previewBeforeCall(true)
        onDispose { if (cameraAvailable && cameraGranted) call.previewBeforeCall(false) }
    }
    androidx.activity.compose.BackHandler { minimize() }
    if (kind == PairKind.AUDIO) {
        PremiumCallBackground {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(minimize, Modifier.align(Alignment.Start)) {
                    Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, "Back to chat",
                        tint = MaterialTheme.colorScheme.onBackground)
                }
                Spacer(Modifier.weight(1f))
                PremiumCallAvatar(partner, photo, photoRevision, true)
                Text(if (ringing) "Ringing…" else "Calling…", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(partner, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineMedium)
                if (silent) Text("Silent call", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(2f))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                    PremiumCallButton(if (muted) "Unmute" else "Mute", if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic, toggleMic, selected = muted)
                    PremiumCallButton("Cancel", R.drawable.ic_call_end, cancel, destructive = true, size = 76)
                    PremiumCallButton("Speaker", R.drawable.ic_speaker, toggleSpeaker, selected = speaker)
                }
                Spacer(Modifier.height(18.dp))
            }
        }
        return
    }
    val icon = if (kind == PairKind.VIDEO) R.drawable.ic_camera else R.drawable.ic_call
    val colors = MaterialTheme.colorScheme
    val overCamera = cameraAvailable && state.camera && state.localVideo != null
    val text = if (overCamera) Color.White else colors.onBackground
    Surface(Modifier.fillMaxSize(), color = colors.background, contentColor = text) {
        Box(Modifier.fillMaxSize()) {
            if (overCamera) {
                CameraTile("Your camera", state.localVideo, true, call,
                    mirror = true, modifier = Modifier.fillMaxSize(), fill = true, overlay = false, rounded = false, showLabel = false)
                Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .78f), .48f to Color.Transparent, 1f to Color.Black.copy(alpha = .76f))))
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(minimize, Modifier.align(Alignment.Start)) {
                    Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, "Back to chat")
                }
                Icon(painterResource(icon), null, Modifier.size(27.dp))
                Spacer(Modifier.height(9.dp))
                Text(if (ringing) "Ringing $partner…" else "Calling $partner…", style = MaterialTheme.typography.titleLarge)
                Text(if (silent) "${kind.title} · silent" else kind.title,
                    color = if (overCamera) Color(0xffe2e4ea) else colors.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                if (!overCamera) PartnerAvatar(partner, 110, picture = photo, revision = photoRevision)
                Spacer(Modifier.weight(2f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    val neutral = colors.surfaceContainerHighest
                    if (kind == PairKind.VIDEO) InvitationAction("Switch camera", R.drawable.ic_camera_flip, neutral, colors.onSurface, call::flip)
                    else InvitationAction(if (speaker) "Speaker on" else "Speaker", R.drawable.ic_speaker, neutral, colors.onSurface, toggleSpeaker)
                    InvitationAction(if (muted) "Unmute" else "Mute", if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic,
                        if (muted) colors.primaryContainer else neutral, if (muted) colors.primary else colors.onSurface, toggleMic)
                    InvitationAction("Cancel", R.drawable.ic_call_end, Color(0xffc92f40), Color.White, cancel)
                }
            }
        }
    }
}

@Composable
private fun SlideToAnswer(icon: Int, answer: () -> Unit) {
    val latestAnswer by rememberUpdatedState(answer)
    var drag by remember { mutableFloatStateOf(0f) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(Modifier.size(56.dp).pointerInput(Unit) {
            val threshold = 44.dp.toPx()
            detectVerticalDragGestures(onDragCancel = { drag = 0f }, onDragEnd = {
                val accepted = drag <= -threshold
                drag = 0f
                if (accepted) latestAnswer()
            }) { change, amount -> change.consume(); drag = (drag + amount).coerceIn(-90.dp.toPx(), 0f) }
        }.semantics { onClick(label = "Answer call") { latestAnswer(); true } },
            color = MaterialTheme.colorScheme.primary, shape = androidx.compose.foundation.shape.CircleShape) {
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(0, (drag * .25f).toInt()) },
                contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Text("Swipe up to answer", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.labelSmall)
    }
}

