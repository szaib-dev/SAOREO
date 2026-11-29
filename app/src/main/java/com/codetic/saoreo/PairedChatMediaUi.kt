package com.codetic.saoreo

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

internal class PairedMediaProvider : FileProvider()

internal class ChatRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var start = 0L
    private val levels = ArrayList<Int>()
    val elapsed get() = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0)

    fun start() {
        check(recorder == null)
        val output = File.createTempFile("voice-", ".m4a", context.cacheDir)
        val input = MediaRecorder(context)
        try {
            input.setAudioSource(MediaRecorder.AudioSource.MIC)
            input.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            input.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            input.setAudioChannels(1)
            input.setAudioSamplingRate(44100)
            input.setAudioEncodingBitRate(64000)
            input.setOutputFile(output.absolutePath)
            input.prepare()
            input.start()
        } catch (failure: Exception) {
            input.release()
            output.delete()
            throw failure
        }
        recorder = input
        file = output
        start = SystemClock.elapsedRealtime()
        levels.clear()
    }

    fun liveLevels(): List<Int> = levels.takeLast(160)

    fun sample() {
        val amplitude = recorder?.maxAmplitude ?: return
        levels.add(amplitude.coerceIn(0, 32767))
    }

    fun stop(): RecordedNote? {
        val input = recorder ?: return null
        val output = checkNotNull(file)
        recorder = null
        file = null
        try {
            input.stop()
        } catch (_: RuntimeException) {
            output.delete()
            return null
        } finally {
            input.release()
        }
        val duration = runCatching {
            MediaMetadataRetriever().use {
                it.setDataSource(output.absolutePath)
                it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            }
        }.getOrNull() ?: 0L
        if (duration < 250) {
            output.delete()
            return null
        }
        val bins = minOf(24, levels.size)
        val waveform = List(bins) { index ->
            val from = index * levels.size / bins
            val to = (index + 1) * levels.size / bins
            val meanSquare = levels.subList(from, to).map { it.toDouble() * it }.average()
            // Compress the measured dynamic range so quieter sections remain visible.
            (sqrt(sqrt(meanSquare) / 32767.0) * 100).roundToInt()
        }
        return RecordedNote(output, duration, waveform)
    }

    fun cancel() {
        recorder?.let { runCatching { it.stop() }; it.release() }
        recorder = null
        file?.delete()
        file = null
    }
}

internal data class RecordedNote(val file: File, val duration: Long, val waveform: List<Int>)

internal fun chatMediaDuration(milliseconds: Long): String =
    "%d:%02d".format(milliseconds / 60_000, milliseconds / 1000 % 60)

