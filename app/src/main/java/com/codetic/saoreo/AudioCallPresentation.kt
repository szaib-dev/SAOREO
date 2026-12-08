package com.codetic.saoreo

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val AudioEnd = Color(0xffc92f40)

@Composable
internal fun PremiumCallBackground(content: @Composable BoxScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(Brush.radialGradient(
        listOf(colors.primaryContainer, colors.background), center = Offset(0f, 0f), radius = 1050f)), content = content)
}

@Composable
internal fun PremiumCallAvatar(name: String, photo: File?, revision: Int, breathing: Boolean) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    Box(Modifier.size(158.dp), contentAlignment = Alignment.Center) {
        if (breathing) {
            val transition = rememberInfiniteTransition(label = "avatar pulse")
            val pulse by transition.animateFloat(.3f, .9f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "avatar pulse")
            Box(Modifier.size(154.dp).border(1.dp, accent.copy(alpha = pulse * .16f), CircleShape))
            Box(Modifier.size(134.dp).border(1.dp, accent.copy(alpha = pulse * .30f), CircleShape))
        }
        Box(Modifier.size(114.dp).clip(CircleShape).background(Brush.radialGradient(listOf(colors.surfaceContainer, colors.primaryContainer)))
            .border(1.dp, accent.copy(alpha = .85f), CircleShape), contentAlignment = Alignment.Center) {
            if (photo?.isFile == true) coil.compose.AsyncImage(model = coil.request.ImageRequest.Builder(LocalContext.current)
                .data(photo).memoryCacheKey(photo.path + revision).build(), contentDescription = null,
                modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
            else Text(name.trim().firstOrNull()?.uppercase() ?: "?", style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.SemiBold, color = accent)
        }
    }
}

