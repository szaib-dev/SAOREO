package com.codetic.saoreo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

internal fun chatDraftFile(context: Context, extension: String): Pair<File, Uri> {
    val directory = File(context.cacheDir, "chat-drafts").apply { mkdirs() }
    val file = File.createTempFile("chat-", extension, directory)
    return file to FileProvider.getUriForFile(context, context.packageName + ".pairedmedia", file)
}

@Composable
internal fun ChatThumbnailTransferFooter(pairing: TogetherPairing, items: List<PairedMessage>,
    interactive: Boolean, modifier: Modifier = Modifier, metadata: (@Composable () -> Unit)? = null,
    document: ChatAttachment? = null, openDocument: () -> Unit = {}, selectDocument: () -> Unit = {}) {
    val context = LocalContext.current
    val stats by pairing.chat.transferProgress.collectAsStateWithLifecycle()
    val downloads by pairing.chat.downloadStates.collectAsStateWithLifecycle()
    val paused by pairing.chat.pausedDownloads.collectAsStateWithLifecycle()
    val attachments = items.mapNotNull { message ->
        message.attachment?.takeIf { !it.privateMedia || message.outgoing }?.let { it to message }
    }
    val pending = attachments.filter { (_, message) -> message.outgoing && message.status in setOf(0, -2) }
    val failed = attachments.filter { (_, message) -> message.outgoing && message.status in setOf(-1, -3) }
    val receiving = attachments.filter { (_, message) -> !message.outgoing && pairing.cachedAttachment(message) == null }
    val stopped = receiving.filter { (_, message) -> message.remoteTransferState in setOf("cancelled", "failed") }
    fun downloadKey(item: ChatAttachment) = "${pairing.conversationId}:${item.id}"
    val available = receiving - stopped.toSet()
    val requested = available.filter { (item, _) ->
        downloadKey(item) !in paused && downloads[downloadKey(item)] == ChatDownloads.State.Downloading
    }
    val retryDownloads = available.filter { (item, _) ->
        downloadKey(item) in paused || downloads[downloadKey(item)] == ChatDownloads.State.Failed
    }
    val idle = available - requested.toSet() - retryDownloads.toSet()
    val showProgress = pending.isNotEmpty() || requested.isNotEmpty()
    val showRetry = !showProgress && (failed.isNotEmpty() || retryDownloads.isNotEmpty())
    val showDownload = !showProgress && !showRetry && idle.isNotEmpty()
    if (document == null && !showProgress && !showRetry && !showDownload && stopped.isEmpty()) {
        if (metadata != null) Box(modifier, contentAlignment = Alignment.CenterEnd) {
            Surface(shape = CircleShape, color = Color(0xb317171a), contentColor = Color.White) {
                Box(Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) { metadata() }
            }
        }
        return
    }
    val total = attachments.sumOf { (item, _) -> item.size }.coerceAtLeast(1)
    val done = attachments.sumOf { (item, message) ->
        if (message.outgoing && message.status > 0 || !message.outgoing && pairing.cachedAttachment(message) != null) item.size
        else stats[item.id]?.bytes?.coerceIn(0, item.size) ?: 0L
    }
    val fraction = (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
    val themeAccent = Color(LocalPairedTheme.current.accent)
    val accent = if (themeAccent.luminance() < .3f) lerp(themeAccent, Color.White, .4f) else themeAccent
    val label = when {
        showProgress -> "${(fraction * 100).toInt()}%"
        showRetry -> "Retry"
        else -> "Sender paused"
    }
    val retry = {
        retryDownloads.forEach { (_, message) -> pairing.downloadAttachment(message, retry = true) }
        failed.forEach { (_, message) -> pairing.retryMessage(message.id) }
    }
    val cancel = {
        requested.forEach { (_, message) -> pairing.setDownloadPaused(message, true) }
        pending.forEach { (_, message) -> pairing.cancelUpload(message.id) }
    }
    val download = { idle.forEach { (_, message) -> pairing.downloadAttachment(message) } }
    if (document != null) {
        val tones = premiumChatColors(items.single().outgoing)
        val action = when {
            showProgress -> "Cancel transfer"
            showRetry -> "Retry transfer"
            showDownload -> "Download attachment"
            else -> "Open attachment"
        }
        val sizeLabel = Formatter.formatShortFileSize(context, document.size)
        val eta = stats[document.id]?.remainingSeconds(document.size)
        val detail = when {
            showProgress -> "$label${eta?.let { " · ${it}s left" }.orEmpty()} · $sizeLabel"
            showRetry -> "Tap to retry · $sizeLabel"
            stopped.isNotEmpty() -> "Sender paused · $sizeLabel"
            else -> sizeLabel
        }
        Surface(modifier.combinedClickable(enabled = interactive && stopped.isEmpty(),
            onClickLabel = action, onLongClickLabel = "Select attachment", onLongClick = selectDocument,
            onClick = { when {
                showProgress -> cancel()
                showRetry -> retry()
                showDownload -> download()
                else -> openDocument()
            } }), shape = RoundedCornerShape(12.dp), color = tones.chip, contentColor = tones.text) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(32.dp).background(tones.control, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_chat_document), null, Modifier.size(21.dp), tones.controlTint)
                }
                Column(Modifier.weight(1f)) {
                    Text(document.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = tones.metadata)
                }
                if (showProgress || showRetry || showDownload) Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    if (showProgress) {
                        CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(32.dp),
                            color = tones.waveformActive, strokeWidth = 2.dp, trackColor = tones.outline)
                        Icon(Icons.Outlined.Close, null, Modifier.size(16.dp), tones.controlTint)
                    } else Icon(painterResource(if (showRetry) R.drawable.ic_chat_retry else R.drawable.ic_nav_downloads),
                        null, Modifier.size(20.dp), tones.controlTint)
                }
            }
        }
        return
    }
    Surface(modifier.then(if (showRetry) Modifier.clickable(enabled = interactive,
        onClickLabel = "Retry transfer", onClick = retry) else Modifier), shape = RoundedCornerShape(24.dp), color = Color(0xcc17171a), contentColor = Color.White) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (showProgress || showRetry || showDownload) {
                val action = when {
                    showProgress -> "Cancel transfer"
                    showRetry -> "Retry transfer"
                    else -> "Download"
                }
                Box(Modifier.size(40.dp).clip(CircleShape).clickable(enabled = interactive, onClickLabel = action) {
                    when {
                        showProgress -> cancel()
                        showRetry -> retry()
                        else -> download()
                    }
                }, contentAlignment = Alignment.Center) {
                    if (showProgress) {
                        CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(28.dp),
                            color = accent, strokeWidth = 2.5.dp, trackColor = Color.White.copy(alpha = .25f))
                        Icon(Icons.Outlined.Close, action, Modifier.size(17.dp), Color.White)
                    } else {
                        val icon = if (showRetry) R.drawable.ic_chat_retry else R.drawable.ic_nav_downloads
                        Icon(painterResource(icon), action, Modifier.size(18.dp), Color.White)
                    }
                }
            }
            if (showDownload) Spacer(Modifier.weight(1f))
            else Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                maxLines = 1, overflow = TextOverflow.Clip)
            if (metadata != null) Box(Modifier.width(1.dp).height(17.dp).background(Color.White.copy(alpha = .3f)))
            metadata?.invoke()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatAttachmentDraftView(items: List<Uri>, caption: String, changeCaption: (String) -> Unit,
    submitting: Boolean, sendError: String?,
    add: () -> Unit, remove: (Uri) -> Unit, replace: (Uri, Uri) -> Unit, close: () -> Unit, send: () -> Unit,
    originalQuality: Boolean = false, changeQuality: (Boolean) -> Unit = {},
    privateBatch: Boolean = false, changePrivate: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val draftAccent = Color(LocalPairedTheme.current.accent).let { if (it.luminance() < .28f) lerp(it, Color.White, .55f) else it }
    var index by remember { mutableIntStateOf(0) }
    val current = items[index.coerceIn(items.indices)]
    val mime = remember(current) { context.contentResolver.getType(current).orEmpty() }
    val video = mime.startsWith("video/")
    val photo = mime.startsWith("image/")
    val offerQuality = remember(items) { items.any {
        context.contentResolver.getType(it)?.substringBefore('/') in setOf("video", "image")
    } }
    var expandedPreview by remember(current) { mutableStateOf(false) }
    var toolsMenu by remember(current) { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editingFile by remember { mutableStateOf(false) }
    val busy = editingFile || submitting
    val mediaInfo by key(current) { produceState(DraftMediaInfo(), current, video) {
        value = withContext(Dispatchers.IO) { readDraftMediaInfo(context, current, video) }
    } }
    val duration = mediaInfo.duration
    val poster = mediaInfo.poster
    val fileSize = mediaInfo.size
    val timeline by key(current) { produceState(DraftTimelineInfo(), current, duration, video) {
        if (video && duration > 0) value = withContext(Dispatchers.IO) { readDraftTimeline(context, current, duration) }
    } }
    var range by remember(current, duration) { mutableStateOf(DraftTrimRange(0, duration)) }
    var previewSeek by remember(current) { mutableStateOf<DraftPreviewSeek?>(null) }
    fun seek(position: Long) { previewSeek = DraftPreviewSeek(position, (previewSeek?.revision ?: 0L) + 1L) }
    val changedRange = video && duration > 0 && (range.start != 0L || range.end != duration)
    fun resetTrim() { range = DraftTrimRange(0, duration) }
    fun back() { if (!busy) { if (expandedPreview) expandedPreview = false else if (changedRange) resetTrim() else close() } }
    fun applyEdit() {
        if (busy) return
        if (video && !changedRange) return
        val selectedRange = range
        val copyVideo = selectedRange.start == 0L || selectedRange.start in timeline.keyframes
        editingFile = true
        error = null
        scope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    val (file, uri) = chatDraftFile(context, if (video) ".mp4" else ".jpg")
                    try {
                        if (video) exportChatTrim(context, current, file, selectedRange, copyVideo)
                        else {
                            val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, current)) { decoder, info, _ ->
                                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                val scale = minOf(1f, 2600f / maxOf(info.size.width, info.size.height))
                                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                                    (info.size.height * scale).toInt().coerceAtLeast(1))
                            }
                            val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height,
                                Matrix().apply { postRotate(90f) }, true)
                            try { file.outputStream().use { check(rotated.compress(Bitmap.CompressFormat.JPEG, 93, it)) } }
                            finally { rotated.recycle(); if (source !== rotated) source.recycle() }
                        }
                    } catch (failure: Exception) { file.delete(); throw failure }
                    uri
                }
                replace(current, output)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                error = if (video) "Couldn’t trim this video. Check available storage or try a different range."
                    else "Couldn’t rotate this photo."
            }
            finally { editingFile = false }
        }
    }
    Dialog(onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = if (privateBatch) androidx.compose.ui.window.SecureFlagPolicy.SecureOn
                else androidx.compose.ui.window.SecureFlagPolicy.Inherit)) {
        MaterialTheme(colorScheme = darkColorScheme(primary = draftAccent, onPrimary = if (draftAccent.luminance() > .179f) Color.Black else Color.White,
            background = Color(0xff101214), surface = Color(0xff101214), onSurface = Color.White,
            onSurfaceVariant = Color(0xffb7b9bf), outline = Color(0xff55585f))) {
        Surface(Modifier.fillMaxSize(), color = Color(0xff101214), contentColor = Color.White) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 10.dp)) {
                Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    DraftTool("Back", enabled = !busy, action = ::back) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, Modifier.size(21.dp))
                    }
                    Text("${index.coerceIn(items.indices) + 1} of ${items.size}", Modifier.weight(1f).padding(start = 3.dp),
                        style = MaterialTheme.typography.titleMedium)
                    if (offerQuality) FilledIconToggleButton(checked = originalQuality, onCheckedChange = changeQuality,
                        modifier = Modifier.size(42.dp).semantics { contentDescription = "HD original quality for all photos and videos" }, enabled = !busy,
                        colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color(0xff25282a),
                            contentColor = Color.White, checkedContainerColor = MaterialTheme.colorScheme.primary,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimary)) {
                        Text("HD", style = MaterialTheme.typography.labelLarge)
                    }
                    if (offerQuality) FilledIconToggleButton(checked = privateBatch,
                        onCheckedChange = changePrivate, enabled = !busy,
                        modifier = Modifier.size(42.dp).semantics { contentDescription = "Private for all photos and videos" },
                        colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color(0xff25282a),
                            contentColor = Color.White, checkedContainerColor = MaterialTheme.colorScheme.primary,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimary)) {
                        Icon(painterResource(R.drawable.ic_chat_private_eye), null, Modifier.size(18.dp))
                    }
                    if (video || photo) DraftTool(if (expandedPreview) "Exit expanded preview" else "Expand preview", enabled = !busy,
                        action = { expandedPreview = !expandedPreview }) {
                        Icon(painterResource(if (expandedPreview) R.drawable.ic_room_exit_fullscreen else R.drawable.ic_room_fullscreen), null, Modifier.size(21.dp))
                    }
                    Box {
                        DraftTool("Media options", enabled = !busy, action = { toolsMenu = true }) {
                            Icon(painterResource(R.drawable.ic_audio_call_more), null, Modifier.size(20.dp))
                        }
                        DropdownMenu(expanded = toolsMenu, onDismissRequest = { toolsMenu = false }) {
                            if (photo) DropdownMenuItem(text = { Text("Rotate photo") }, onClick = { toolsMenu = false; applyEdit() })
                            if (video && changedRange) DropdownMenuItem(text = { Text("Reset trim") }, onClick = { toolsMenu = false; resetTrim() })
                            DropdownMenuItem(text = { Text("Remove attachment", color = MaterialTheme.colorScheme.error) }, onClick = {
                                toolsMenu = false
                                if (items.size == 1) close() else remove(current)
                            }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(Color(0xff101214)), contentAlignment = Alignment.Center) {
                    if (photo) AsyncImage(current, "Attachment preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else if (video) key(current) { ChatViewerVideo(current, controls = true, interact = {}, toggleControls = {},
                        poster = poster, padNavigationBars = false, draftPreview = true, trimRange = range.takeIf { duration > 0 }, previewSeek = previewSeek) }
                    else Text("Attachment")
                }
                AnimatedVisibility(video && duration > 0 && !expandedPreview,
                    enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column(Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal))
                        .padding(horizontal = 6.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ChatTrimTimeline(timeline.frames, duration, range, !busy, onRangeChange = { next, edge ->
                            range = next
                            seek(if (edge == DraftTrimEdge.START) next.start else next.end.coerceAtLeast(1L) - 1L)
                        }, onSeek = ::seek, onFinish = { next, edge ->
                            range = next
                            if (edge == DraftTrimEdge.START) seek(next.start)
                        })
                    }
                }
                if (!expandedPreview) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val time = if (video && duration > 0) "${draftTrimTime(range.start)} – ${draftTrimTime(range.end)}" else null
                    val size = fileSize?.let { bytes -> if (changedRange) "≈" + Formatter.formatShortFileSize(context,
                        estimateTrimBytes(bytes, duration, range, timeline.byteBuckets, timeline.bucketMillis)) else Formatter.formatShortFileSize(context, bytes) }
                    Column(Modifier.weight(1f)) {
                        Text(listOfNotNull(time, size).joinToString(" · "), color = Color(0xffbec3c5), style = MaterialTheme.typography.labelMedium)
                        if (changedRange) Text("Estimated size", color = Color(0xffbec3c5), style = MaterialTheme.typography.labelSmall)
                    }
                    if (video && duration > 0) FilledTonalButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); applyEdit() },
                        modifier = Modifier.semantics { contentDescription = "Apply trim" }, enabled = !busy && changedRange,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp), shape = CircleShape) {
                        Icon(painterResource(R.drawable.ic_chat_trim), null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Trim")
                    }
                    if (photo) TextButton(::applyEdit, enabled = !busy) { Text("Rotate") }
                }
                OutlinedTextField(caption, { changeCaption(it.take(2000)) }, Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 7.dp),
                    placeholder = { Text("Add a caption…", style = MaterialTheme.typography.bodyMedium) },
                    textStyle = MaterialTheme.typography.bodyMedium, shape = CircleShape, maxLines = 2, enabled = !busy,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                        unfocusedBorderColor = Color.White.copy(alpha = .25f), focusedBorderColor = MaterialTheme.colorScheme.primary))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                (sendError ?: error)?.let { Text(it, Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DraftTool("Add media", enabled = !busy, action = add) { Icon(painterResource(R.drawable.ic_chat_add_media), null, Modifier.size(21.dp)) }
                if (items.size > 1) LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    itemsIndexed(items) { position, uri ->
                        val shape = RoundedCornerShape(10.dp)
                        val selected = current == uri
                        Box(Modifier.size(44.dp).clip(shape).background(Color(0xff25282a))
                            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                            .clickable(enabled = !busy) { index = position }, contentAlignment = Alignment.Center) {
                            if (remember(uri) { context.contentResolver.getType(uri)?.startsWith("image/") == true })
                                AsyncImage(uri, "Attachment ${position + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else if (selected && poster != null) androidx.compose.foundation.Image(poster!!.asImageBitmap(),
                                "Selected video", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Icon(painterResource(R.drawable.ic_camera), "Video ${position + 1}", Modifier.size(19.dp))
                        }
                    }
                }
                else Spacer(Modifier.weight(1f))
                    Button(send, enabled = !busy && !changedRange, shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (submitting) "Preparing…" else "Send")
                    }
                }
                }
            }
        }
        }
    }
}

