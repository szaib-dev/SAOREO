package com.codetic.saoreo

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun ChatMediaViewer(pairing: TogetherPairing, message: PairedMessage,
    onLoaded: (File) -> Unit = {}, album: List<PairedMessage> = emptyList(), initialIndex: Int = 0,
    close: () -> Unit) {
    val initial = album.getOrNull(initialIndex) ?: message
    val live by pairing.chat.messages.collectAsState()
    val liveById = remember(live) { live.associateBy { it.outgoing to it.id } }
    var pages by remember(initial.id, initial.outgoing) { mutableStateOf<List<PairedMessage>>(emptyList()) }
    var moreOlder by remember(initial.id, initial.outgoing) { mutableStateOf(true) }
    var moreNewer by remember(initial.id, initial.outgoing) { mutableStateOf(true) }
    LaunchedEffect(initial.id, initial.outgoing) {
        val older = pairing.chat.mediaAround(initial, false)
        val newer = pairing.chat.mediaAround(initial, true)
        pages = progressiveMediaOrder(older + initial + newer)
        moreOlder = older.size == 40
        moreNewer = newer.size == 40
    }
    if (pages.isEmpty()) {
        Dialog(onDismissRequest = close) { CircularProgressIndicator() }
        return
    }
    val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.id == initial.id && it.outgoing == initial.outgoing }.coerceAtLeast(0),
        pageCount = { pages.size })
    LaunchedEffect(pager.settledPage, pages.size, pager.isScrollInProgress) {
        if (pager.isScrollInProgress) return@LaunchedEffect
        if (moreOlder && pager.settledPage < 5) {
            val older = pairing.chat.mediaAround(pages.minBy { it.time }, false)
            moreOlder = older.size == 40
            pages = progressiveMediaOrder(older + pages)
        } else if (moreNewer && pager.settledPage >= pages.lastIndex - 5) {
            val newer = pairing.chat.mediaAround(pages.maxBy { it.time }, true)
            moreNewer = newer.size == 40
            pages = progressiveMediaOrder(pages + newer)
        }
    }
    LaunchedEffect(live, initial.attachment?.album) {
        val albumId = initial.attachment?.album ?: return@LaunchedEffect
        val additions = live.filter { it.outgoing == initial.outgoing && it.attachment?.album == albumId }
        if (pages.isNotEmpty() && additions.any { entry -> pages.none { it.id == entry.id && it.outgoing == entry.outgoing } })
            pages = progressiveMediaOrder(pages + additions)
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        ShowMediaSystemBars()
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1,
            key = { pages[it].outgoing to pages[it].id }) { index ->
            val page = pages[index]
            ChatMediaPage(pairing, liveById[page.outgoing to page.id] ?: page, pager.settledPage == index, pager.isScrollInProgress,
                onLoaded, close)
        }
    }
}

