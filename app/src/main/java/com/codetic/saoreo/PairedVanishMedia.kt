package com.codetic.saoreo

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

internal const val VANISH_MAX_BYTES = 3_000_000
internal enum class VanishMedia(val wire: String, val label: String) {
    PHOTO("photo", "Photo"), VIDEO("video", "Video"), VOICE("voice", "Voice message");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
    }
}

internal suspend fun readVanishMedia(resolver: ContentResolver, uri: Uri): Pair<VanishMedia, ByteArray> =
    withContext(Dispatchers.IO) {
        val kind = when (resolver.getType(uri)?.substringBefore('/')) {
            "image" -> VanishMedia.PHOTO
            "video" -> VanishMedia.VIDEO
            else -> throw IOException("Choose a photo or video")
        }
        val buffer = ByteArray(VANISH_MAX_BYTES + 1)
        try {
            val size = resolver.openInputStream(uri)?.use { it.readNBytes(buffer, 0, buffer.size) }
                ?: throw IOException("Could not open media")
            if (size !in 1..VANISH_MAX_BYTES) throw IOException("Choose media of 3 MB or less")
            kind to buffer.copyOf(size)
        } finally { buffer.fill(0) }
    }

@SuppressLint("MissingPermission")
internal suspend fun recordVanishVoice(recording: AtomicBoolean): ByteArray = withContext(Dispatchers.IO) {
    val rate = 16_000
    val channel = AudioFormat.CHANNEL_IN_MONO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minimum = AudioRecord.getMinBufferSize(rate, channel, encoding)
    if (minimum <= 0) throw IOException("Microphone is unavailable")
    val microphone = AudioRecord(MediaRecorder.AudioSource.MIC, rate, channel, encoding, minimum * 2)
    val samples = ByteArray(rate * 2 * 30)
    try {
        microphone.startRecording()
        var size = 0
        while (isActive && recording.get() && size < samples.size) {
            val count = microphone.read(samples, size, minOf(minimum, samples.size - size), AudioRecord.READ_BLOCKING)
            if (count < 0) throw IOException("Could not record")
            size += count
        }
        if (size < rate / 5) return@withContext ByteArray(0)
        ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".encodeToByteArray()).putInt(size + 36)
            .put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".encodeToByteArray()).putInt(size).put(samples, 0, size).array()
    } finally {
        runCatching { microphone.stop() }
        microphone.release()
        samples.fill(0)
    }
}

private class VanishAudioVideoSource(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = synchronized(bytes) {
        if (position < 0 || position >= bytes.size) return@synchronized -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        count
    }
    override fun close() = Unit
}