@Composable
private fun DraftTool(label: String, enabled: Boolean, action: () -> Unit, icon: @Composable () -> Unit) {
    val haptic = LocalHapticFeedback.current
    IconButton({ haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); action() }, Modifier.size(42.dp).background(Color(0xff25282a), CircleShape)
        .semantics { contentDescription = label }, enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White), content = icon)
}

private data class DraftMediaInfo(val duration: Long = 0, val poster: Bitmap? = null, val size: Long? = null)
private data class DraftTimelineInfo(val frames: List<Bitmap> = emptyList(), val keyframes: List<Long> = emptyList(),
    val byteBuckets: LongArray = longArrayOf(), val bucketMillis: Long = 0L)

private fun readDraftMediaInfo(context: Context, uri: Uri, video: Boolean): DraftMediaInfo {
    val resolver = context.contentResolver
    val size = runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { bytes -> bytes >= 0 } else null }
    }.getOrNull() ?: runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { bytes -> bytes >= 0 } } }.getOrNull()
    if (!video) return DraftMediaInfo(size = size)
    return runCatching {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(context, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val poster = firstVideoThumbnail(retriever, 640)
            DraftMediaInfo(duration, poster, size)
        }
    }.getOrDefault(DraftMediaInfo(size = size))
}

private suspend fun readDraftTimeline(context: Context, uri: Uri, duration: Long): DraftTimelineInfo {
    val jobContext = currentCoroutineContext()
    val frames = runCatching { MediaMetadataRetriever().use { retriever ->
        retriever.setDataSource(context, uri)
        (0..7).mapNotNull { index ->
            jobContext.ensureActive()
            retriever.getScaledFrameAtTime(duration * 1000 * index / 8, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 144, 96)
        }
    } }.getOrElse { if (it is CancellationException) throw it else emptyList() }
    val bucketMillis = maxOf(100L, (duration + 4095L) / 4096L)
    val byteBuckets = LongArray(((duration + bucketMillis - 1) / bucketMillis).toInt().coerceIn(1, 4096))
    var scanned = false
    val keyframes = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val videoTrack = (0 until extractor.trackCount).lastOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return@runCatching emptyList<Long>()
            for (track in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) extractor.selectTrack(track)
            }
            buildList {
                while (extractor.sampleTrackIndex >= 0) {
                    jobContext.ensureActive()
                    val time = (extractor.sampleTime / 1000).coerceAtLeast(0)
                    val index = (time / bucketMillis).coerceIn(0L, byteBuckets.lastIndex.toLong()).toInt()
                    byteBuckets[index] += extractor.sampleSize.coerceAtLeast(0L)
                    if (extractor.sampleTrackIndex == videoTrack && extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        add(((extractor.sampleTime + 999) / 1000).coerceAtLeast(0))
                    extractor.advance()
                }
            }.distinct().sorted().also { scanned = true }
        } finally { extractor.release() }
    }.getOrElse { if (it is CancellationException) throw it else emptyList() }
    return DraftTimelineInfo(frames, keyframes, byteBuckets.takeIf { scanned && it.sum() > 0 } ?: longArrayOf(), bucketMillis)
}