@Composable
internal fun ChatGroupedMediaViewer(pairing: TogetherPairing, group: List<PairedMessage>, close: () -> Unit) {
    val state = rememberLazyListState()
    var opened by remember { mutableStateOf<PairedMessage?>(null) }
    val count = maxOf(group.size, group.maxOfOrNull { it.attachment?.albumCount ?: 0 } ?: 0)
    if (opened != null) {
        ChatMediaViewer(pairing, requireNotNull(opened)) { opened = null }
    } else Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false)) {
        ShowMediaSystemBars()
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Color.White) }
                Text("$count media", color = Color.White)
            }
            LazyColumn(state = state, contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(count, key = { "album-slot-$it" }) { index ->
                    val entry = if (group.any { it.attachment?.albumIndex != null })
                        group.firstOrNull { it.attachment?.albumIndex == index } else group.getOrNull(index)
                    if (entry == null) {
                        Box(Modifier.fillMaxWidth().height(120.dp).background(Color(0xff202020)), contentAlignment = Alignment.Center) {
                            Text("Waiting for media…", color = Color.White)
                        }
                        return@items
                    }
                    val item = entry.attachment ?: return@items
                    val preview = remember(item) { item.previewBitmap() }
                    val aspect = item.preview?.let { it.width.toFloat() / it.height }
                        ?: preview?.let { it.width.toFloat() / it.height } ?: 1f
                    var downloadRequested by remember(item.id) { mutableStateOf(false) }
                    var downloadFailed by remember(item.id) { mutableStateOf(false) }
                    val pausedDownloads by pairing.chat.pausedDownloads.collectAsState()
                    val paused = "${pairing.conversationId}:${item.id}" in pausedDownloads
                    val transferStats by pairing.chat.transferProgress.collectAsState()
                    val complete = pairing.cachedAttachment(entry) != null
                    LaunchedEffect(item.id, downloadRequested, paused, downloadFailed) {
                        if (downloadRequested && !paused && !downloadFailed && !complete) {
                            try { pairing.openAttachment(entry) }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: AttachmentDownloadPaused) { }
                            catch (_: Exception) { downloadFailed = true }
                        }
                    }
                    Box(Modifier.fillMaxWidth().aspectRatio(aspect.coerceIn(.4f, 3f)).clickable { opened = entry },
                        contentAlignment = Alignment.Center) {
                        ChatTilePreview(pairing, entry, Modifier.fillMaxSize(), scale = ContentScale.Fit)
                        if (item.mime.startsWith("video/")) Icon(painterResource(R.drawable.ic_media_play), "Play video",
                            Modifier.size(36.dp), Color.White)
                        ChatThumbnailTransferFooter(pairing, listOf(entry), true,
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
                            cancelDownload = if (!entry.outgoing && (downloadRequested || item.id in transferStats))
                                ({ pairing.setDownloadPaused(entry, true) }) else null,
                            retryDownload = {
                                pairing.setDownloadPaused(entry, false)
                                downloadFailed = false
                                downloadRequested = true
                            },
                            downloadPaused = (paused || downloadFailed) && !complete)
                        if (!entry.outgoing && !complete && !paused && !downloadFailed && item.id !in transferStats && !downloadRequested) {
                            TextButton({ downloadRequested = true }, Modifier.align(Alignment.TopEnd)) { Text("Download") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMediaPage(pairing: TogetherPairing, activeMessage: PairedMessage, active: Boolean, scrolling: Boolean,
    onLoaded: (File) -> Unit, close: () -> Unit) {
    val item = activeMessage.attachment ?: return
    val pairingMediaContext = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val video = item.mime.startsWith("video/")
    val date = remember(activeMessage.time) {
        DateTimeFormatter.ofPattern("MMMM d, h:mm a", java.util.Locale.getDefault())
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(activeMessage.time))
    }
    var file by remember(item.id) { mutableStateOf(pairing.cachedAttachment(activeMessage)?.takeIf(File::isFile)) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    var attempt by remember(item.id) { mutableIntStateOf(0) }
    var controls by remember(item.id) { mutableStateOf(true) }
    var playing by remember(item.id) { mutableStateOf(false) }
    var interaction by remember(item.id) { mutableIntStateOf(0) }
    fun showControls() { controls = true; interaction++ }
    fun toggleControls() { if (controls) controls = false else showControls() }
    LaunchedEffect(item.id, item.hash, attempt, active, activeMessage.remoteTransferState) {
        if (!activeMessage.outgoing && activeMessage.remoteTransferState in setOf("cancelled", "failed") && file == null) {
            error = "Sender paused this transfer"
        } else if (active && file == null && item.hash != "0".repeat(64)) {
            var wait = 1500L
            while (file == null) try {
                error = null
                file = pairing.openAttachment(activeMessage)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: ChatHttpError) {
                if (!activeMessage.outgoing && failure.code == 404) {
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(10_000)
                } else { error = attachmentFailure(failure); break }
            } catch (failure: Exception) {
                error = attachmentFailure(failure)
                break
            }
        }
    }
    LaunchedEffect(file, active) { if (active) file?.let(onLoaded) }
    LaunchedEffect(controls, interaction, file, playing) {
        if (controls && file != null && video && playing) {
            delay(4_000)
            controls = false
        }
    }

    val currentClose by rememberUpdatedState(close)
    val dismissOffset = remember(item.id) { Animatable(0f) }
    var drag by remember(item.id) { mutableFloatStateOf(0f) }
    val offset = drag + dismissOffset.value
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = with(androidx.compose.ui.platform.LocalDensity.current) { maxHeight.toPx() }.coerceAtLeast(1f)
        val progress = (offset / (height * .5f)).coerceIn(0f, 1f)
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 1f - progress)))
        Box(Modifier.fillMaxSize().pointerInput(item.id, active, scrolling) {
            if (!active || scrolling) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // Leave system edges, top actions and the seek bar to their own handlers.
                if (down.position.y < 80.dp.toPx() || down.position.y > size.height - 100.dp.toPx()) return@awaitEachGesture
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, down.position)
                var tracking = false
                var released = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } > 1) break
                        val move = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (move.isConsumed && move.pressed) break
                        velocity.addPosition(move.uptimeMillis, move.position)
                        val delta = move.position - down.position
                        if (!tracking) {
                            if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) >= delta.y ||
                                delta.y < -viewConfiguration.touchSlop) break
                            tracking = delta.y > viewConfiguration.touchSlop && delta.y > abs(delta.x) * 1.3f
                        }
                        if (tracking) {
                            drag = delta.y.coerceAtLeast(0f)
                            move.consume()
                        }
                        if (!move.pressed) {
                            released = true
                            break
                        }
                    }
                } finally {
                    if (tracking) {
                        val distance = drag
                        val speed = velocity.calculateVelocity().y
                        if (released && (distance >= size.height * .22f || distance > 48.dp.toPx() && speed > 1150.dp.toPx())) {
                            currentClose()
                        } else {
                            scope.launch {
                                dismissOffset.snapTo(distance)
                                drag = 0f
                                dismissOffset.animateTo(0f, spring())
                            }
                        }
                    }
                }
            }
        }.graphicsLayer {
            translationY = offset
            scaleX = 1f - .085f * progress
            scaleY = scaleX
        }.clickable(onClick = ::toggleControls), contentAlignment = Alignment.Center) {
            val source = file
            val mediaPreview by produceState<File?>(null, item.id, item.preview, active) {
                if (active && item.preview != null) {
                    try { value = pairing.openPreview(activeMessage) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: java.io.IOException) { }
                }
            }
            val thumbnail = remember(item) { item.previewBitmap() }
            if (source != null && !video) AsyncImage(source, "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else if (source != null && active && !scrolling) {
                ChatViewerVideo(Uri.fromFile(source), controls, ::showControls, ::toggleControls,
                    textureSurface = true, onPlayingChanged = { playing = it; if (!it) controls = true })
            } else if (mediaPreview != null) AsyncImage(mediaPreview, if (video) "Video" else "Photo",
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else if (thumbnail != null) androidx.compose.foundation.Image(thumbnail.asImageBitmap(), if (video) "Video" else "Photo",
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (source == null && active && !scrolling) {
                if (error == null) ChatTransferStatus(pairing, item, fallback = true)
                else Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error.orEmpty(), color = Color.White)
                    TextButton({
                        pairing.setDownloadPaused(activeMessage, false)
                        attempt++
                    }) { Text("Retry") }
                }
            }
            if (active && !scrolling && (controls || source == null)) Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .background(Color.Black.copy(alpha = .72f)).statusBarsPadding(),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close media", tint = Color.White) }
                Text(date, Modifier.weight(1f).padding(end = 8.dp), color = Color.White, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                IconButton({
                    if (source != null) scope.launch {
                        val label = try {
                            saveChatGallery(pairingMediaContext, item, source)
                            "Saved to gallery"
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { "Couldn’t save to gallery." }
                        android.widget.Toast.makeText(pairingMediaContext, label, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }, enabled = source != null) {
                    Icon(painterResource(R.drawable.ic_nav_downloads), "Save to gallery",
                        tint = Color.White.copy(alpha = if (source == null) .4f else 1f))
                }
                IconButton({
                    val context = pairingMediaContext
                    if (source == null) return@IconButton
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".pairedmedia", source)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType(item.mime)
                        .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (activity is TogetherActivity) activity.launchTogetherShare(send)
                    else activity?.startActivity(android.content.Intent.createChooser(send, null))
                }, enabled = source != null) {
                    Icon(Icons.Outlined.Share, "Share", tint = Color.White.copy(alpha = if (source == null) .4f else 1f))
                }
            }
        }
    }
}