@Composable
internal fun PremiumCallButton(label: String, icon: Int, action: () -> Unit, selected: Boolean = false,
    destructive: Boolean = false, enabled: Boolean = true, size: Int = 56) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val haptic = LocalHapticFeedback.current
    val prominentEnd = destructive && size >= 70
    val background by animateColorAsState(if (prominentEnd) AudioEnd else if (selected) colors.primaryContainer else colors.surfaceContainerHighest, label = "call action state")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Surface(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); action() }, enabled = enabled,
            shape = CircleShape, modifier = Modifier.size(size.dp),
            color = background,
            contentColor = when {
                !enabled -> colors.onSurfaceVariant.copy(alpha = .55f)
                prominentEnd -> Color.White
                destructive -> colors.error
                selected -> accent
                else -> colors.onSurface
            },
            border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) accent.copy(alpha = .6f) else colors.onSurface.copy(alpha = .09f))) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), label, Modifier.size(if (destructive) 30.dp else 24.dp)) }
        }
        if (label.isNotEmpty()) Text(label, color = if (enabled) colors.onBackground else colors.onSurfaceVariant.copy(alpha = .6f),
            style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun PremiumSwipeAnswer(icon: Int, modifier: Modifier = Modifier, answer: () -> Boolean) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val haptic = LocalHapticFeedback.current
    val latestAnswer by rememberUpdatedState(answer)
    var drag by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf(false) }
    var crossed by remember { mutableStateOf(false) }
    val offset by animateFloatAsState(drag, if (dragging) snap() else spring(stiffness = Spring.StiffnessMediumLow), label = "answer handle")
    val hint = remember { Animatable(0f) }
    LaunchedEffect(dragging, accepted) {
        hint.snapTo(0f)
        if (!dragging && !accepted) while (true) {
            delay(2700)
            hint.animateTo(1f, tween(350))
            hint.animateTo(0f, tween(350))
        }
    }
    val alpha = .45f + hint.value * .55f
    Box(modifier.testTag("audio-answer-gesture").width(88.dp).height(210.dp).clip(RoundedCornerShape(48.dp))
        .background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surfaceContainer)))
        .border(1.dp, accent.copy(alpha = .20f), RoundedCornerShape(48.dp))
        .pointerInput(Unit) {
            val travel = 132.dp.toPx()
            val threshold = travel * .70f
            detectVerticalDragGestures(onDragStart = { if (!accepted) { dragging = true; crossed = false } },
                onDragCancel = { dragging = false; drag = 0f; crossed = false },
                onDragEnd = {
                    dragging = false
                    if (!accepted && -drag >= threshold) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        accepted = latestAnswer()
                        drag = if (accepted) -travel else 0f
                    } else drag = 0f
                    crossed = false
                }) { change, amount ->
                    change.consume()
                    if (!accepted) {
                        drag = (drag + amount).coerceIn(-travel, 0f)
                        if (!crossed && -drag >= threshold) { crossed = true; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                        else if (-drag < threshold) crossed = false
                    }
                }
        }.semantics { onClick(label = "Answer call") { if (!accepted) accepted = latestAnswer(); accepted } },
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = 21.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.offset(y = (-5 * hint.value).dp).size(32.dp, 40.dp)) {
                for (i in 0..1) {
                    val y = size.height * (.25f + i * .43f)
                    drawLine(accent.copy(alpha = alpha * (if (i == 0) .95f else .65f)), Offset(size.width * .15f, y + 8.dp.toPx()), Offset(size.width * .5f, y), 3.dp.toPx(), StrokeCap.Round)
                    drawLine(accent.copy(alpha = alpha * (if (i == 0) .95f else .65f)), Offset(size.width * .5f, y), Offset(size.width * .85f, y + 8.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
                }
            }
            Text("Swipe up\nto answer", color = colors.onSurface, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
        }
        Surface(Modifier.padding(bottom = 8.dp).offset { IntOffset(0, offset.roundToInt()) }.size(64.dp),
            shape = CircleShape, color = accent, contentColor = colors.onPrimary) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), null, Modifier.size(29.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PremiumConnectedAudio(calling: TogetherCallState, call: TogetherCall,
    partner: String, photo: File?, revision: Int, endCall: () -> Unit, toggleChat: () -> Unit,
    openStream: () -> Unit, shareScreen: () -> Unit, notice: String?, chatPreviews: List<TogetherChat>) {
    var panel by remember { mutableStateOf<String?>(null) }
    val speaker = calling.output == "Speaker"
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    DisposableEffect(call, lifecycle, calling.active) {
        call.showAudioActivity(calling.active && lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED)
        onDispose { call.showAudioActivity(false) }
    }
    PremiumCallBackground {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            CallDurationPill(calling, notice)
            Spacer(Modifier.weight(1f))
            PremiumCallAvatar(partner, photo, revision, calling.connection != "Connected")
            Text(partner, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(7.dp))
            Text("Audio call", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
            if (calling.partnerMicMuted) PartnerMutedPill(Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(26.dp))
            AudioWaveform(call)
            if (calling.retryAvailable) TextButton(call::retryConnection) { Text("Retry connection") }
            Spacer(Modifier.weight(1f))
            PartnerActivityPill(calling)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                PremiumCallButton("Speaker", R.drawable.ic_speaker, {
                    val type = if (speaker) android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE else android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    call.output(call.devices().firstOrNull { it.type == type })
                }, selected = speaker, enabled = calling.active)
                PremiumCallButton(if (calling.remoteMuted) "Unmute partner" else "Mute partner",
                    if (calling.remoteMuted) R.drawable.ic_call_partner_voice_off else R.drawable.ic_call_partner_voice,
                    { call.muteRemote(!calling.remoteMuted) }, selected = calling.remoteMuted, enabled = calling.active)
                PremiumCallButton("Video", R.drawable.ic_camera, call::requestVideoUpgrade,
                    selected = calling.videoUpgrade != null, enabled = calling.active && calling.connection == "Connected" && calling.videoUpgrade == null)
                PremiumCallButton("Chat", R.drawable.ic_chat, toggleChat)
                PremiumCallButton("More", R.drawable.ic_audio_call_more, { panel = "options" })
            }
            Spacer(Modifier.height(28.dp))
            PremiumCallButton("End call", R.drawable.ic_call_end, endCall, destructive = true, size = 76)
            Spacer(Modifier.height(32.dp))
        }
        TogetherChatPreviewStack(chatPreviews, Modifier.align(Alignment.TopCenter).safeDrawingPadding()
            .padding(top = 66.dp, start = 16.dp, end = 16.dp))
    }
    if (panel != null) ModalBottomSheet(onDismissRequest = { panel = null }, containerColor = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        CompositionLocalProvider(LocalCallPanelAccent provides MaterialTheme.colorScheme.primary) {
            when (panel) {
                "audio" -> TogetherCallAudioPanel(calling, call, { panel = "options" })
                "video" -> TogetherCallVideoPanel(calling, call, { panel = "options" })
                else -> {
                    TogetherCallOptionsPanel(calling, false, calling.camera || calling.sharing, {},
                        showAudio = { panel = "audio" }, showVideo = { panel = "video" }, openStream = { panel = null; openStream() },
                        shareScreen = { panel = null; shareScreen() }, toggleTorch = { call.torch(!calling.torch) },
                        toggleMicrophone = { call.microphone(!calling.mic) }, audioOnly = true)
                }
            }
        }
    }
}

@Composable
private fun CallDurationPill(calling: TogetherCallState, notice: String?) {
    var elapsed by remember(calling.connectedAtMs) { mutableLongStateOf(0L) }
    LaunchedEffect(calling.connectedAtMs) {
        if (calling.connectedAtMs > 0) while (true) {
            elapsed = (SystemClock.elapsedRealtime() - calling.connectedAtMs).coerceAtLeast(0L)
            delay(1000 - elapsed % 1000)
        }
    }
    val text = notice ?: if (calling.connection == "Connected" && calling.connectedAtMs > 0) {
        val seconds = elapsed / 1000
        "%02d:%02d".format(seconds / 60, seconds % 60)
    } else calling.connection.takeIf { calling.active } ?: CALL_ESTABLISHING
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(8.dp).background(if (calling.connection == "Connected") Color(0xff7acb56) else Color(0xffe9b66b), CircleShape))
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun AudioWaveform(call: TogetherCall) {
    val level by call.audioActivity.collectAsState()
    val amplitude by animateFloatAsState(level, tween(180), label = "voice activity")
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.width(210.dp).height(58.dp)) {
        val count = 19
        for (i in 0 until count) {
            val distance = kotlin.math.abs(i - (count - 1) / 2f) / ((count - 1) / 2f)
            val shape = (1f - distance * .83f) * if (i % 2 == 0) 1f else .67f
            val height = 4.dp.toPx() + size.height * .82f * amplitude * shape
            val x = size.width * i / (count - 1)
            drawLine(accent.copy(alpha = .24f + amplitude * shape * .7f), Offset(x, (size.height - height) / 2),
                Offset(x, (size.height + height) / 2), 3.dp.toPx(), StrokeCap.Round)
        }
    }
}