@Composable
internal fun VanishMediaPreview(bytes: ByteArray, kind: VanishMedia, close: () -> Unit, onViewed: () -> Unit) {
    val viewed by rememberUpdatedState(onViewed)
    if (kind == VanishMedia.PHOTO) {
        var image by remember(bytes) { mutableStateOf<android.graphics.Bitmap?>(null) }
        LaunchedEffect(bytes) {
            image = withContext(Dispatchers.Default) {
                val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
                if (dimensions.outWidth < 1 || dimensions.outHeight < 1) return@withContext null
                var sample = 1
                while (maxOf(dimensions.outWidth, dimensions.outHeight) / sample > 4096) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }
        image?.let { bitmap ->
            val zoom = remember(bitmap) { PhotoZoom() }
            val image = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
            val scope = rememberCoroutineScope()
            var animation by remember(bitmap) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            var controls by remember(bitmap) { mutableStateOf(true) }
            val currentClose by rememberUpdatedState(close)
            val settle = remember(bitmap) { androidx.compose.animation.core.Animatable(0f) }
            var drag by remember(bitmap) { mutableFloatStateOf(0f) }
            Dialog(close, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
                securePolicy = SecureFlagPolicy.SecureOn)) {
                Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()
                    .pointerInput(bitmap) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (zoom.scale > 1f) return@awaitEachGesture
                            var released = false
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1 || zoom.scale > 1f) break
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) break
                                val delta = change.position - down.position
                                if (drag == 0f && abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) >= delta.y) break
                                if (drag > 0f || delta.y > viewConfiguration.touchSlop && delta.y > abs(delta.x) * 1.3f) {
                                    drag = delta.y.coerceAtLeast(0f)
                                    change.consume()
                                }
                                released = !change.pressed
                            } while (!released)
                            if (released && drag > size.height * .22f) currentClose()
                            else if (drag > 0f) {
                                val distance = drag
                                scope.launch {
                                    settle.snapTo(distance)
                                    drag = 0f
                                    settle.animateTo(0f, androidx.compose.animation.core.spring())
                                }
                            }
                        }
                    }.photoTransform(zoom, true, { image }) { animation?.cancel() }) {
                    Image(bitmap.asImageBitmap(), "Disappearing photo",
                        Modifier.fillMaxSize().pointerInput(bitmap) {
                            detectTapGestures(onTap = { controls = !controls }, onDoubleTap = { focus ->
                                animation?.cancel()
                                val viewport = size
                                animation = scope.launch { zoom.toggle(focus, viewport, image) }
                            })
                        }.graphicsLayer {
                            translationY = drag + settle.value
                            val progress = (translationY / (size.height * .5f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                            scaleX = 1f - progress * .085f
                            scaleY = scaleX
                        }.then(zoom.imageLayer()), contentScale = ContentScale.Fit)
                    if (controls) TextButton(close, Modifier.align(Alignment.TopStart).safeDrawingPadding()) {
                        Text("Back", color = Color.White)
                    }
                    LaunchedEffect(bitmap) { withFrameNanos { }; viewed() }
                }
            }
        }
        return
    }

    val context = LocalContext.current
    val player = remember(bytes) { MediaPlayer() }
    var prepared by remember(player) { mutableStateOf(false) }
    var playing by remember(player) { mutableStateOf(false) }
    var failed by remember(player) { mutableStateOf(false) }
    var readySurface by remember(player) { mutableStateOf(kind == VanishMedia.VOICE) }
    var ratio by remember(player) { mutableFloatStateOf(16f / 9f) }
    DisposableEffect(player) {
        runCatching {
            player.setDataSource(VanishAudioVideoSource(bytes))
            player.setOnPreparedListener {
                prepared = true
                if (readySurface) { it.start(); playing = true }
            }
            player.setOnCompletionListener { playing = false }
            player.setOnErrorListener { _, _, _ -> failed = true; true }
            player.setOnVideoSizeChangedListener { _, width, height ->
                if (width > 0 && height > 0) ratio = width.toFloat() / height
            }
            player.setOnInfoListener { _, event, _ ->
                if (event == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) viewed()
                false
            }
            player.prepareAsync()
        }.onFailure { failed = true }
        onDispose {
            player.release()
        }
    }
    if (kind == VanishMedia.VIDEO) {
        AndroidView(factory = {
            SurfaceView(context).apply {
                setSecure(true)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        runCatching {
                            player.setDisplay(holder)
                            readySurface = true
                            if (prepared && !playing) { player.start(); playing = true }
                        }
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        readySurface = false
                        runCatching { player.setDisplay(null) }
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                })
            }
        }, modifier = Modifier.widthIn(max = 240.dp).heightIn(max = 200.dp).aspectRatio(ratio))
    }
    if (failed) Text("Can’t open this media")
    else if (prepared) {
        TextButton(onClick = {
            if (playing) player.pause() else player.start()
            playing = !playing
        }) { Text(if (playing) "Pause" else "Play") }
    }
    LaunchedEffect(playing, player) {
        if (kind == VanishMedia.VOICE && playing) {
            val start = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - start < 3000) {
                if (runCatching { player.currentPosition }.getOrDefault(0) > 0) {
                    viewed()
                    break
                }
                delay(80)
            }
        }
    }
}
