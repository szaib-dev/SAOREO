package com.codetic.saoreo

import android.content.res.Configuration
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import java.util.Locale

private val CallGlass = Color(0xDB202229)
private enum class CallPanelContent { OPTIONS, AUDIO, VIDEO }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TogetherCallView(
    room: TogetherState, calling: TogetherCallState, call: TogetherCall, message: String,
    onMessage: (String) -> Unit, send: () -> Unit, chatOpen: Boolean, toggleChat: () -> Unit,
    onBack: () -> Unit, endCall: () -> Unit, toggleCamera: () -> Unit, modifier: Modifier = Modifier,
    standaloneKind: PairKind? = null,
    toggleScreenShare: () -> Unit = {},
    connectionNotice: String? = null,
    chatPreviews: List<TogetherChat> = emptyList(),
    openStream: () -> Unit = onBack,
    pairedChat: (@Composable () -> Unit)? = null,
    partnerDisplayName: String? = null, partnerPhoto: java.io.File? = null, partnerPhotoRevision: Int = 0,
    onRemoteFrame: (() -> Unit)? = null,
) {
    val peer = room.members.firstOrNull { it.id != room.member }
    if (standaloneKind == PairKind.AUDIO && !calling.videoUpgraded && !calling.sharing && !calling.remoteSharing && !chatOpen) {
        PremiumConnectedAudio(calling, call, partnerDisplayName ?: peer?.name ?: "Partner", partnerPhoto,
            partnerPhotoRevision, endCall, toggleChat, openStream, toggleScreenShare, connectionNotice, chatPreviews)
        return
    }
    val localVideoOn = calling.camera || calling.sharing
    val peerVideoOn = peer?.camera == true || calling.remoteSharing
    val localName = if (calling.sharing) "Your screen" else "You"
    val peerName = peer?.name ?: "Partner"
    var controlsVisible by rememberSaveable(room.room) { mutableStateOf(true) }
    var previewHidden by rememberSaveable(room.room) { mutableStateOf(false) }
    var localFocused by rememberSaveable(room.room) { mutableStateOf(false) }
    var panel by remember { mutableStateOf<CallPanelContent?>(null) }
    var frontFlash by remember { mutableStateOf(false) }
    var flashCoverage by rememberSaveable { mutableFloatStateOf(0f) }
    val canFlash = calling.active && calling.camera && calling.frontCamera && !calling.sharing
    val flashOn = frontFlash && canFlash
    val window = LocalActivity.current?.window
    val context = LocalContext.current
    val portraitWindow = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    LaunchedEffect(canFlash) { if (!canFlash) frontFlash = false }
    DisposableEffect(window, flashOn) {
        val previous = window?.attributes?.screenBrightness
        if (flashOn && window != null) window.attributes = window.attributes.apply { screenBrightness = 1f }
        onDispose {
            if (flashOn && window != null && previous != null)
                window.attributes = window.attributes.apply { screenBrightness = previous }
        }
    }
    BackHandler(enabled = panel != null) {
        panel = if (panel != CallPanelContent.OPTIONS) CallPanelContent.OPTIONS else null
    }
    var previewX by rememberSaveable(room.room) { mutableFloatStateOf(1f) }
    var previewY by rememberSaveable(room.room) { mutableFloatStateOf(0f) }
    val localMain = localFocused && !previewHidden && localVideoOn && peerVideoOn
    val cameraVisible = if (localMain) calling.localVideo != null else peerVideoOn && calling.remoteVideo != null
    val colors = MaterialTheme.colorScheme
    val chrome = if (cameraVisible) Color.Black else colors.background
    val foreground = if (cameraVisible) Color.White else colors.onBackground
    val hasPreview = localVideoOn && !previewHidden
    val showControls = controlsVisible || chatOpen || panel != null
    var touchedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(controlsVisible, chatOpen, panel, touchedAt, calling.mic, calling.camera, calling.sharing) {
        if (controlsVisible && !chatOpen && panel == null) { delay(4000); controlsVisible = false }
    }
    fun hideOrShowPreview() {
        previewHidden = !previewHidden
        if (previewHidden) localFocused = false
    }
    fun toggleControls() {
        panel = null
        touchedAt = SystemClock.elapsedRealtime()
        controlsVisible = !showControls
        if (chatOpen) toggleChat()
    }
    val messages = room.chat.takeLast(30)
    val scroll = rememberLazyListState()
    LaunchedEffect(chatOpen, messages.lastOrNull()?.id) {
        if (chatOpen && messages.isNotEmpty()) scroll.scrollToItem(messages.lastIndex)
    }
    Column(modifier.fillMaxSize().background(colors.background)) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(if (chatOpen) 0.55f else 1f)) {
            val compactCallChat = chatOpen && maxHeight < 240.dp
            val insetSides = WindowInsets.safeDrawing.asPaddingValues()
            val layoutDirection = LocalLayoutDirection.current
            val left = insetSides.calculateLeftPadding(layoutDirection) + 12.dp
            val right = insetSides.calculateRightPadding(layoutDirection) + 12.dp
            val top = insetSides.calculateTopPadding() + if (showControls) 76.dp else 12.dp
            val bottom = if (chatOpen) 68.dp else insetSides.calculateBottomPadding() + if (showControls) 84.dp else 12.dp
            val availablePreviewWidth = (maxWidth - left - right).coerceAtLeast(1.dp)
            val availablePreviewHeight = (maxHeight - top - bottom).coerceAtLeast(1.dp)
            val previewWidth = minOf(108.dp, availablePreviewWidth, availablePreviewHeight * (108f / 156f))
            val previewHeight = previewWidth * (156f / 108f)
            val dragWidth = (maxWidth - left - right - previewWidth).coerceAtLeast(0.dp)
            val dragHeight = (maxHeight - top - bottom - previewHeight).coerceAtLeast(0.dp)
            val density = LocalDensity.current
            val dragWidthPx = with(density) { dragWidth.toPx() }
            val dragHeightPx = with(density) { dragHeight.toPx() }
            if (!localMain && standaloneKind == PairKind.AUDIO && !peerVideoOn) {
                if (!compactCallChat) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Surface(Modifier.size(86.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_call), null, Modifier.size(35.dp)) }
                    }
                    Text(peer?.name ?: "Partner", color = foreground, style = MaterialTheme.typography.headlineSmall)
                }
            } else CameraTile(
                if (localMain) localName else peerName,
                if (localMain) calling.localVideo else calling.remoteVideo,
                if (localMain) localVideoOn else peerVideoOn, call, localMain && !calling.sharing,
                Modifier.fillMaxSize(), rounded = false, showLabel = false, overlay = false, clipVideo = true,
                fill = mainCallVideoFill(portraitWindow,
                    if (localMain) calling.sharing else calling.remoteSharing),
                onFrameRendered = if (localMain) null else onRemoteFrame,
            )
            Box(Modifier.matchParentSize().clickable(
                interactionSource = null, indication = null,
                onClickLabel = if (showControls) "Hide call controls" else "Show call controls",
                onClick = ::toggleControls,
            ))
            if (hasPreview && previewHeight >= 48.dp) {
                CameraTile(
                    if (localMain) peerName else localName,
                    if (localMain) calling.remoteVideo else calling.localVideo,
                    if (localMain) peerVideoOn else localVideoOn, call, !localMain && !calling.sharing,
                    Modifier.absoluteOffset(x = left + dragWidth * previewX, y = top + dragHeight * previewY)
                        .size(previewWidth, previewHeight)
                        .zIndex(1f)
                        .pointerInput(dragWidthPx, dragHeightPx) {
                            detectDragGestures { change, amount ->
                                change.consume()
                                if (dragWidthPx > 0f) previewX = (previewX + amount.x / dragWidthPx).coerceIn(0f, 1f)
                                if (dragHeightPx > 0f) previewY = (previewY + amount.y / dragHeightPx).coerceIn(0f, 1f)
                            }
                        }
                        .clickable(enabled = peerVideoOn && !chatOpen, interactionSource = null, indication = null, onClickLabel = "Swap video views") {
                            localFocused = !localMain
                        },
                    fill = if (localMain) !calling.remoteSharing else !calling.sharing,
                    showLabel = false,
                    clipVideo = true,
                )
            }
            if (flashOn) {
                val halfShortSide = minOf(maxWidth, maxHeight) / 2
                val minimum = minOf(24.dp, halfShortSide)
                val width = minimum + (halfShortSide - minimum) * flashCoverage
                val illumination = if (flashCoverage >= 1f) Modifier.background(Color.White)
                    else Modifier.border(width, Color.White, RoundedCornerShape(24.dp))
                Box(Modifier.matchParentSize().zIndex(1f).then(illumination))
            }
            if (calling.videoPaused && !calling.sharing && !calling.remoteSharing) {
                Surface(Modifier.align(Alignment.Center).zIndex(1f), shape = CircleShape, color = CallGlass) {
                    Text("Video paused", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Color.White)
                }
            }
            Column(
                Modifier.align(Alignment.TopCenter).zIndex(2f)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(top = if (showControls) 64.dp else 12.dp, start = 16.dp, end = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (calling.partnerMicMuted) PartnerMutedPill()
                TogetherChatPreviewStack(chatPreviews)
            }
            if (showControls) {
                Row(Modifier.fillMaxWidth().align(Alignment.TopCenter)
                    .background(Brush.verticalGradient(listOf(chrome.copy(alpha = .86f), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 18.dp, vertical = if (compactCallChat) 4.dp else 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (standaloneKind == null) Surface(
                        onClick = onBack, shape = CircleShape,
                        color = if (cameraVisible) CallGlass else colors.surfaceContainerHighest, contentColor = foreground,
                        border = BorderStroke(1.dp, foreground.copy(alpha = .13f)), modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back to watch room")
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        CallHeader(standaloneKind, calling, calling.mediaWarning ?: connectionNotice, calling.connectedAtMs, cameraVisible)
                        if (calling.retryAvailable && !compactCallChat) TextButton(call::retryConnection) { Text("Retry connection") }
                    }
                }
                val safeSides = if (chatOpen) WindowInsetsSides.Horizontal else WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().zIndex(3f)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, chrome.copy(alpha = .90f))))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(safeSides))
                    .padding(top = 12.dp, bottom = if (chatOpen) 8.dp else 30.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PartnerActivityPill(calling)
                    Row(Modifier.widthIn(max = 440.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        CallAction(if (calling.remoteMuted) R.drawable.ic_call_partner_voice_off else R.drawable.ic_call_partner_voice,
                            if (calling.remoteMuted) "Unmute partner" else "Mute partner",
                            { call.muteRemote(!calling.remoteMuted) }, enabled = calling.active,
                            selected = calling.active && calling.remoteMuted, overVideo = cameraVisible)
                        if (standaloneKind != PairKind.AUDIO) CallAction(
                            if (calling.camera) R.drawable.ic_camera else R.drawable.ic_camera_off,
                            when {
                                calling.videoPaused -> "Resume video for both"
                                calling.camera -> "Pause video for both"
                                else -> "Turn camera on"
                            }, toggleCamera, enabled = calling.active, overVideo = cameraVisible)
                        if (standaloneKind != PairKind.AUDIO || calling.videoUpgraded) CallAction(R.drawable.ic_camera_flip, "Switch camera", {
                            touchedAt = SystemClock.elapsedRealtime()
                            call.flip()
                        }, enabled = calling.active && calling.camera, overVideo = cameraVisible)
                        CallAction(R.drawable.ic_chat, if (chatOpen) "Close call chat" else "Open call chat", {
                            panel = null
                            toggleChat()
                        }, selected = chatOpen, overVideo = cameraVisible)
                        CallAction(R.drawable.ic_call_options, "Call options", {
                            panel = if (panel == CallPanelContent.OPTIONS) null else CallPanelContent.OPTIONS
                        }, selected = panel == CallPanelContent.OPTIONS, overVideo = cameraVisible)
                        CallAction(R.drawable.ic_call_end, "End call", endCall, destructive = true)
                    }
                }
            }
        }
        if (chatOpen && pairedChat != null) Box(Modifier.fillMaxWidth().weight(0.45f).navigationBarsPadding()) {
            pairedChat()
        } else if (chatOpen) Surface(Modifier.fillMaxWidth().weight(0.45f)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(messages, key = { it.id }) { entry ->
                        Surface(shape = RoundedCornerShape(14.dp), color = if (entry.sender == room.member)
                            MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Text("${if (entry.sender == room.member) "You" else entry.name} · ${entry.text}",
                                Modifier.padding(9.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                OutlinedTextField(message, onMessage, Modifier.fillMaxWidth(), placeholder = { Text("Message") },
                    shape = RoundedCornerShape(20.dp), maxLines = 2, trailingIcon = {
                        IconButton(send, enabled = room.connected && message.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send message") }
                    })
            }
        }
    }
    if (panel != null) ModalBottomSheet(onDismissRequest = { panel = null },
        containerColor = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        val panelModifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(max = 560.dp)
        CompositionLocalProvider(LocalCallPanelAccent provides MaterialTheme.colorScheme.primary) {
            when (panel) {
                CallPanelContent.OPTIONS -> TogetherCallOptionsPanel(
                    calling, previewHidden, localVideoOn, ::hideOrShowPreview,
                    showAudio = { panel = CallPanelContent.AUDIO },
                    showVideo = { panel = CallPanelContent.VIDEO },
                    openStream = { panel = null; openStream() },
                    shareScreen = { panel = null; toggleScreenShare() },
                    toggleTorch = { call.torch(!calling.torch) },
                    toggleMicrophone = { call.microphone(!calling.mic) },
                    frontFlash = flashOn,
                    flashCoverage = flashCoverage,
                    changeFlashCoverage = { flashCoverage = it },
                    toggleFrontFlash = { frontFlash = !frontFlash },
                    canFixPartnerVideo = calling.active && peer?.camera == true && !calling.remoteSharing && !calling.videoPaused,
                    fixPartnerVideo = {
                        if (call.fixPartnerVideo()) {
                            panel = null
                            android.widget.Toast.makeText(context, "Asked partner’s camera to recover", android.widget.Toast.LENGTH_SHORT).show()
                        } else android.widget.Toast.makeText(context, "Camera recovery unavailable. Try again shortly.", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    modifier = panelModifier,
                    audioOnly = standaloneKind == PairKind.AUDIO && !calling.videoUpgraded && !calling.sharing && !calling.remoteSharing,
                )
                CallPanelContent.AUDIO -> TogetherCallAudioPanel(calling, call, { panel = CallPanelContent.OPTIONS }, panelModifier)
                CallPanelContent.VIDEO -> TogetherCallVideoPanel(calling, call, { panel = CallPanelContent.OPTIONS }, panelModifier)
                null -> Unit
            }
        }
    }
}

@Composable
private fun CallHeader(kind: PairKind?, calling: TogetherCallState, connectionNotice: String?, connectedAt: Long, overVideo: Boolean) {
    var seconds by remember(connectedAt) { mutableLongStateOf(0L) }
    LaunchedEffect(connectedAt) {
        if (connectedAt <= 0L) return@LaunchedEffect
        while (true) {
            val elapsed = (SystemClock.elapsedRealtime() - connectedAt).coerceAtLeast(0L)
            seconds = elapsed / 1_000
            delay(1_000 - elapsed % 1_000)
        }
    }
    val connected = calling.connection == "Connected"
    val status = connectionNotice ?: when {
        kind != null && !calling.active -> CALL_ESTABLISHING
        connected && connectedAt > 0 -> "Connected · " + String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
        else -> calling.connection
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(if (kind == PairKind.AUDIO) "Audio call" else "Video call",
            color = if (overVideo) Color.White else MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.size(7.dp).background(
                if (connected && connectionNotice == null) Color(0xFF9BE477) else Color(0xFFF3BE78), CircleShape))
            Text(status, color = if (overVideo) Color(0xFFE2E4EA) else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun CallAction(
    @DrawableRes icon: Int, description: String, onClick: () -> Unit,
    enabled: Boolean = true, selected: Boolean = false, destructive: Boolean = false, size: Int = 48, overVideo: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val color = when {
        destructive -> Color(0xFFC92F40)
        selected -> colors.primaryContainer
        overVideo -> CallGlass
        else -> colors.surfaceContainerHighest
    }
    val foreground = when {
        destructive -> Color.White
        selected -> colors.primary
        overVideo -> Color.White
        else -> colors.onSurface
    }
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.size(size.dp), shape = CircleShape,
        color = color, contentColor = foreground.copy(alpha = if (enabled) 1f else .43f),
        border = BorderStroke(1.dp, foreground.copy(alpha = if (selected) .65f else .14f))) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), description, Modifier.size(if (size < 48) 20.dp else 23.dp))
        }
    }
}