@Composable
internal fun ChatWaveform(levels: List<Int>, color: Color, modifier: Modifier = Modifier,
    fraction: Float = 1f, compact: Boolean = true, playedColor: Color = color, unplayedAlpha: Float = .38f) {
    Canvas(modifier.height(if (compact) 17.dp else 24.dp)) {
        if (levels.isEmpty()) {
            drawLine(color.copy(alpha = color.alpha * unplayedAlpha), Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx())
            drawLine(playedColor, Offset(0f, center.y), Offset(size.width * fraction, center.y), 1.dp.toPx())
        } else {
            val interval = size.width / levels.size
            levels.forEachIndexed { index, value ->
                val x = interval * (index + .5f)
                val amplitude = size.height * (.045f + value * .004f)
                val tint = if (x <= size.width * fraction) playedColor else color.copy(alpha = color.alpha * unplayedAlpha)
                drawLine(tint, Offset(x, center.y - amplitude), Offset(x, center.y + amplitude),
                    strokeWidth = (if (compact) 1.25.dp else 2.dp).toPx(), cap = StrokeCap.Round)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun ChatAttachmentBubble(pairing: TogetherPairing, message: PairedMessage, compact: Boolean = false,
    interactive: Boolean = true, gallery: List<PairedMessage> = emptyList(), onSelect: () -> Unit = {},
    mediaFooter: (@Composable () -> Unit)? = null) {
    val item = message.attachment ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var local by remember(item.id) { mutableStateOf(pairing.cachedAttachment(message)) }
    var viewing by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id, message.outgoing) {
        if (message.outgoing && item.isVisualMedia && local == null)
            local = runCatching { pairing.openAttachment(message) }.getOrNull()
    }
    var opening by remember(item.id) { mutableStateOf(false) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    var player by remember(item.id) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(item.id) { mutableStateOf(false) }
    var prepared by remember(item.id) { mutableStateOf(false) }
    var position by remember(item.id) { mutableFloatStateOf(0f) }
    var scrubPosition by remember(item.id) { mutableStateOf<Float?>(null) }
    var receiptSent by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(playing, player, message.id) {
        var previous = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
        while (playing) {
            kotlinx.coroutines.delay(90)
            val actual = runCatching { player?.currentPosition ?: previous }.getOrDefault(previous)
            if (!message.outgoing && !receiptSent && actual > previous && player?.isPlaying == true) {
                pairing.markVoicePlayed(message)
                receiptSent = true
            }
            position = actual.toFloat()
            previous = actual
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(lifecycleState) {
        if (lifecycleState != androidx.lifecycle.Lifecycle.State.RESUMED && playing) {
            player?.pause()
            playing = false
        }
    }
    DisposableEffect(item.id) { onDispose { player?.release() } }
    fun open(file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".pairedmedia", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    fun play(file: File) {
        val existing = player
        if (existing != null && playing) {
            existing.pause()
            playing = false
        } else if (existing != null) {
            if (position >= item.duration) { existing.seekTo(0); position = 0f }
            existing.start()
            playing = true
        } else {
            val audio = MediaPlayer()
            try {
                audio.setDataSource(file.absolutePath)
                audio.setOnPreparedListener {
                    if (player == it) {
                        prepared = true
                        opening = false
                        if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) {
                            it.start()
                            playing = true
                        }
                    }
                }
                audio.setOnCompletionListener { playing = false; position = item.duration.toFloat() }
                audio.setOnErrorListener { _, _, _ ->
                    error = "Couldn’t play this voice note"
                    opening = false
                    playing = false
                    prepared = false
                    player?.release()
                    player = null
                    true
                }
                player = audio
                opening = true
                audio.prepareAsync()
            } catch (failure: Exception) {
                audio.release()
                player = null
                throw failure
            }
        }
    }

    val preview = remember(item) { item.previewBitmap() }
    val localImage = local?.takeIf { item.mime.startsWith("image/") && it.isFile }
    val visual = item.isVisualMedia
    val video = item.mime.startsWith("video/")
    fun openMedia() {
        if (opening) return
        if (visual) {
            viewing = true
            return
        }
        scope.launch {
            opening = true
            error = null
            try {
                open(local?.takeIf(File::isFile) ?: pairing.openAttachment(message).also { local = it })
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = attachmentFailure(failure) }
            finally { opening = false }
        }
    }

    if (visual) {
        val ratio = (preview?.let { it.width.toFloat() / it.height } ?: if (video) 1.6f else .82f)
            .coerceIn(.58f, 1.85f)
        val height = (218f / ratio).coerceIn(112f, 248f)
        val width = (height * ratio).coerceIn(if (message.outgoing) 200f else 112f, 218f)
        Box(Modifier.width(width.dp).height(height.dp).background(Color(0xff191b1e))
            .combinedClickable(enabled = interactive, role = Role.Button, onClickLabel = if (video) "Open video" else "Open image",
                onClick = ::openMedia, onLongClick = onSelect), contentAlignment = Alignment.Center) {
            ChatTilePreview(pairing, message, Modifier.fillMaxSize(), local)
            if (video || localImage == null && preview == null) {
                Box(Modifier.size(40.dp).background(Color.Black.copy(alpha = .62f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(if (video) R.drawable.ic_media_play else R.drawable.ic_profile_image),
                        if (video) "Play video" else "Open image", Modifier.size(19.dp), Color.White)
                }
            }
            if (video && item.duration > 0) VideoDurationChip(item.duration, Modifier.align(Alignment.TopEnd).padding(6.dp))
            ChatThumbnailTransferFooter(pairing, listOf(message), interactive,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(5.dp), metadata = mediaFooter)
        }
        if (viewing) ChatMediaViewer(pairing, message, onLoaded = { local = pairing.cachedAttachment(message) },
            album = gallery, initialIndex = gallery.indexOfFirst { it.id == message.id && it.outgoing == message.outgoing }.coerceAtLeast(0)) { viewing = false }
        return
    }
    if (item.voice) {
        val foreground = LocalContentColor.current
        val selectedAccent = Color(LocalPairedTheme.current.accent)
        val playedAccent = if (foreground.luminance() > .43f && selectedAccent.luminance() > .3f)
            selectedAccent else foreground
        val displayedPosition = scrubPosition ?: position
        val fraction = (displayedPosition / item.duration.coerceAtLeast(1)).coerceIn(0f, 1f)
        LaunchedEffect(error) {
            error?.let {
                android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
                error = null
            }
        }
        val receiving by pairing.chat.downloadStates.collectAsState()
        val receivingState = receiving["${pairing.conversationId}:${item.id}"]
        val downloading = !message.outgoing && local == null &&
            (opening || receivingState == ChatDownloads.State.Downloading)
        Column(Modifier.width(if (compact) 214.dp else 228.dp)) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    scope.launch {
                        opening = true
                        error = null
                        try {
                            val file = local?.takeIf(File::isFile) ?: pairing.openAttachment(message).also { local = it }
                            play(file)
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (failure: Exception) { error = attachmentFailure(failure) }
                        finally { if (player == null || prepared) opening = false }
                    }
                }, modifier = Modifier.size(40.dp),
                    enabled = !opening && !downloading && interactive && message.status != -2) {
                    if (downloading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp,
                        color = playedAccent)
                    else Icon(painterResource(if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play),
                        if (playing) "Pause voice note" else "Play voice note", Modifier.size(21.dp), tint = foreground)
                }
                Slider(fraction, { scrubPosition = it * item.duration },
                    Modifier.weight(1f).height(32.dp).semantics { contentDescription = "Voice note playback position" },
                    enabled = interactive && prepared && !opening && item.duration > 0,
                    onValueChangeFinished = {
                        val target = scrubPosition
                        scrubPosition = null
                        if (target != null) {
                            position = target
                            runCatching { player?.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST) }
                        }
                    }, thumb = { Box(Modifier.size(0.dp)) }, track = {
                        ChatWaveform(item.waveform, foreground, Modifier.fillMaxWidth(), fraction,
                            playedColor = playedAccent, unplayedAlpha = .67f)
                    })
                Text(chatMediaDuration(item.duration), Modifier.padding(start = 8.dp, end = 4.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
            VoiceNoteMetadata(message, interactive) { pairing.retryMessage(message.id) }
        }
        return
    }
    Column {
        Text(item.name, maxLines = 2)
        TextButton(onClick = ::openMedia, enabled = !opening, shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(if (opening) "Opening…" else "Open attachment", color = LocalContentColor.current)
        }
    }
    ChatThumbnailTransferFooter(pairing, listOf(message), interactive, Modifier.widthIn(max = 180.dp))
    error?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
}

@Composable
internal fun VideoDurationChip(duration: Long, modifier: Modifier = Modifier) {
    Surface(modifier, color = Color.Black.copy(alpha = .65f), contentColor = Color.White, shape = CircleShape) {
        Row(Modifier.padding(horizontal = 7.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(13.dp))
            Text(chatMediaDuration(duration), style = MaterialTheme.typography.labelSmall)
        }
    }
}

internal val ChatAttachment.isVisualMedia: Boolean
    get() = mime.startsWith("image/") || mime.startsWith("video/")

internal fun attachmentFailure(error: Exception): String = when {
    error is ChatHttpError && error.code == 410 -> "Attachment expired before download. Ask your partner to resend it."
    error is android.content.ActivityNotFoundException -> "No app can open this file type."
    else -> "Couldn’t open the attachment. Tap to retry."
}