private suspend fun trimChatVideo(context: Context, input: Uri, output: File, start: Long, end: Long) {
    val job = currentCoroutineContext()
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, input, null)
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            val tracks = mutableMapOf<Int, Int>()
            var capacity = 1024 * 1024
            var videoTrack = -1
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("audio/") && !mime.startsWith("video/")) continue
                if (mime.startsWith("video/")) {
                    videoTrack = index
                    if (format.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
                }
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) capacity = maxOf(capacity, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                tracks[index] = muxer.addTrack(format)
            }
            check(videoTrack >= 0)
            extractor.selectTrack(videoTrack)
            extractor.seekTo(start * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val anchor = extractor.sampleTime
            check(anchor >= 0 && anchor < end * 1000)
            for (index in tracks.keys) if (index != videoTrack) extractor.selectTrack(index)
            extractor.seekTo(anchor, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = ByteBuffer.allocate(capacity.coerceAtMost(24 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            muxer.start()
            started = true
            while (extractor.sampleTrackIndex >= 0) {
                job.ensureActive()
                val time = extractor.sampleTime
                val track = tracks.getValue(extractor.sampleTrackIndex)
                if (time in anchor until end * 1000) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, time - anchor, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(track, buffer, info)
                }
                extractor.advance()
            }
        } finally {
            try { if (started) muxer.stop() } finally { muxer.release() }
        }
    } finally { extractor.release() }
}

