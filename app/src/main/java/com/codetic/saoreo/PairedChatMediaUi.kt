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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal class PairedMediaProvider : FileProvider()

internal class ChatRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var start = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var cue: MediaPlayer? = null
    private var cueTimeout: Runnable? = null
    private var discardScheduled: Runnable? = null
    private var feedbackPausedAt: Long? = null
    private var pausedFor = 0L
    private var routedDevice: android.media.AudioDeviceInfo? = null
    private val levels = ArrayList<Int>()
    val elapsed get() = ((feedbackPausedAt ?: SystemClock.elapsedRealtime()) - start - pausedFor).coerceAtLeast(0)

    fun start(onInterrupted: () -> Unit) {
        check(recorder == null && active == null && !TogetherActiveCallService.microphoneReserved())
        cueOwner?.stopCue()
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
            input.setOnErrorListener { failed, _, _ -> if (recorder === failed) { cancel(); onInterrupted() } }
            input.start()
        } catch (failure: Exception) {
            input.release()
            output.delete()
            throw failure
        }
        recorder = input
        active = this to onInterrupted
        file = output
        start = SystemClock.elapsedRealtime()
        pausedFor = 0
        routedDevice = null
        levels.clear()
        input.addOnRoutingChangedListener({ routing ->
            if (recorder === input && feedbackPausedAt == null) {
                val previous = routedDevice
                val current = routing.routedDevice
                routedDevice = current
                if (previous != null && previous.id != current?.id && previous.type in bluetoothInputs) {
                    cancel()
                    onInterrupted()
                }
            }
        }, handler)
        val vibrate = TogetherVibration.recordingUsesHaptics(context)
        if ((vibrate || feedbackAllowed()) && runCatching { input.pause() }.isSuccess) {
            feedbackPausedAt = SystemClock.elapsedRealtime()
            val resumeCapture = {
                handler.postDelayed({
                    if (recorder === input) {
                        pausedFor += SystemClock.elapsedRealtime() - (feedbackPausedAt ?: SystemClock.elapsedRealtime())
                        feedbackPausedAt = null
                        if (runCatching { input.resume() }.isFailure) { cancel(); onInterrupted() }
                    }
                }, 85L)
                Unit
            }
            if (vibrate) {
                TogetherVibration.recordingStarted(context)
                resumeCapture()
            } else {
                playCue(R.raw.voice_record_start, resumeCapture)
            }
        }
    }

    fun liveLevels(): List<Int> = levels.takeLast(160)

    fun sample() {
        if (feedbackPausedAt != null) return
        val amplitude = recorder?.maxAmplitude ?: return
        levels.add(amplitude.coerceIn(0, 32767))
    }

    fun stop(): RecordedNote? {
        val input = recorder ?: return null
        val output = checkNotNull(file)
        recorder = null
        if (active?.first === this) active = null
        file = null
        feedbackPausedAt = null
        stopCue()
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

    fun cancel(playFeedback: Boolean = false) {
        val input = recorder
        val discarded = file != null
        recorder = null
        if (active?.first === this) active = null
        feedbackPausedAt = null
        stopCue()
        input?.let { runCatching { it.stop() }; it.release() }
        file?.delete()
        file = null
        if (discarded && playFeedback) discardCue(190L)
    }

    fun discardCue(delay: Long = 0L) {
        if (!feedbackAllowed()) return
        cueOwner?.stopCue()
        cueOwner = this
        discardScheduled = Runnable {
            discardScheduled = null
            if (feedbackAllowed()) playCue(R.raw.voice_record_discard) {} else stopCue()
        }.also { handler.postDelayed(it, delay) }
    }

    private fun feedbackAllowed() = !TogetherActiveCallService.microphoneReserved() && togetherCallAlertsAllowed(context)

    private fun stopCue() {
        discardScheduled?.let(handler::removeCallbacks)
        discardScheduled = null
        if (cueOwner === this) cueOwner = null
        cueTimeout?.let(handler::removeCallbacks)
        cueTimeout = null
        cue?.release()
        cue = null
    }

    private fun playCue(resource: Int, finished: () -> Unit) {
        stopCue()
        val attributes = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val player = runCatching { MediaPlayer.create(context, resource, attributes, 0) }.getOrNull()
        if (player == null) { finished(); return }
        cue = player
        cueOwner = this
        fun complete() {
            if (cue !== player) return
            stopCue()
            finished()
        }
        player.setVolume(.35f, .35f)
        player.setOnCompletionListener { complete() }
        player.setOnErrorListener { _, _, _ -> complete(); true }
        cueTimeout = Runnable { complete() }.also { handler.postDelayed(it, 650L) }
        if (runCatching { player.start() }.isFailure) complete()
    }

    companion object {
        private var active: Pair<ChatRecorder, () -> Unit>? = null
        private var cueOwner: ChatRecorder? = null
        private val bluetoothInputs = setOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)

        fun interruptForCall() {
            cueOwner?.stopCue()
            val (recorder, interrupted) = active ?: return
            recorder.cancel()
            interrupted()
        }
    }
}