@Composable
private fun ShowMediaSystemBars() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.show(WindowInsetsCompat.Type.systemBars())
        insets.isAppearanceLightStatusBars = false
        insets.isAppearanceLightNavigationBars = false
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatViewerVideo(uri: Uri, controls: Boolean, interact: () -> Unit, toggleControls: () -> Unit,
    poster: android.graphics.Bitmap? = null, padNavigationBars: Boolean = true,
    draftPreview: Boolean = false, trimRange: DraftTrimRange? = null, previewSeek: DraftPreviewSeek? = null,
    textureSurface: Boolean = false, onPlayingChanged: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val currentInteract by rememberUpdatedState(interact)
    val currentToggle by rememberUpdatedState(toggleControls)
    val currentPlayingChanged by rememberUpdatedState(onPlayingChanged)
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            playWhenReady = !draftPreview
            repeatMode = Player.REPEAT_MODE_OFF
            prepare()
        }
    }
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var frameRendered by remember(player) { mutableStateOf(false) }
    var muted by remember(player) { mutableStateOf(false) }
    var scrub by remember(player) { mutableStateOf<Float?>(null) }
    var playbackError by remember(player) { mutableStateOf(false) }
    var buffering by remember(player) { mutableStateOf(true) }
    var resumeAfterScrub by remember(player) { mutableStateOf(false) }
    val latestRange by rememberUpdatedState(trimRange)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying; currentPlayingChanged(isPlaying) }
            override fun onRenderedFirstFrame() { frameRendered = true }
            override fun onPlaybackStateChanged(playbackState: Int) { buffering = playbackState == Player.STATE_BUFFERING }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { playbackError = true }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(lifecycleState, player) {
        if (lifecycleState != androidx.lifecycle.Lifecycle.State.RESUMED) player.pause()
    }
    LaunchedEffect(player, previewSeek) {
        if (draftPreview && previewSeek != null) {
            player.pause()
            player.seekTo(previewSeek.position.coerceAtLeast(0L))
            position = previewSeek.position
        }
    }
    LaunchedEffect(player, controls, playing, draftPreview) {
        while (controls || !playing) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0)
            val range = latestRange
            if (draftPreview && playing && range != null && position >= range.end) player.pause()
            delay(if (draftPreview) 90 else 150)
        }
    }
    val start = trimRange?.start ?: 0L
    val end = (trimRange?.end ?: duration).coerceAtLeast(start)
    val selectedDuration = end - start
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { context ->
            (if (textureSurface) android.view.LayoutInflater.from(context)
                .inflate(R.layout.paired_fullscreen_video, null) as PlayerView else PlayerView(context)).apply {
            useController = false
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        } },
            modifier = Modifier.fillMaxSize(), update = { it.player = player })
        if (poster != null && (!frameRendered || !playing && position == 0L)) {
            androidx.compose.foundation.Image(poster.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        Box(Modifier.fillMaxSize().pointerInput(player) {
            detectTapGestures(onTap = { currentToggle() }, onDoubleTap = {
                if (!draftPreview && player.duration > 0) player.seekTo((player.currentPosition + 10_000).coerceAtMost(player.duration))
                currentInteract()
            })
        })
        if (playbackError) Text("Couldn’t play this video.", Modifier.align(Alignment.Center), color = Color.White)
        if (buffering && !playbackError) CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White)
        if ((controls || !playing) && !playbackError && !buffering) Box(
            Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .52f), CircleShape)) {
            IconButton({
                if (draftPreview) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (playing) player.pause() else {
                    if (player.playbackState == Player.STATE_ENDED || player.currentPosition < start || player.currentPosition >= end)
                        player.seekTo(start)
                    player.play()
                }
                interact()
            }, Modifier.size(if (draftPreview) 48.dp else 52.dp)) {
                Icon(painterResource(if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play),
                    if (playing) "Pause video" else "Play video", tint = Color.White)
            }
        }
        if ((controls || !playing) && !playbackError) {
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .then(if (padNavigationBars) Modifier.navigationBarsPadding() else Modifier)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .65f))))
                .padding(horizontal = 18.dp, vertical = 6.dp).height(44.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val fraction = scrub ?: if (selectedDuration > 0) ((position - start).toFloat() / selectedDuration).coerceIn(0f, 1f) else 0f
                Text(chatMediaDuration((fraction * selectedDuration).toLong()), color = Color.White,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp))
                Slider(value = fraction, onValueChange = {
                    if (draftPreview) {
                        if (scrub == null) { resumeAfterScrub = player.isPlaying; player.pause() }
                        player.seekTo(start + (it * selectedDuration).toLong())
                    }
                    scrub = it; interact()
                },
                    enabled = selectedDuration > 0, modifier = Modifier.weight(1f).height(44.dp),
                    onValueChangeFinished = {
                        scrub?.let { player.seekTo(start + (it * selectedDuration).toLong()) }
                        if (draftPreview && resumeAfterScrub && (scrub ?: 0f) < 1f) player.play()
                        resumeAfterScrub = false
                        scrub = null
                        interact()
                    }, thumb = { Box(Modifier.size(8.dp).background(Color.White, CircleShape)) },
                    track = {
                        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
                            drawLine(Color.White.copy(alpha = .42f),
                                androidx.compose.ui.geometry.Offset(0f, center.y),
                                androidx.compose.ui.geometry.Offset(size.width, center.y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                            if (fraction > 0f) drawLine(Color.White,
                                androidx.compose.ui.geometry.Offset(0f, center.y),
                                androidx.compose.ui.geometry.Offset(size.width * fraction, center.y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                        }
                    })
                Text(chatMediaDuration(selectedDuration), color = Color.White, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp))
                IconButton({
                    if (draftPreview) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    muted = !muted
                    player.volume = if (muted) 0f else 1f
                    interact()
                }, Modifier.size(40.dp)) {
                    Icon(painterResource(if (muted) R.drawable.ic_media_mute else R.drawable.ic_media_volume),
                        if (muted) "Unmute video" else "Mute video", Modifier.size(18.dp), Color.White)
                }
            }
        }
    }
}