internal suspend fun exportChatTrim(context: Context, input: Uri, output: File, range: DraftTrimRange, copyVideo: Boolean) {
    if (copyVideo) {
        try {
            trimChatVideo(context, input, output, range.start, range.end)
            verifyDownloadedMedia(output, "video/mp4", requireAudio = false)
            return
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { output.delete() }
    }
    withLocalChatMedia(context, input) { source ->
        exportSection(context, source.path, output, MediaSection(range.start, range.end),
            Choice("chat-trim", null, "mp4", null), 160, loopback = false, localFormats = CHAT_VIDEO_FORMATS)
    }
}

@Composable
internal fun ChatTilePreview(pairing: TogetherPairing, message: PairedMessage, modifier: Modifier, supplied: File? = null,
    loadOriginal: Boolean = true, description: String? = message.attachment?.name, scale: ContentScale = ContentScale.Crop) {
    val item = message.attachment ?: return
    if (item.privateMedia) {
        PrivateMediaCover(modifier)
        return
    }
    if (item.sticker) {
        val file = supplied ?: if (loadOriginal) rememberStickerFile(pairing, message).first
            else message.stickerLocalSource()?.takeIf(File::isFile) ?: pairing.cachedAttachment(message)
        if (file != null || loadOriginal) ChatStickerImage(file, modifier)
        return
    }
    val video = item.mime.startsWith("video/")
    val transfers by pairing.chat.transferProgress.collectAsStateWithLifecycle()
    val downloads by pairing.chat.downloadStates.collectAsStateWithLifecycle()
    val state = downloads["${pairing.conversationId}:${item.id}"]
    val cached = remember(item.id, item.hash, transfers[item.id], state) { pairing.cachedAttachment(message) }
    val local by produceState<File?>(null, message.id, supplied, item.hash, cached) {
        value = supplied ?: cached
        if (value == null && loadOriginal && message.outgoing && item.isVisualMedia && item.hash != "0".repeat(64)) {
            try { value = pairing.openAttachment(message) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { }
        }
    }
    val thumbnail = remember(item) { item.previewBitmap() }
    val poster by produceState<File?>(null, item.id, item.preview, local) {
        if (item.preview != null && (video || local == null)) {
            repeat(3) { attempt ->
                try {
                    value = pairing.openPreview(message)
                    return@produceState
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: java.io.IOException) { if (attempt < 2) kotlinx.coroutines.delay(600L shl attempt) }
            }
        }
    }
    val cacheKey = "${pairing.conversationId}:${item.id}"
    val frame by produceState<Bitmap?>(null, local, video, thumbnail, cacheKey) {
        value = if (video && local != null && poster == null) withContext(Dispatchers.IO) {
            ChatThumbnailCache.get(cacheKey) ?: runCatching {
                MediaMetadataRetriever().use {
                    it.setDataSource(local!!.path)
                    firstVideoThumbnail(it, 640)
                }
            }.getOrNull()?.also { ChatThumbnailCache.put(cacheKey, it) }
        } else null
    }
    val image = frame ?: thumbnail
    val source = if (video) poster else local ?: poster
    if (source != null) AsyncImage(source, description, modifier, contentScale = scale)
    else if (image != null) androidx.compose.foundation.Image(image.asImageBitmap(), description,
        if (local == null) modifier.blur(2.dp) else modifier, contentScale = scale)
}

@Composable
internal fun PrivateMediaCover(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().blur(18.dp).background(androidx.compose.ui.graphics.Brush.radialGradient(
            listOf(colors.primary.copy(alpha = .26f), colors.surfaceVariant))))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.ic_chat_private_eye), null, Modifier.size(24.dp), colors.onSurfaceVariant)
            Text("Private", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        }
    }
}