internal data class RecordedNote(val file: File, val duration: Long, val waveform: List<Int>)

internal fun chatMediaDuration(milliseconds: Long): String =
    "%d:%02d".format(milliseconds / 60_000, milliseconds / 1000 % 60)

@Composable
internal fun ChatWaveform(levels: List<Int>, color: Color, modifier: Modifier = Modifier,
    fraction: Float = 1f, compact: Boolean = true, playedColor: Color = color, unplayedAlpha: Float = .38f,
    playbackMarker: Color? = null, maxBars: Int = Int.MAX_VALUE) {
    Canvas(modifier.height(if (compact) 17.dp else 24.dp)) {
        if (levels.isEmpty()) {
            drawLine(color.copy(alpha = color.alpha * unplayedAlpha), Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx())
            drawLine(playedColor, Offset(0f, center.y), Offset(size.width * fraction, center.y), 1.dp.toPx())
        } else {
            val count = levels.size.coerceAtMost(maxBars)
            val interval = size.width / count
            repeat(count) { index ->
                val start = index * levels.size / count
                val end = (index + 1) * levels.size / count
                val value = levels.subList(start, end).max()
                val x = interval * (index + .5f)
                val amplitude = size.height * (.045f + value * .004f)
                val tint = if (x <= size.width * fraction) playedColor else color.copy(alpha = color.alpha * unplayedAlpha)
                drawLine(tint, Offset(x, center.y - amplitude), Offset(x, center.y + amplitude),
                    strokeWidth = (if (compact) 1.25.dp else 2.dp).toPx(), cap = StrokeCap.Round)
            }
        }
        if (playbackMarker != null && fraction > 0f) {
            val radius = 2.75.dp.toPx()
            drawCircle(playbackMarker, radius, Offset((size.width * fraction).coerceIn(radius, size.width.coerceAtLeast(radius * 2) - radius), center.y))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun ChatAttachmentBubble(pairing: TogetherPairing, message: PairedMessage, compact: Boolean = false,
    interactive: Boolean = true, gallery: List<PairedMessage> = emptyList(), onSelect: () -> Unit = {},
    onVoicePlayingChanged: (Boolean) -> Unit = {},
    visualCaption: (@Composable () -> Unit)? = null,
    mediaFooter: (@Composable () -> Unit)? = null) {
    val item = message.attachment ?: return
    if (item.sticker) {
        var retry by remember(item.id) { mutableIntStateOf(0) }
        val (file, unavailable) = rememberStickerFile(pairing, message, retry)
        val colors = MaterialTheme.colorScheme
        Column(Modifier.width(132.dp).padding(3.dp), horizontalAlignment = Alignment.End) {
            ChatStickerImage(file, Modifier.size(126.dp).then(
                if (interactive && unavailable && !message.outgoing)
                    Modifier.clickable(onClickLabel = "Reload sticker") { retry++ }
                else Modifier
            ), unavailable)
            Surface(shape = CircleShape, color = colors.surfaceContainerHigh) {
                Box(Modifier.then(if (interactive && message.outgoing && message.status < 0 && message.status != -2)
                    Modifier.clickable(onClickLabel = "Retry sticker") { pairing.retryMessage(message.id) }
                else Modifier).padding(horizontal = 6.dp, vertical = 3.dp)) {
                    val receipt = if (message.status == -2) message.copy(status = 0) else message
                    ChatMessageMetadata(receipt, colors.surfaceContainerHigh, colors.onSurface)
                }
            }
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var local by remember(item.id) { mutableStateOf(pairing.cachedAttachment(message)) }
    var viewing by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id, message.outgoing) {
        if (message.outgoing && item.isVisualMedia && !item.privateMedia && local == null)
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
    var seeking by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(playing, player, message.id, seeking) {
        var previous = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
        while (playing && !seeking) {
            kotlinx.coroutines.delay(90)
            val actual = runCatching { player?.currentPosition ?: previous }.getOrDefault(previous)
            if (!message.outgoing && !receiptSent && actual > previous && !seeking && actual - previous <= 350 && player?.isPlaying == true) {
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
    fun open(file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".pairedmedia", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    var prepareAttempt by remember(item.id) { mutableIntStateOf(0) }
    var invalidAudio by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id, local, prepareAttempt) {
        val file = local ?: return@LaunchedEffect
        if (!item.voice) return@LaunchedEffect
        prepared = false
        invalidAudio = false
        opening = true
        val audio = MediaPlayer()
        player = audio
        try {
            withContext(Dispatchers.IO) {
                file.inputStream().use { audio.setDataSource(it.fd) }
            }
            audio.setOnPreparedListener {
                if (player === it) {
                    prepared = it.duration > 0
                    invalidAudio = !prepared
                    opening = false
                }
            }
            audio.setOnCompletionListener {
                if (player === it) { playing = false; position = item.duration.toFloat() }
            }
            audio.setOnSeekCompleteListener { if (player === it) seeking = false }
            audio.setOnErrorListener { failed, _, _ ->
                if (player === failed) {
                    invalidAudio = true
                    playing = false
                    prepared = false
                    opening = false
                }
                true
            }
            audio.prepareAsync()
            kotlinx.coroutines.awaitCancellation()
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { invalidAudio = true }
        finally {
            if (player === audio) {
                opening = false
                player = null
            }
            audio.release()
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
        val ratio = (item.preview?.let { it.width.toFloat() / it.height }
            ?: preview?.let { it.width.toFloat() / it.height } ?: if (video) 1.6f else .82f).coerceIn(.52f, 2.15f)
        val minimumWidth = when {
            visualCaption != null && message.body.length > 35 -> 248f
            visualCaption != null -> 200f
            else -> 136f
        }
        val width = (244f * ratio).coerceIn(minimumWidth, 268f)
        val height = (width / ratio).coerceIn(115f, 340f)
        Column(Modifier.width(width.dp)) {
            Box(Modifier.fillMaxWidth().height(height.dp).background(Color(0xff191b1e))
                .combinedClickable(enabled = interactive, role = Role.Button, onClickLabel = when {
                        item.privateMedia -> "Open private media"
                        video -> "Open video"
                        else -> "Open image"
                    },
                    onClick = ::openMedia, onLongClick = onSelect), contentAlignment = Alignment.Center) {
                ChatTilePreview(pairing, message, Modifier.fillMaxSize(), local)
                if (!item.privateMedia && (video || localImage == null && preview == null)) {
                    Box(Modifier.size(40.dp).background(Color.Black.copy(alpha = .62f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(painterResource(if (video) R.drawable.ic_media_play else R.drawable.ic_profile_image),
                            if (video) "Play video" else "Open image", Modifier.size(19.dp), Color.White)
                    }
                }
                if (video && !item.privateMedia && item.duration > 0) VideoDurationChip(item.duration, Modifier.align(Alignment.TopEnd).padding(6.dp))
                ChatThumbnailTransferFooter(pairing, listOf(message), interactive,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(5.dp), metadata = mediaFooter)
            }
            visualCaption?.invoke()
        }
        if (viewing) ChatMediaViewer(pairing, message, onLoaded = { local = pairing.cachedAttachment(message) },
            album = gallery, initialIndex = gallery.indexOfFirst { it.id == message.id && it.outgoing == message.outgoing }.coerceAtLeast(0)) { viewing = false }
        return
    }
    if (item.voice) {
        val reportPlaying by rememberUpdatedState(onVoicePlayingChanged)
        LaunchedEffect(playing) { reportPlaying(playing) }
        DisposableEffect(item.id) { onDispose { reportPlaying(false) } }
        val displayedPosition = scrubPosition ?: position
        val fraction = (displayedPosition / item.duration.coerceAtLeast(1)).coerceIn(0f, 1f)
        LaunchedEffect(error) {
            error?.let {
                android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
                error = null
            }
        }
        val receiving by pairing.chat.downloadStates.collectAsState()
        val progress by pairing.chat.transferProgress.collectAsState()
        val paused by pairing.chat.pausedDownloads.collectAsState()
        val key = "${pairing.conversationId}:${item.id}"
        val receivingState = receiving[key]
        val failed = invalidAudio || message.status in setOf(-1, -3) && message.outgoing && local == null ||
            !message.outgoing && local == null && (key in paused || receivingState == ChatDownloads.State.Failed ||
                message.remoteTransferState in setOf("failed", "cancelled"))
        LaunchedEffect(item.id, message.status, message.remoteTransferState, receivingState, prepareAttempt) {
            if (local?.isFile != true) local = pairing.cachedAttachment(message)
            if (local == null && !failed && !message.outgoing) pairing.downloadAttachment(message)
            if (local == null && !failed && message.outgoing && message.status >= 0) {
                try { local = pairing.openAttachment(message) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { invalidAudio = true }
            }
        }
        val ready = prepared && !failed
        val actual = voiceDownloadFraction(progress[item.id]?.bytes, item.size)
        val displayedProgress by androidx.compose.animation.core.animateFloatAsState(actual ?: 0f, label = "Voice transfer")
        VoiceNoteControls(
            message, playing, fraction, ready, failed, displayedProgress.takeIf { actual != null },
            interactive, compact, seekEnabled = prepared && !opening,
            onToggle = {
                if (failed) {
                    when {
                        invalidAudio -> { invalidAudio = false; prepareAttempt++ }
                        message.outgoing -> pairing.retryMessage(message.id)
                        else -> pairing.downloadAttachment(message, retry = true)
                    }
                } else if (ready) {
                    runCatching {
                        val activePlayer = checkNotNull(player)
                        if (playing) { activePlayer.pause(); playing = false }
                        else {
                            if (position >= item.duration) {
                                seeking = true
                                activePlayer.seekTo(0)
                            }
                            activePlayer.start()
                            playing = true
                        }
                    }.onFailure { invalidAudio = true; playing = false }
                }
            },
            onScrub = { scrubPosition = it * item.duration },
            onSeekFinished = {
                val target = scrubPosition
                scrubPosition = null
                if (target != null) {
                    position = target
                    seeking = true
                    runCatching { player?.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST) }
                        .onFailure { seeking = false }
                }
            },
            retryMessage = { pairing.retryMessage(message.id) },
        )
        return
    }
    ChatThumbnailTransferFooter(pairing, listOf(message), interactive && !opening, Modifier.width(244.dp),
        document = item, openDocument = ::openMedia, selectDocument = onSelect)
    if (opening) Text("Opening…", style = MaterialTheme.typography.labelSmall)
    error?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceNoteControls(
    message: PairedMessage,
    playing: Boolean,
    fraction: Float,
    ready: Boolean,
    failed: Boolean,
    transfer: Float?,
    interactive: Boolean,
    compact: Boolean,
    seekEnabled: Boolean,
    onToggle: () -> Unit,
    onScrub: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    retryMessage: () -> Unit,
) {
    val item = message.attachment ?: return
    val tones = premiumChatColors(message.outgoing)
    val emphasized = playing || ready && fraction > 0f
    Column(Modifier.width(if (compact) 214.dp else 228.dp).padding(bottom = 2.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton(onToggle, modifier = Modifier.size(44.dp), enabled = interactive &&
                (ready || failed && message.remoteTransferState !in setOf("cancelled", "failed"))) {
                Surface(Modifier.size(34.dp), shape = CircleShape, contentColor = tones.controlTint,
                    color = if (emphasized) tones.controlActive else tones.control,
                    border = androidx.compose.foundation.BorderStroke(1.dp, tones.outline)) {
                    Box(contentAlignment = Alignment.Center) {
                        if (emphasized && fraction > 0f) Canvas(Modifier.matchParentSize()) {
                            val stroke = 1.5.dp.toPx()
                            drawArc(tones.waveformActive, -90f, 360f * fraction, false,
                                topLeft = Offset(stroke / 2, stroke / 2),
                                size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = StrokeCap.Round))
                        }
                        when {
                            failed -> Icon(painterResource(R.drawable.ic_chat_retry), "Retry voice note", Modifier.size(16.dp))
                            ready -> Icon(painterResource(if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play),
                                if (playing) "Pause voice note" else "Play voice note", Modifier.size(17.dp))
                            transfer != null -> CircularProgressIndicator(progress = { transfer }, modifier = Modifier.size(17.dp),
                                strokeWidth = 1.5.dp, color = tones.waveformActive)
                            else -> CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 1.5.dp, color = tones.waveformActive)
                        }
                    }
                }
            }
            Slider(fraction, onScrub, Modifier.weight(1f).height(36.dp)
                .semantics { contentDescription = "Voice note playback position" },
                enabled = interactive && seekEnabled && item.duration > 0,
                onValueChangeFinished = onSeekFinished,
                thumb = { Box(Modifier.size(0.dp)) },
                track = {
                    ChatWaveform(item.waveform, tones.waveform, Modifier.fillMaxWidth(), fraction,
                        playedColor = tones.waveformActive, unplayedAlpha = 1f,
                        playbackMarker = tones.text.takeIf { emphasized }, maxBars = 34)
                })
            Surface(shape = RoundedCornerShape(8.dp), color = tones.chip, contentColor = tones.metadata,
                border = androidx.compose.foundation.BorderStroke(1.dp, tones.outline)) {
                Text(chatMediaDuration(item.duration), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1)
            }
        }
        VoiceNoteMetadata(message, interactive, retryMessage)
    }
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

