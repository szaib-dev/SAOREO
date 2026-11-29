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
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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
internal fun VanishConversation(pairing: TogetherPairing, modifier: Modifier, activeSession: String?,
    regular: @Composable (Modifier) -> Unit) {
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
    var error by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val session = snapshot?.session ?: activeSession.takeIf { snapshot == null }
    val enabled = session != null
    val viewed = remember(session) { mutableSetOf<String>() }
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
            }
        }
    }
    DisposableEffect(enabled, context) {
        val release = if (enabled) context.vanishActivity()?.let { protection?.acquireTransient(it) } else null
        secure = release != null
        onDispose { release?.invoke(); secure = false }
    }
    LaunchedEffect(activeSession, foreground) {
        if (lastAnnouncement != activeSession) {
            lastAnnouncement = activeSession
            snapshot = null
        }
        if (!foreground) {
            request?.cancel()
            recording?.set(false)
            recording = null
            opened = null
            editing = false
            snapshot = snapshot?.copy(messages = emptyList())
            return@LaunchedEffect
        }
        if (activeSession == null && snapshot?.session == null) return@LaunchedEffect
        while (true) {
            try {
                val result = pairing.vanish("state")
                if (!editing) update(result)
                if (result.session == null) break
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
    fun captureVoice() {
        val room = session ?: return
        if (editing || !foreground || !secure) return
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
                editing = false
            }
        }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch {
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            captureVoice()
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
    BackHandler(enabled) { if (opened != null) opened = null else change() }
    Column(modifier.fillMaxWidth()) {
        if (session == null) {
            regularState.SaveableStateProvider("regular") { regular(Modifier.weight(1f)) }
        } else {
            Column(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF101114)).padding(12.dp)) {
                Text("Vanish Mode", style = MaterialTheme.typography.titleMedium, color = Color.White)
                Text("Text disappears 8 seconds after viewing and media after 30 seconds. Unopened messages expire after 5 minutes. Ending the session clears it. External recording may still be possible.",
                    color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                val visible = foreground && secure && (snapshot?.expires ?: Long.MAX_VALUE) > now
                val messages = if (visible) snapshot?.messages.orEmpty().filter { it.expires > now } else emptyList()
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true) {
                    items(messages.asReversed(), key = { it.id }) { message ->
                        var shown by remember(message.id) { mutableStateOf(false) }
                        Box(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            contentAlignment = if (message.own) Alignment.CenterEnd else Alignment.CenterStart) {
                            Surface(shape = RoundedCornerShape(14.dp),
                                color = if (message.own) Color(0xFF343849) else Color(0xFF25262D)) {
                                val media = message.media
                                if (media == null) {
                                    val bubble = if (message.own) Color(0xFF343849) else Color(0xFF25262D)
                                    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
                                        ChatLongMessage(message.text, MaterialTheme.typography.bodyMedium, Color(0xFFD4D8FF), bubble,
                                            Modifier.widthIn(max = 300.dp).padding(10.dp))
                                    }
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
                                                VanishMediaPreview(mediaBytes, media) { shown = true }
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
                    Row {
                        TextButton(enabled = !editing, onClick = {
                            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }) { Text("Media") }
                        TextButton(enabled = !editing || recording != null, onClick = {
                            val running = recording
                            if (running != null) running.set(false)
                            else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) captureVoice()
                            else microphone.launch(Manifest.permission.RECORD_AUDIO)
                        }) { Text(if (recording == null) "Record voice" else "Send recording") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(text, { if (it.encodeToByteArray().size <= 2000) text = it },
                            Modifier.weight(1f), placeholder = { Text("Disappearing message") }, maxLines = 3)
                        TextButton(enabled = text.isNotBlank() && !editing, onClick = {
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
                        }) { Text("Send") }
                    }
                }
            }
        }
        if (error) Text("Couldn’t complete the Vanish Mode action. Try again.",
            modifier = Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.bodySmall)
        VanishGesture(enabled, ::change)
    }
}

@Composable
private fun VanishGesture(active: Boolean, change: () -> Unit) {
    val latest by rememberUpdatedState(change)
    var progress by remember { mutableFloatStateOf(0f) }
    val label = if (active) "Exit Vanish Mode" else "Enter Vanish Mode"
    Box(Modifier.fillMaxWidth().height(28.dp)
        .semantics { customActions = listOf(CustomAccessibilityAction(label) { latest(); true }) }
        .pointerInput(active) {
            coroutineScope {
                val threshold = 54.dp.toPx()
                var upward = 0f
                var hold: Job? = null
                var activated = false
                fun reset() { hold?.cancel(); hold = null; progress = 0f; upward = 0f }
                detectVerticalDragGestures(onDragStart = { reset(); activated = false },
                    onDragEnd = ::reset, onDragCancel = ::reset) { change, amount ->
                    change.consume()
                    if (!activated) {
                        upward = (upward - amount).coerceIn(0f, threshold * 1.5f)
                        progress = (upward / threshold).coerceIn(0f, 1f)
                        if (progress >= 1 && hold == null) hold = launch {
                            delay(420)
                            activated = true
                            latest()
                        } else if (progress < 1) {
                            hold?.cancel()
                            hold = null
                        }
                    }
                }
            }
        }, contentAlignment = Alignment.Center) {
        val color = if (active) Color.LightGray else MaterialTheme.colorScheme.onSurfaceVariant
        if (progress == 0f) {
            Text(if (active) "Swipe up and hold to exit" else "Swipe up and hold for Vanish Mode",
                color = color, style = MaterialTheme.typography.labelSmall)
        } else {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.width(72.dp))
        }
    }
}
