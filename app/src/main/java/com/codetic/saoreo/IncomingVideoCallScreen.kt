package com.codetic.saoreo

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File

internal const val INCOMING_VIDEO_ENABLED = "enabled"

internal fun incomingVideoPreferences(context: Context) =
    context.getSharedPreferences("together-incoming-video-preview", Context.MODE_PRIVATE)

@Composable
internal fun IncomingVideoPreviewAccess(id: String?, call: TogetherCall): Boolean {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var allowed by remember(id) { mutableStateOf(false) }
    DisposableEffect(id, context, lifecycle, call) {
        if (id == null) {
            onDispose { }
        } else {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            val power = context.getSystemService(PowerManager::class.java)
            fun refresh() {
                allowed = canPreviewIncomingVideo(
                    enabled = incomingVideoPreferences(context).getBoolean(INCOMING_VIDEO_ENABLED, false),
                    resumed = lifecycle.currentState == Lifecycle.State.RESUMED,
                    unlocked = keyguard != null && !keyguard.isKeyguardLocked && !keyguard.isDeviceLocked,
                    interactive = power?.isInteractive == true,
                    cameraPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED,
                )
                if (!allowed) call.updateIncomingPreview(null)
            }
            fun suspendPreview() {
                allowed = false
                call.updateIncomingPreview(null)
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> refresh()
                    Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> suspendPreview()
                    else -> Unit
                }
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) suspendPreview() else refresh()
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            lifecycle.addObserver(observer)
            refresh()
            onDispose {
                lifecycle.removeObserver(observer)
                context.unregisterReceiver(receiver)
                suspendPreview()
            }
        }
    }
    LaunchedEffect(id, allowed, call) {
        if (id != null && allowed) {
            // Let Android draw the incoming controls before initializing the camera.
            withFrameNanos { }
            withFrameNanos { }
            if (allowed) call.updateIncomingPreview(id)
        }
    }
    return allowed
}

private val IncomingDecline = Color(0xffc92f40)
private val IncomingText = TextStyle(shadow = Shadow(Color.Black.copy(alpha = .8f), Offset(0f, 1f), 7f))

@Composable
internal fun IncomingVideoCallScreen(
    partner: String, photo: File?, photoRevision: Int, accent: Color,
    ringing: Boolean, actionsEnabled: Boolean,
    decline: () -> Unit, accept: () -> Unit, preview: (@Composable BoxScope.() -> Unit)? = null,
) {
    BackHandler(enabled = actionsEnabled, onBack = decline)
    val colors = MaterialTheme.colorScheme
    val hasPreview = preview != null
    val foreground = if (hasPreview) Color.White else colors.onBackground
    val textStyle = if (hasPreview) IncomingText else TextStyle.Default
    val actionAccent = if (hasPreview && accent.luminance() < .32f) lerp(accent, Color.White, .55f) else accent
    val lightBars = !LocalPairedDark.current && !hasPreview
    val window = LocalActivity.current?.window
    DisposableEffect(window, lightBars) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val lightStatus = bars?.isAppearanceLightStatusBars
        val lightNavigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = lightBars
        bars?.isAppearanceLightNavigationBars = lightBars
        onDispose {
            if (lightStatus != null) bars?.isAppearanceLightStatusBars = lightStatus
            if (lightNavigation != null) bars?.isAppearanceLightNavigationBars = lightNavigation
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background)) {
        preview?.invoke(this)
        if (hasPreview) Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .78f), .45f to Color.Transparent, .60f to Color.Transparent,
            1f to Color.Black.copy(alpha = .76f))))
        if (actionsEnabled) Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        })
        val compact = maxHeight < 560.dp
        val avatarSize = if (compact) 51 else 77
        val actionSize = if (compact) 49 else 68
        val safeContent = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)
        Box(safeContent) {
            Column(Modifier.align(Alignment.TopCenter).padding(top = if (compact) 5.dp else 13.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(painterResource(R.drawable.ic_chat), null, Modifier.size(if (compact) 15.dp else 19.dp), tint = actionAccent)
                    Text("SAOREO", color = foreground, fontSize = 14.sp, letterSpacing = 2.2.sp,
                        fontWeight = FontWeight.SemiBold, style = textStyle)
                }
                Spacer(Modifier.height(if (compact) 7.dp else 17.dp))
                Box(contentAlignment = Alignment.Center) {
                    Box(Modifier.size((avatarSize + 4).dp).border(1.5.dp, actionAccent, CircleShape),
                        contentAlignment = Alignment.Center) {
                        PartnerAvatar(partner, avatarSize, picture = photo, revision = photoRevision)
                    }
                    Surface(Modifier.align(Alignment.BottomEnd).offset(x = 2.dp, y = 2.dp)
                        .size(if (compact) 22.dp else 31.dp), shape = CircleShape, color = actionAccent,
                        border = androidx.compose.foundation.BorderStroke(2.dp, colors.background)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(if (compact) 11.dp else 15.dp),
                                tint = incomingActionForeground(actionAccent))
                        }
                    }
                }
                Spacer(Modifier.height(if (compact) 4.dp else 7.dp))
                Text(partner, color = foreground, fontSize = if (compact) 21.sp else 29.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, style = textStyle)
                Crossfade(ringing, label = "Incoming video status") { incoming ->
                    Row(Modifier.padding(top = if (compact) 2.dp else 7.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(16.dp), tint = foreground)
                        Text(if (incoming) "Incoming video call" else CALL_ESTABLISHING,
                            color = foreground, fontSize = if (compact) 13.sp else 15.sp, style = textStyle)
                    }
                }
            }
            Row(Modifier.align(Alignment.BottomCenter).widthIn(max = 400.dp).fillMaxWidth()
                .padding(bottom = if (compact) 9.dp else 28.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                IncomingVideoAction(if (ringing) "Decline" else "End call", R.drawable.ic_call_end, IncomingDecline,
                    actionSize, actionsEnabled, foreground, textStyle, decline)
                if (ringing) IncomingVideoAction("Accept video", R.drawable.ic_camera, actionAccent, actionSize, actionsEnabled,
                    foreground, textStyle, accept)
            }
        }
    }
}

@Composable
private fun IncomingVideoAction(label: String, icon: Int, color: Color, size: Int, enabled: Boolean,
    foreground: Color, textStyle: TextStyle, action: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        FilledIconButton(action, Modifier.size(size.dp), enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = incomingActionForeground(color))) {
            Icon(painterResource(icon), label, Modifier.size((size / 2).dp))
        }
        Text(label, color = foreground, style = textStyle, fontSize = 14.sp)
    }
}

private fun incomingActionForeground(color: Color) = if (color.luminance() > .38f) Color(0xff101115) else Color.White

@Composable
internal fun IncomingVideoCamera(call: TogetherCall, track: org.webrtc.VideoTrack, modifier: Modifier) {
    Box(modifier) {
        var shown by remember { mutableStateOf(false) }
        CameraTile("Self-preview", track, true, call, true, Modifier.matchParentSize(),
            fill = true, rounded = false, showLabel = false, clipVideo = true,
            onFrameRendered = { shown = true })
        if (!shown) Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.background))
    }
}
