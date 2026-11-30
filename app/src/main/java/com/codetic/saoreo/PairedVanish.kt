package com.codetic.saoreo

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID

internal data class VanishText(val id: String, val own: Boolean, val text: String, val expires: Long, val media: VanishMedia?)
internal data class VanishSnapshot(val session: String?, val expires: Long, val messages: List<VanishText>)
private val vanishId = Regex("[a-f0-9]{32}")
internal fun isVanishId(value: String) = vanishId.matches(value)
internal fun newVanishId() = UUID.randomUUID().toString().replace("-", "")

private tailrec fun Context.vanishActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.vanishActivity()
    else -> null
}

@Composable
internal fun VanishConversation(pairing: TogetherPairing, modifier: Modifier, activeSession: String?, exitRequest: Int, gestureEnabled: Boolean,
    regular: @Composable (Modifier, (Boolean) -> Unit) -> Unit) {
    val scope = rememberCoroutineScope()
    val regularState = rememberSaveableStateHolder()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val foreground = state == Lifecycle.State.RESUMED
    val context = LocalContext.current
    val protection = (context.applicationContext as? SaoreoApp)?.screenCaptureProtection
    var secure by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<VanishSnapshot?>(null) }
    var lastAnnouncement by remember { mutableStateOf(activeSession) }
    var request by remember { mutableStateOf<Job?>(null) }
    var editing by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<String?>(null) }
    var recording by remember { mutableStateOf<AtomicBoolean?>(null) }
    var voiceStage by remember { mutableStateOf(VoiceStage.Idle) }
    var recordStart by remember { mutableLongStateOf(0L) }
    var cancelArmed by remember { mutableStateOf(false) }
    val inCall by TogetherActiveCallService.inCall.collectAsState()
    var error by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val session = snapshot?.let { if (it.expires > now) it.session else null }
        ?: activeSession.takeIf { snapshot == null }
    val enabled = session != null
    val viewed = remember(session) { mutableSetOf<String>() }
    val disappearingList = rememberLazyListState()
    var regularBottom by remember { mutableStateOf(false) }
    var progress by remember(session) { mutableFloatStateOf(0f) }
    val displayedProgress by animateFloatAsState(progress, label = "Vanish overscroll")
    val threshold = with(LocalDensity.current) { 100.dp.toPx() }
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val readyToPull by rememberUpdatedState(gestureEnabled && foreground && !keyboardOpen && !editing &&
        if (enabled) !disappearingList.canScrollBackward && opened == null else regularBottom)
    fun update(value: VanishSnapshot) {
        if (lifecycle.currentState == Lifecycle.State.RESUMED) snapshot = value
    }
    fun change() {
        if (!foreground || editing) return
        editing = true
        request = scope.launch {
            try {
                error = false
                update(pairing.vanish(if (session == null) "start" else "end", session ?: newVanishId()))
            } catch (failure: java.io.IOException) {
                error = true
            } finally {
                editing = false
                progress = 0f
            }
        }
    }
    var handledExit by remember { mutableIntStateOf(exitRequest) }
    LaunchedEffect(exitRequest) {
        if (exitRequest != handledExit) {
            handledExit = exitRequest
            opened = null
            if (enabled) change()
        }
    }
    val changeNow by rememberUpdatedState { change() }
    val overscroll = remember(session, threshold) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || !readyToPull || available.y >= 0f ||
                    kotlin.math.abs(available.x) > -available.y) {
                    if (consumed.y != 0f || available.y > 0f) progress = 0f
                    return Offset.Zero
                }
                if (progress < 1f) {
                    progress = vanishPullProgress(progress, available.y, threshold)
                    if (progress == 1f) changeNow()
                }
                return Offset(0f, available.y)
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                progress = 0f
                return Velocity.Zero
            }
        }
    }
    DisposableEffect(enabled, context) {
        val release = if (enabled) context.vanishActivity()?.let { protection?.acquireTransient(it) } else null
        secure = release != null
        onDispose { release?.invoke(); secure = false }
    }
    // A local start can succeed over HTTP while the pairing socket is reconnecting.
    // Resume state checks even before that socket announces the new session.
    LaunchedEffect(activeSession, foreground, enabled) {
        if (lastAnnouncement != activeSession) {
            lastAnnouncement = activeSession
            snapshot = null
        }
        if (!foreground) {
            request?.cancel()
            recording?.set(false)
            recording = null
            voiceStage = VoiceStage.Idle
            opened = null
            editing = false
            snapshot = snapshot?.copy(messages = emptyList())
            return@LaunchedEffect
        }
        while (true) {
            try {
                val result = pairing.vanish("state")
                if (!editing) update(result)
                if (result.session == null && activeSession == null) break
            } catch (failure: java.io.IOException) {
                // Locally enforced deadlines still apply when polling fails.
            }
            delay(2_000)
        }
    }
    LaunchedEffect(session, foreground) {
        while (session != null && foreground) {
            now = SystemClock.elapsedRealtime()
            delay(300)
        }
    }
    fun captureVoice(stage: VoiceStage): Boolean {
        val room = session ?: return false
        if (editing || !foreground || !secure || inCall) return false
        voiceStage = stage
        recordStart = SystemClock.elapsedRealtime()
        val stillRecording = AtomicBoolean(true)
        recording = stillRecording
        editing = true
        request = scope.launch {
            try {
                error = false
                val audio = recordVanishVoice(stillRecording)
                try {
                    recording = null
                    if (audio.isNotEmpty() && lifecycle.currentState == Lifecycle.State.RESUMED) {
                        pairing.sendVanishMedia(room, VanishMedia.VOICE, audio)
                        update(pairing.vanish("state"))
                    }
                } finally { audio.fill(0) }
            } catch (failure: kotlinx.coroutines.CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = true
            } finally {
                recording = null
                voiceStage = VoiceStage.Idle
                editing = false
            }
        }
        return true
    }
    fun cancelVoice() {
        request?.cancel()
        recording?.set(false)
    }
    LaunchedEffect(inCall, session, enabled) {
        if (recording != null && (inCall || !enabled)) cancelVoice()
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch {
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            captureVoice(VoiceStage.Locked)
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val room = session
        if (uri != null && room != null) {
            scope.launch {
                lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
                if (editing) return@launch
                editing = true
                request = this.coroutineContext[Job]
                try {
                    error = false
                    val (kind, bytes) = readVanishMedia(context.contentResolver, uri)
                    try { pairing.sendVanishMedia(room, kind, bytes) } finally { bytes.fill(0) }
                    update(pairing.vanish("state"))
                } catch (failure: kotlinx.coroutines.CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    error = true
                } finally { editing = false }
            }
        }
    }
    BackHandler(enabled && opened != null) { opened = null }
    val theme = LocalPairedTheme.current
    val accent = MaterialTheme.colorScheme.primary
    Box(modifier.fillMaxWidth().nestedScroll(overscroll)) {
      Column(Modifier.fillMaxSize()) {
        if (session == null) {
            regularState.SaveableStateProvider("regular") { regular(Modifier.weight(1f)) { regularBottom = it } }
        } else {
            val secureTheme = theme.copy(mode = ChatMode.Dark)
            PairedConversationTheme(secureTheme) {
            val colors = MaterialTheme.colorScheme
            Column(Modifier.weight(1f).fillMaxWidth().background(colors.background)
                .semantics { customActions = listOf(CustomAccessibilityAction("Exit Vanish Mode") { change(); true }) }) {
                Text("Vanish Mode · Disappearing messages",
                    Modifier.align(Alignment.CenterHorizontally).padding(vertical = 7.dp),
                    style = MaterialTheme.typography.labelSmall, color = colors.primary)
                val visible = foreground && secure && (snapshot?.expires ?: Long.MAX_VALUE) > now
                val messages = if (visible) snapshot?.messages.orEmpty().filter { it.expires > now } else emptyList()
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = disappearingList, reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(messages.asReversed(), key = { it.id }) { message ->
                        var shown by remember(message.id) { mutableStateOf(false) }
                        Box(Modifier.fillMaxWidth(),
                            contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart) {
                            val bubble = if (message.own) Color(theme.bubble) else colors.surfaceVariant
                            Surface(shape = RoundedCornerShape(theme.shape.radius.dp), color = bubble) {
                                val media = message.media
                                if (media == null) {
                                    ChatLongMessage(message.text, MaterialTheme.typography.bodyMedium, colors.primary, bubble,
                                        Modifier.widthIn(max = 280.dp).padding(horizontal = 10.dp, vertical = 7.dp), interactive = false)
                                } else {
                                    Column(Modifier.padding(horizontal = 6.dp)) {
                                        TextButton(onClick = { opened = if (opened == message.id) null else message.id }) {
                                            Text(if (opened == message.id) "Close ${media.label.lowercase()}" else "Open ${media.label.lowercase()}")
                                        }
                                        if (opened == message.id) {
                                            var bytes by remember(message.id) { mutableStateOf<ByteArray?>(null) }
                                            var unavailable by remember(message.id) { mutableStateOf(false) }
                                            LaunchedEffect(message.id, session) {
                                                try { bytes = pairing.openVanishMedia(session, message) }
                                                catch (failure: IllegalArgumentException) { unavailable = true }
                                                catch (failure: java.io.IOException) { unavailable = true }
                                                catch (failure: com.nimbusds.jose.JOSEException) { unavailable = true }
                                            }
                                            bytes?.let { mediaBytes ->
                                                DisposableEffect(mediaBytes) {
                                                    onDispose { synchronized(mediaBytes) { mediaBytes.fill(0) } }
                                                }
                                                VanishMediaPreview(mediaBytes, media, close = { opened = null }) { shown = true }
                                            }
                                            if (unavailable) Text("Media unavailable")
                                        }
                                    }
                                }
                            }
                        }
                        LaunchedEffect(session, message.id, visible, shown) {
                            if (message.own || !visible || (message.media != null && !shown) || message.id in viewed) return@LaunchedEffect
                            withFrameNanos { }
                            while (lifecycle.currentState == Lifecycle.State.RESUMED && message.expires > SystemClock.elapsedRealtime()) {
                                try {
                                    val result = pairing.vanish("viewed", session, message.id)
                                    viewed.add(message.id)
                                    update(result)
                                    break
                                } catch (failure: java.io.IOException) {
                                    delay(2_000)
                                }
                            }
                        }
                    }
                }
                var text by remember(session, foreground) { mutableStateOf("") }
                if (visible && snapshot?.session == session) {
                    val openPicker = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                    fun beginRecording(stage: VoiceStage): Boolean {
                        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            return captureVoice(stage)
                        }
                        microphone.launch(Manifest.permission.RECORD_AUDIO)
                        return false
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
                        IconButton(openPicker, Modifier.size(44.dp), enabled = !editing) {
                            Icon(androidx.compose.material.icons.Icons.Outlined.Add, "Attach disappearing media")
                        }
                        if (voiceStage == VoiceStage.Idle) ChatMessageField(text, { if (it.encodeToByteArray().size <= 2000) text = it },
                            openPicker, Modifier.weight(1f))
                        else ChatRecordingBar(voiceStage, (now - recordStart).coerceAtLeast(0), emptyList(), ::cancelVoice,
                            Modifier.weight(1f), cancelArmed = cancelArmed)
                        if (text.isBlank() || voiceStage != VoiceStage.Idle) {
                            ChatVoiceControls(voiceStage, (!editing || recording != null) && !inCall,
                                press = { beginRecording(VoiceStage.Held) },
                                release = {
                                    if (voiceStage == VoiceStage.Held) {
                                        voiceStage = VoiceStage.Ready
                                        recording?.set(false)
                                    }
                                },
                                cancelHold = { if (voiceStage == VoiceStage.Held) cancelVoice() },
                                lock = { if (voiceStage == VoiceStage.Held) voiceStage = VoiceStage.Locked },
                                accessibleStart = { beginRecording(VoiceStage.Locked) },
                                send = {
                                    voiceStage = VoiceStage.Ready
                                    recording?.set(false)
                                }, cancelGesture = { cancelArmed = it })
                        } else FilledIconButton(modifier = Modifier.size(44.dp), enabled = !editing, onClick = {
                            val pending = text
                            editing = true
                            request = scope.launch {
                                try {
                                    error = false
                                    update(pairing.vanish("message", session, newVanishId(), pending))
                                    if (text == pending) text = ""
                                } catch (failure: java.io.IOException) {
                                    error = true
                                } finally {
                                    editing = false
                                }
                            }
                        }) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Send, "Send disappearing message") }
                    }
                }
            }
            }
        }
        if (error) Text("Couldn’t complete the Vanish Mode action. Try again.",
            modifier = Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.bodySmall)
      }
      if (displayedProgress > 0f) Box(
          Modifier.matchParentSize().zIndex(1f).background(
              (if (enabled) MaterialTheme.colorScheme.surfaceVariant else Color(0xFF141820))
                  .copy(alpha = displayedProgress * .55f)),
          contentAlignment = Alignment.BottomCenter
      ) {
          LinearProgressIndicator(progress = { displayedProgress }, modifier = Modifier.width(64.dp).padding(bottom = 10.dp), color = accent)
      }
    }
}
