package com.codetic.saoreo

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun PartnerChatHeader(
    state: PairState, finish: () -> Unit, audio: () -> Unit, video: () -> Unit,
    settings: () -> Unit, canCall: Boolean, profile: () -> Unit = settings, photo: java.io.File? = null, photoRevision: Int = 0,
    selection: ChatSelectionState? = null,
    activeCall: TogetherCallState? = null, videoCall: Boolean = false, restoreCall: () -> Unit = {},
) {
    val partner = state.partner ?: return
    val colors = MaterialTheme.colorScheme
    val selecting = selection?.keys?.value?.isNotEmpty() == true
    Column {
    Box {
    val hidden = if (selecting) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier
    Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 57.dp).padding(horizontal = 8.dp).then(hidden),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(finish, Modifier.size(40.dp).background(colors.onSurface.copy(alpha = .04f), CircleShape),
            enabled = !selecting) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", Modifier.size(18.dp))
        }
        Spacer(Modifier.width(4.dp))
        Surface(onClick = profile, shape = CircleShape, color = Color.Transparent, enabled = !selecting) {
            Box(Modifier.border(1.dp, colors.primary.copy(alpha = .58f), CircleShape).padding(1.dp)) {
                PartnerAvatar(partner, 34, picture = photo, revision = photoRevision)
            }
        }
        TextButton(if (activeCall != null) restoreCall else profile, Modifier.weight(1f), enabled = !selecting,
            contentPadding = PaddingValues(horizontal = 7.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Text(partner, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, letterSpacing = 0.sp))
                val status = when {
                    !state.connected -> "Connecting…"
                    state.typing -> "Typing…"
                    state.online -> "Online"
                    state.reachableInBackground -> "Reachable"
                    else -> "Offline"
                }
                if (activeCall != null) ActiveChatCallStatus(activeCall, videoCall)
                else Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp, lineHeight = 14.sp, letterSpacing = 0.sp))
            }
        }
        Row(Modifier.background(colors.onSurface.copy(alpha = .04f), CircleShape)
            .border(1.dp, colors.onSurface.copy(alpha = .05f), CircleShape)) {
            IconButton(audio, Modifier.size(41.dp), enabled = canCall && !selecting) {
                Icon(painterResource(R.drawable.ic_call), "Audio call", Modifier.size(17.dp))
            }
            IconButton(video, Modifier.size(41.dp), enabled = canCall && !selecting) {
                Icon(painterResource(R.drawable.ic_camera), "Video call", Modifier.size(18.dp))
            }
            IconButton(settings, Modifier.size(34.dp), enabled = !selecting) {
                Icon(Icons.Outlined.MoreVert, "Conversation options", Modifier.size(18.dp))
            }
        }
    }
    if (selecting && selection != null) {
        Row(Modifier.matchParentSize().statusBarsPadding().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ChatSelectionActions(selection)
        }
    }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
    }
}

@Composable
private fun ActiveChatCallStatus(call: TogetherCallState, video: Boolean) {
    var elapsed by remember(call.connectedAtMs) { mutableLongStateOf(0L) }
    LaunchedEffect(call.connectedAtMs) {
        while (call.connectedAtMs > 0L) {
            elapsed = (android.os.SystemClock.elapsedRealtime() - call.connectedAtMs).coerceAtLeast(0L)
            kotlinx.coroutines.delay(1000)
        }
    }
    val label = if (video) "Video call" else "Audio call"
    val timer = if (call.connectedAtMs > 0L) chatMediaDuration(elapsed) else "Connecting"
    val accent = MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(if (video) R.drawable.ic_camera else R.drawable.ic_call), null, Modifier.size(12.dp), accent)
        Text("$label · $timer", color = accent, style = MaterialTheme.typography.bodySmall, maxLines = 1)
    }
}

internal class ChatSelectionState {
    val keys = mutableStateOf(emptySet<String>())
    val confirmDelete = mutableStateOf(false)
}

@Composable
private fun RowScope.ChatSelectionActions(selection: ChatSelectionState) {
    IconButton({ selection.keys.value = emptySet() }) {
        Icon(Icons.Outlined.Close, "Clear selection")
    }
    Text("${selection.keys.value.size} selected", Modifier.weight(1f),
        style = MaterialTheme.typography.titleMedium)
    IconButton({ selection.confirmDelete.value = true }) {
        Icon(Icons.Outlined.Delete, "Delete selected messages")
    }
}

private fun PairedMessage.chatKey() = "$outgoing:$id"

internal fun pairedChatTime(time: Long): String =
    DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.getDefault())
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(time))
private val messageDate = DateTimeFormatter.ofPattern("EEE, d MMM yyyy").withZone(ZoneId.systemDefault())
private fun chatDate(instant: Instant): String {
    val local = instant.atZone(ZoneId.systemDefault()).toLocalDate()
    val today = java.time.LocalDate.now()
    return when (local) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> messageDate.format(instant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PairedChatThread(pairing: TogetherPairing, modifier: Modifier = Modifier, search: Boolean = false, allowRecording: Boolean = true,
    showCallHistory: (() -> Unit)? = null, headerSelection: ChatSelectionState? = null, callSession: String? = null,
    since: Long? = null) {
    val theme by pairing.appearance.theme.collectAsStateWithLifecycle()
    PairedConversationTheme(theme) {
        key(callSession, since) {
            PairedChatContent(pairing, modifier, search, allowRecording, showCallHistory, headerSelection,
                callSession, since = since)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PairedChatContent(pairing: TogetherPairing, modifier: Modifier, search: Boolean, allowRecording: Boolean,
    showCallHistory: (() -> Unit)?, headerSelection: ChatSelectionState?, callSession: String?,
    vanishBoundary: ((Boolean) -> Unit)? = null, since: Long? = null) {
    val theme = LocalPairedTheme.current
    val pairState by pairing.state.collectAsStateWithLifecycle()
    val callHistory by pairing.chat.calls.collectAsStateWithLifecycle()
    val allMessages by pairing.chat.messages.collectAsStateWithLifecycle()
    val sessionMessages by produceState(emptyList<PairedMessage>(), callSession, allMessages) {
        if (callSession != null) value = pairing.chat.callMessages(callSession)
    }
    val messages = (if (callSession == null) allMessages else sessionMessages)
        .filter { since == null || it.time >= since }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var reply by remember { mutableStateOf<ChatReference?>(null) }
    var editing by remember { mutableStateOf<PairedMessage?>(null) }
    val selectionState = headerSelection ?: remember(pairing.conversationId) { ChatSelectionState() }
    var selection by selectionState.keys
    var confirmDelete by selectionState.confirmDelete
    var unreadAnchor by remember(pairing.conversationId) { mutableStateOf<String?>(null) }
    var unreadInitialized by remember(pairing.conversationId) { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<PairedMessage>()) }
    var sending by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<PairedMessage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun selectReply(item: PairedMessage) {
        editing = null
        reply = ChatReference(item.id, item.outgoing, item.previewLabel().take(120))
    }
    fun action(item: PairedMessage, value: ChatAction, text: String = "") {
        scope.launch {
            try {
                if (!pairing.messageAction(item, value, text)) error = "Couldn’t update this message."
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = "Couldn’t update this message." }
        }
    }
    fun toggleSelection(item: PairedMessage) {
        val key = item.chatKey()
        selection = if (key in selection) selection - key else selection + key
    }
    fun selectMessage(item: PairedMessage) {
        selection = selection + item.chatKey()
    }
    BackHandler(selection.isNotEmpty()) { selection = emptySet() }
    val recorder = remember(context) { ChatRecorder(context) }
    var liveLevels by remember { mutableStateOf(emptyList<Int>()) }
    var voiceStage by remember { mutableStateOf(VoiceStage.Idle) }
    var voiceCancelArmed by remember { mutableStateOf(false) }
    var voiceDraft by remember { mutableStateOf<RecordedNote?>(null) }
    var recordTime by remember { mutableLongStateOf(0) }
    fun startRecording(stage: VoiceStage): Boolean {
        if (!allowRecording || sending || voiceStage != VoiceStage.Idle) return false
        return try {
            recorder.start {
                voiceStage = VoiceStage.Idle
                error = "Voice recording stopped."
            }
            recordTime = 0L
            voiceStage = stage
            error = null
            true
        } catch (_: Exception) {
            error = "Couldn’t start recording."
            false
        }
    }
    fun discardRecording(feedback: Boolean = false) {
        recorder.cancel(playFeedback = feedback)
        if (voiceDraft?.file?.delete() == true && feedback) recorder.discardCue()
        voiceDraft = null
        voiceStage = VoiceStage.Idle
    }
    fun stopRecording(): RecordedNote? {
        val note = recorder.stop()
        voiceStage = VoiceStage.Idle
        return note
    }
    fun finishRecording() {
        stopRecording()?.let {
            voiceDraft = it
            voiceStage = VoiceStage.Ready
        } ?: run { error = "Record a longer voice note." }
    }
    fun sendRecording() {
        val note = voiceDraft ?: stopRecording()
        voiceDraft = null
        voiceStage = VoiceStage.Idle
        if (note == null) {
            error = "Record a longer voice note."
            return
        }
        sending = true
        error = null
        scope.launch {
            try {
                if (pairing.sendVoiceNote(note, reply, callSession)) reply = null
                else error = "Secure chat is unavailable."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: java.io.IOException) { error = failure.message ?: "Couldn’t save this voice note." }
            catch (_: Exception) { error = "Couldn’t save this voice note." }
            finally { note.file.delete(); sending = false }
        }
    }
    DisposableEffect(recorder) {
        onDispose {
            recorder.cancel()
            voiceDraft?.file?.delete()
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        error = if (granted) null else "Microphone permission is required for voice notes."
    }
    fun beginVoice(stage: VoiceStage): Boolean {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            return startRecording(stage)
        permissions.launch(Manifest.permission.RECORD_AUDIO)
        return false
    }
    val togetherActivity = androidx.activity.compose.LocalActivity.current as? TogetherActivity
    val floatingActivity = togetherActivity?.takeIf { callSession == null }
    DisposableEffect(floatingActivity) {
        onDispose { floatingActivity?.floatingChatLimitPx = null }
    }
    var privateDraft by rememberSaveable { mutableStateOf(false) }
    var attachmentDraft by rememberSaveable { mutableStateOf<ArrayList<Uri>>(arrayListOf()) }
    var attachmentCaption by rememberSaveable { mutableStateOf("") }
    var originalQuality by rememberSaveable { mutableStateOf(false) }
    var attachmentError by remember { mutableStateOf<String?>(null) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        togetherActivity?.showingExternalPicker = false
        if (uris.isNotEmpty()) attachmentDraft = ArrayList((attachmentDraft + uris).distinct())
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sharedStickers by pairing.chat.stickerLibrary.collectAsStateWithLifecycle()
    val savedStickers by pairing.savedStickerLibrary.collectAsStateWithLifecycle()
    val stickerLibrary = remember(savedStickers, sharedStickers) { savedStickers.pickerItems(sharedStickers) }
    val pickerPrefs = remember(context, pairing.conversationId) {
        ChatPickerPreferences(context, pairing.conversationId.orEmpty())
    }
    var showStickers by rememberSaveable { mutableStateOf(false) }
    var emojiTab by remember(pickerPrefs) { mutableStateOf(pickerPrefs.emojiTab) }
    var recentStickers by remember(pickerPrefs) { mutableStateOf(pickerPrefs.recent("stickers")) }
    var recentEmoji by remember(pickerPrefs) { mutableStateOf(pickerPrefs.recent("emoji")) }
    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }

    fun importStickers(uris: List<Uri> = emptyList()) {
        if (importing) return
        importing = true
        importError = null
        scope.launch {
            try { pairing.syncImportedStickers(uris) }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                importError = (failure as? java.io.IOException)?.message ?: "Couldn’t import stickers."
            } finally { importing = false }
        }
    }
    val pickStickers = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        togetherActivity?.showingExternalPicker = false
        if (uris.isNotEmpty()) importStickers(uris.take(20))
    }
    fun openStickers() {
        if (showStickers) {
            showStickers = false
        } else {
            focusManager.clearFocus()
            keyboard?.hide()
            showStickers = true
        }
    }
    LaunchedEffect(showStickers, pairing.conversationId) {
        if (showStickers) importStickers()
    }
    BackHandler(showStickers && selection.isEmpty()) { showStickers = false }

    fun openAttachments() {
        togetherActivity?.showingExternalPicker = true
        try { pickFile.launch(arrayOf("*/*")) }
        catch (_: android.content.ActivityNotFoundException) {
            togetherActivity?.showingExternalPicker = false
            error = "No file picker is available."
        }
    }
    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        togetherActivity?.showingExternalPicker = false
        if (uris.isNotEmpty()) attachmentDraft = ArrayList((attachmentDraft + uris).distinct())
    }
    fun openGallery() {
        togetherActivity?.showingExternalPicker = true
        try {
            galleryPicker.launch(androidx.activity.result.PickVisualMediaRequest(
                ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        } catch (_: android.content.ActivityNotFoundException) { openAttachments() }
    }
    var showCamera by rememberSaveable { mutableStateOf(false) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        togetherActivity?.showingExternalPicker = false
        if (granted) showCamera = true else error = "Allow camera access to take photos and videos."
    }
    fun openCamera() {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showCamera = true
        else {
            togetherActivity?.showingExternalPicker = true
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }
    if (showCamera && attachmentDraft.isEmpty()) TogetherChatCamera(
        close = { showCamera = false }, openPicker = ::openGallery,
        onPick = { showCamera = false; attachmentDraft = ArrayList((attachmentDraft + it).distinct()) },
    )
    LaunchedEffect(attachmentDraft.isNotEmpty()) { if (attachmentDraft.isNotEmpty()) showCamera = false }
    if (attachmentDraft.isNotEmpty()) ChatAttachmentDraftView(
        items = attachmentDraft, caption = attachmentCaption, changeCaption = { attachmentCaption = it },
        submitting = sending, sendError = attachmentError, originalQuality = originalQuality,
        changeQuality = { originalQuality = it; attachmentError = null },
        privateBatch = privateDraft,
        changePrivate = { privateDraft = it },
        add = ::openGallery, remove = {
            attachmentDraft = ArrayList(attachmentDraft - it)
        },
        replace = { old, new ->
            attachmentDraft = ArrayList(attachmentDraft.map { if (it == old) new else it })
        },
        close = { attachmentDraft = arrayListOf(); privateDraft = false; attachmentCaption = ""; originalQuality = false; attachmentError = null },
        send = {
            val chosen = attachmentDraft.toList()
            val album = if (chosen.size > 1) java.util.UUID.randomUUID().toString().replace("-", "") else null
            val sendOriginal = originalQuality
            val privateItems = if (privateDraft) chosen.toSet() else emptySet()
            sending = true
            attachmentError = null
            scope.launch {
                try {
                    val overLimit = withContext(Dispatchers.IO) {
                        chosen.firstNotNullOfOrNull { uri ->
                            val size = chatMediaSize(context, uri) ?: return@firstNotNullOfOrNull null
                            val hdVideo = sendOriginal && context.contentResolver.getType(uri)?.startsWith("video/") == true
                            when {
                                hdVideo && size > CHAT_HD_VIDEO_MAX -> "HD video can be up to 1 GB. Choose Normal or trim the video."
                                size > CHAT_ATTACHMENT_MAX -> "Files can be up to 2 GB each."
                                else -> null
                            }
                        }
                    }
                    if (overLimit != null) attachmentError = overLimit
                    else if (pairing.sendAlbum(chosen, reply, attachmentCaption, album, callSession, sendOriginal, privateItems)) {
                        attachmentDraft = arrayListOf()
                        privateDraft = false
                        attachmentCaption = ""
                        originalQuality = false
                        reply = null
                    } else attachmentError = "Secure chat is unavailable. Try again."
                } catch (cancel: CancellationException) { throw cancel }
                catch (failure: java.io.IOException) {
                    attachmentError = failure.message ?: "Couldn’t queue this attachment. Try again."
                } catch (_: Exception) {
                    attachmentError = "Couldn’t read this attachment. Try choosing it again."
                } finally {
                    sending = false
                }
            }
        },
    )
    LaunchedEffect(messages, query, search) {
        if (search && query.isNotBlank()) {
            delay(160)
            results = pairing.chat.search(query)
        } else results = emptyList()
    }
    val searching = search && query.isNotBlank()
    val shown = if (searching) results else if (showCallHistory == null) messages else
        remember(messages, callHistory) {
            (messages + callHistory.map { call ->
                PairedMessage(call.id, call.title, !call.incoming, call.time, 0, call = call)
            }).sortedBy { it.time }
        }
    val list = rememberLazyListState()
    LaunchedEffect(list, vanishBoundary, selectionState, search) {
        snapshotFlow { !list.canScrollForward && selection.isEmpty() && !search && reply == null && editing == null }
            .collect { vanishBoundary?.invoke(it) }
    }
    val originals = remember(messages) { messages.associateBy { it.chatKey() } }
    val mediaGallery = remember(shown) { shown.filter { it.attachment?.isVisualMedia == true } }
    val albums = remember(shown) {
        shown.filter { !it.deleted && it.attachment?.isVisualMedia == true && it.attachment.album != null }
            .groupBy { it.outgoing to it.attachment?.album }
            .mapValues { (_, group) -> group.sortedWith(compareBy({ it.attachment?.albumIndex ?: Int.MAX_VALUE }, { it.time })) }
    }
    var lastId by remember { mutableStateOf<String?>(null) }
    var anchored by remember { mutableStateOf(false) }
    var jumpTarget by remember { mutableStateOf<ChatReference?>(null) }
    var highlighted by remember { mutableStateOf<String?>(null) }
    fun openReply(reference: ChatReference) {
        scope.launch {
            if (pairing.chat.revealReplyOriginal(reference)) {
                query = ""
                jumpTarget = reference
            } else {
                error = "Original message is unavailable."
            }
        }
    }
    LaunchedEffect(jumpTarget, shown, searching) {
        val target = jumpTarget ?: return@LaunchedEffect
        if (searching) return@LaunchedEffect
        val original = shown.firstOrNull { it.id == target.id && it.outgoing == target.outgoing }
            ?: return@LaunchedEffect
        val first = albums[original.outgoing to original.attachment?.album]?.firstOrNull() ?: original
        anchored = false
        list.scrollToItem(shown.indexOf(first) + 1)
        lastId = shown.lastOrNull()?.id
        highlighted = first.chatKey()
        jumpTarget = null
    }
    LaunchedEffect(highlighted) {
        if (highlighted != null) {
            delay(1500)
            highlighted = null
        }
    }
    LaunchedEffect(messages) {
        if (!unreadInitialized && messages.isNotEmpty()) {
            unreadAnchor = messages.firstOrNull { it.call == null && !it.outgoing && !it.seen }?.id
            unreadInitialized = true
        }
    }
    var newMessages by remember { mutableIntStateOf(0) }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val latestDragging by rememberUpdatedState(dragging)
    val tolerance = with(LocalDensity.current) { 48.dp.roundToPx() }
    LaunchedEffect(list, tolerance) {
        snapshotFlow {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            Triple(info.totalItemsCount, info.viewportEndOffset, last?.let { it.index to (it.offset + it.size) })
        }.collect { (count, end, last) ->
            val near = last != null && chatNearBottom(count, last.first, last.second, end, tolerance)
            if (latestDragging || list.isScrollInProgress && !anchored) anchored = near
            if (!list.canScrollForward) { anchored = true; newMessages = 0 }
            if (anchored && !latestDragging && !list.isScrollInProgress && count > 0 && list.canScrollForward)
                list.scrollToItem(count - 1)
        }
    }
    LaunchedEffect(shown.lastOrNull()?.id, searching) {
        if (searching || shown.isEmpty() || jumpTarget != null) return@LaunchedEffect
        val newLast = shown.last()
        val keepAtBottom = lastId == null || anchored
        if (lastId == null) {
            val firstUnread = shown.indexOfFirst { it.call == null && !it.outgoing && !it.seen }
            anchored = firstUnread < 0
            list.scrollToItem(if (firstUnread < 0) shown.size + 1 else firstUnread + 1)
        } else if (keepAtBottom) { list.scrollToItem(shown.size + 1); newMessages = 0 }
        else {
            val previous = shown.indexOfFirst { it.id == lastId }
            if (previous >= 0) newMessages += shown.drop(previous + 1).count { !it.outgoing && it.call == null }
        }
        lastId = newLast.id
    }
    val byKey = remember(shown) { shown.filter { !it.outgoing && it.call == null }.associateBy { "false:${it.id}" } }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val viewingToken = remember { Any() }
    val view = androidx.compose.ui.platform.LocalView.current
    var windowFocused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    DisposableEffect(view) {
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { windowFocused = it }
        val observer = view.viewTreeObserver
        observer.addOnWindowFocusChangeListener(listener)
        onDispose { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener) }
    }
    val chatVisible = windowFocused && lifecycleState == androidx.lifecycle.Lifecycle.State.RESUMED
    DisposableEffect(viewingToken, chatVisible, anchored, searching, callSession) {
        pairing.chatVisible(viewingToken, chatVisible && anchored && !searching && callSession == null)
        onDispose { pairing.chatVisible(viewingToken, false) }
    }
    val recording = voiceStage == VoiceStage.Held || voiceStage == VoiceStage.Locked
    LaunchedEffect(recording, allowRecording, lifecycleState) {
        if (!recording) return@LaunchedEffect
        if (!allowRecording || lifecycleState != androidx.lifecycle.Lifecycle.State.RESUMED) {
            discardRecording()
            return@LaunchedEffect
        }
        while (recordTime < 300_000) {
            delay(50)
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
                runCatching { recorder.sample() }.isFailure) {
                discardRecording()
                error = "Microphone is unavailable."
                return@LaunchedEffect
            }
            liveLevels = recorder.liveLevels()
            recordTime = recorder.elapsed
        }
        finishRecording()
    }
    LaunchedEffect(list, byKey, chatVisible) {
        if (chatVisible) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key } }.distinctUntilChanged().collect { keys ->
                val visible = keys.flatMap { key ->
                    val item = byKey[key] ?: return@flatMap emptyList()
                    val album = item.attachment?.album
                    if (album == null || item.attachment.isVisualMedia != true) listOf(item.id)
                    else byKey.values.filter { it.attachment?.album == album && it.attachment.isVisualMedia }.map { it.id }
                }
                if (visible.isNotEmpty()) pairing.markMessagesRead(visible)
            }
        }
    }
    Box(modifier.fillMaxWidth()) {
    ConversationBackdrop(pairing, Modifier.matchParentSize())
    Column(Modifier.fillMaxSize()) {
        if (search) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(8.dp),
            label = { Text("Search conversation") }, singleLine = true)
        val messageBounds = if (floatingActivity == null) Modifier else Modifier.onGloballyPositioned {
            floatingActivity.floatingChatLimitPx = it.boundsInRoot().bottom
        }
        val dismissPickerOnTap = if (!showStickers) Modifier else Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        event.changes.count { it.pressed } > 1) return@awaitEachGesture
                    if (!change.pressed) {
                        showStickers = false
                        return@awaitEachGesture
                    }
                } while (true)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().then(messageBounds).then(dismissPickerOnTap)) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = "older") {
                if (!searching && (messages.size >= 80 || callHistory.size >= 80)) TextButton({ scope.launch {
                    pairing.chat.older()
                    if (showCallHistory != null) pairing.chat.olderCalls()
                } }) { Text("Load older messages") }
            }
            itemsIndexed(shown, key = { _, item -> item.chatKey() }) { index, item ->
                val albumItems = albums[item.outgoing to item.attachment?.album].orEmpty()
                val itemKey = item.chatKey()
                val grouped = albumItems.size > 1 || item.attachment?.albumCount?.let { it > 1 } == true
                if (grouped && albumItems.isNotEmpty() && itemKey != albumItems.minBy { it.time }.chatKey()) return@itemsIndexed
                val date = chatDate(Instant.ofEpochMilli(item.time))
                if (index == 0 || chatDate(Instant.ofEpochMilli(shown[index - 1].time)) != date) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .07f))) {
                            Text(date, Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 12.sp, letterSpacing = 0.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
                    }
                }
                if (grouped && albumItems.isNotEmpty()) {
                    val keys = albumItems.map { it.chatKey() }.toSet()
                    val marked = keys.all { it in selection }
                    val selecting = selection.isNotEmpty()
                    fun toggleAlbum() { selection = if (marked) selection - keys else selection + keys }
                    fun selectAlbum() { selection = selection + keys }
                    ChatSelectionRow(item.outgoing, marked, highlighted == itemKey,
                        onHold = ::selectAlbum, onToggle = if (selecting) ::toggleAlbum else null) {
                        ChatAlbum(pairing, albumItems, item.outgoing, selecting,
                            select = ::toggleAlbum, hold = ::selectAlbum, quote = {
                                item.reply?.let { reference ->
                                    ChatReplyPreview(pairing, reference, originals["${reference.outgoing}:${reference.id}"],
                                        pairState.partner, Modifier.fillMaxWidth().padding(5.dp),
                                        onOpen = if (selection.isEmpty()) { { openReply(reference) } } else null,
                                        onSelect = ::selectAlbum)
                                }
                            })
                    }
                    return@itemsIndexed
                }
                if (item.call != null) {
                    ChatSelectionRow(item.outgoing, itemKey in selection, highlighted == itemKey,
                        onHold = { selectMessage(item) }, onToggle = if (selection.isNotEmpty()) { { toggleSelection(item) } } else null) {
                        ChatCallCard(item.call, pairState.partner,
                            if (selection.isEmpty()) showCallHistory ?: {} else { { toggleSelection(item) } },
                            { selectMessage(item) })
                    }
                    return@itemsIndexed
                }
                if (!item.outgoing && item.id == unreadAnchor && !searching) {
                    Text("Unread messages", Modifier.fillMaxWidth().padding(6.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                val bubbleRadius = (theme.shape.radius * .78f).dp
                val marked = itemKey in selection
                val visual = item.attachment?.isVisualMedia == true
                val voice = item.attachment?.voice == true
                val sticker = item.attachment?.sticker == true
                val colors = MaterialTheme.colorScheme
                val tones = premiumChatColors(item.outgoing)
                val caption = visual && item.hasMediaCaption
                var voicePlaying by remember(itemKey) { mutableStateOf(false) }
                val bubbleColor = when {
                    voice -> tones.voiceSurface
                    caption -> tones.captionSurface
                    item.outgoing -> Color(theme.bubble)
                    else -> colors.surfaceVariant
                }
                val lightBubble = bubbleColor.luminance() > .43f
                var drag by remember { mutableFloatStateOf(0f) }
                val swipe = if (item.deleted || selection.isNotEmpty()) Modifier else Modifier.pointerInput(item) {
                    val threshold = 58.dp.toPx()
                    detectHorizontalDragGestures(onDragEnd = {
                        if (drag >= threshold) selectReply(item)
                        drag = 0f
                    }, onDragCancel = { drag = 0f }) { change, amount ->
                        change.consume()
                        drag = (drag + amount).coerceIn(0f, 78.dp.toPx())
                    }
                }
                ChatSelectionRow(item.outgoing, marked, highlighted == itemKey, reserveSelectionSpace = !voice,
                    transparentArtwork = sticker, onHold = { selectMessage(item) },
                    onToggle = if (selection.isNotEmpty()) { { toggleSelection(item) } } else null) {
                    Column(horizontalAlignment = if (item.outgoing) Alignment.End else Alignment.Start) {
                    Surface(Modifier.widthIn(max = if (item.attachment == null) 340.dp else 280.dp).then(swipe).offset { IntOffset(drag.roundToInt(), 0) }
                        .then(if (selection.isNotEmpty()) Modifier else Modifier.combinedClickable(onClick = {
                            if (!voice && item.status in setOf(-1, -3)) pairing.retryMessage(item.id)
                        }, onDoubleClick = if (item.deleted) null else { {
                            action(item, ChatAction.REACT, if (item.ownReaction == "👍") "" else "👍")
                        } }, onLongClick = { selectMessage(item) })),
                        border = if (sticker) null else BorderStroke(1.dp, when {
                            voicePlaying -> tones.waveformActive.copy(alpha = .65f)
                            voice || caption -> tones.outline
                            item.outgoing && lightBubble -> Color.White.copy(alpha = .27f)
                            else -> colors.onSurface.copy(alpha = .07f)
                        }),
                        shape = if (sticker) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(
                            topStart = bubbleRadius, topEnd = bubbleRadius,
                            bottomStart = bubbleRadius,
                            bottomEnd = bubbleRadius,
                        ),
                        color = if (sticker) Color.Transparent else bubbleColor,
                        contentColor = if (voice || caption) tones.text
                            else if (!item.outgoing) colors.onSurface
                            else if (Color(theme.bubble).luminance() > 0.43f) Color(0xff141a0a) else Color.White) {
                        val highlight = if (item.outgoing && !lightBubble) .04f else .11f
                        val gradient = if (voice || caption || sticker) Modifier else Modifier.background(Brush.verticalGradient(listOf(
                            Color.White.copy(alpha = highlight), Color.Transparent, Color.Black.copy(alpha = .08f),
                        )))
                        Column(gradient.then(when {
                            visual -> Modifier
                            voice -> Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            else -> Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        })) {
                            item.reply?.let { reference ->
                                ChatReplyPreview(pairing, reference, originals["${reference.outgoing}:${reference.id}"],
                                    pairState.partner, Modifier
                                        .then(if (visual) Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
                                            else Modifier.padding(bottom = 4.dp)),
                                    onOpen = if (selection.isEmpty()) { { openReply(reference) } } else null,
                                    onSelect = { selectMessage(item) })
                            }
                            if (item.attachment == null) {
                                val stacked = item.body.length > 34 || '\n' in item.body
                                val body: @Composable (Modifier) -> Unit = { textModifier ->
                                    ChatLongMessage(item.body,
                                        MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp,
                                            letterSpacing = 0.sp, fontStyle = if (item.deleted)
                                                androidx.compose.ui.text.font.FontStyle.Italic else null),
                                        colors.primary, bubbleColor, textModifier,
                                        interactive = selection.isEmpty() && !item.deleted, collapse = !search,
                                        onSelect = { selectMessage(item) },
                                        onReact = { action(item, ChatAction.REACT, if (item.ownReaction == "👍") "" else "👍") },
                                        onExpansion = { anchored = false })
                                }
                                if (stacked) Column {
                                    body(Modifier)
                                    Box(Modifier.align(Alignment.End).padding(top = 3.dp)) {
                                        ChatMessageMetadata(item, bubbleColor, LocalContentColor.current)
                                    }
                                } else Row(verticalAlignment = Alignment.Bottom,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    body(Modifier.weight(1f, fill = false))
                                    ChatMessageMetadata(item, bubbleColor, LocalContentColor.current)
                                }
                            }
                            else ChatAttachmentBubble(pairing, item, compact = true, interactive = selection.isEmpty(),
                                gallery = mediaGallery, onSelect = { selectMessage(item) },
                                onVoicePlayingChanged = { voicePlaying = it },
                                visualCaption = if (caption) {
                                    {
                                        ChatMediaCaption(item, Modifier.fillMaxWidth(), interactive = selection.isEmpty(),
                                            collapse = !search, onSelect = { selectMessage(item) }, onExpansion = { anchored = false })
                                    }
                                } else null,
                                mediaFooter = if (visual && !caption) {
                                    { ChatMessageMetadata(item, Color(0xff17171a), Color.White) }
                                } else null)
                            if (!caption && item.hasMediaCaption) {
                                ChatLongMessage(item.body, MaterialTheme.typography.bodyMedium, colors.primary, bubbleColor,
                                    Modifier.padding(horizontal = if (visual) 9.dp else 0.dp, vertical = 4.dp),
                                    interactive = selection.isEmpty(), collapse = !search, onSelect = { selectMessage(item) },
                                    onExpansion = { anchored = false })
                            }
                            if (!visual && !voice && !sticker && item.attachment != null) Box(Modifier.align(Alignment.End)) {
                                ChatMessageMetadata(item, bubbleColor, LocalContentColor.current)
                            }
                        }
                    }
                    if (item.reactions.isNotEmpty()) ChatReactionBadge(item.reactions, item.ownReaction != null,
                        onClick = { toggleSelection(item) })
                    }
                }
            }
            item(key = "chat-bottom-anchor") { Spacer(Modifier.height(1.dp)) }
        }
        if (!searching && list.canScrollForward && selection.isEmpty()) {
            BadgedBox(modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 9.dp),
                badge = { if (newMessages > 0) Badge { Text(if (newMessages > 99) "99+" else newMessages.toString()) } }) {
                SmallFloatingActionButton(
                    onClick = { scope.launch { anchored = true; list.scrollToItem(shown.size + 1); newMessages = 0 } },
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Icon(painterResource(R.drawable.ic_chat_down), "Jump to latest", Modifier.size(18.dp))
                }
            }
        }
        }
        error?.let { Text(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error) }
        val reactionTarget = if (selection.size == 1)
            shown.firstOrNull { it.chatKey() in selection && !it.deleted && it.call == null }
        else null
        editing?.let { item ->
            ListItem(headlineContent = { Text("Edit message") },
                supportingContent = { Text(item.body, maxLines = 1) },
                trailingContent = { TextButton({ draft = TextFieldValue(); editing = null }) { Text("Cancel") } })
        }
        reply?.let { reference ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ChatReplyPreview(pairing, reference, originals["${reference.outgoing}:${reference.id}"],
                    pairState.partner, Modifier.weight(1f), onOpen = { openReply(reference) })
                IconButton({ reply = null }) { Icon(Icons.Outlined.Close, "Cancel reply") }
            }
        }
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)
                    .then(if (reactionTarget == null) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}),
                verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    // Keep the focused field composed so recording gestures do not move the keyboard.
                    ChatMessageField(draft, {
                        if (voiceStage == VoiceStage.Idle) {
                            if (it.text.length <= 2000) {
                                if (draft.text != it.text && it.text.isNotBlank()) pairing.typing()
                                draft = it
                            }
                        }
                    }, ::openCamera, Modifier.fillMaxWidth().graphicsLayer {
                        alpha = if (voiceStage == VoiceStage.Idle) 1f else 0f
                    }, openAttachments = ::openAttachments, openStickers = ::openStickers,
                        onFieldFocus = { showStickers = false }, pickerOpen = showStickers,
                        mediaEnabled = voiceStage == VoiceStage.Idle && !sending && editing == null && reactionTarget == null,
                        textEnabled = reactionTarget == null)
                    if (voiceStage != VoiceStage.Idle) ChatRecordingBar(voiceStage, voiceDraft?.duration ?: recordTime,
                        liveLevels, { discardRecording(feedback = true) }, Modifier.fillMaxWidth(), cancelArmed = voiceCancelArmed)
                }

                if (voiceStage == VoiceStage.Idle && draft.text.isNotBlank()) FilledIconButton({
                    val text = draft.text
                    sending = true
                    scope.launch {
                        try {
                            val target = editing
                            val sent = if (target == null) pairing.sendMessage(text, reply, callSession)
                                else pairing.messageAction(target, ChatAction.EDIT, text)
                            if (sent) {
                                if (draft.text == text) draft = TextFieldValue()
                                editing = null
                                reply = null
                                error = null
                            } else error = "Secure chat unavailable. Connect to the updated Together server."
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "Couldn’t save the message. Try again." }
                        finally { sending = false }
                    }
                }, Modifier.size(44.dp), enabled = !sending && reactionTarget == null, colors = chatComposerActionColors()) {
                    Icon(Icons.AutoMirrored.Outlined.Send, "Send message", Modifier.size(17.dp))
                } else ChatVoiceControls(voiceStage, allowRecording && !sending && editing == null && reactionTarget == null,
                    press = { beginVoice(VoiceStage.Held) },
                    release = {
                        if (voiceStage == VoiceStage.Held) {
                            if (recorder.elapsed < 250) discardRecording() else sendRecording()
                            TogetherVibration.recordingReleased(context)
                        }
                    },
                    cancelHold = {
                        if (voiceStage == VoiceStage.Held) {
                            discardRecording(feedback = true)
                            TogetherVibration.recordingReleased(context)
                        }
                    },
                    lock = { if (voiceStage == VoiceStage.Held) voiceStage = VoiceStage.Locked },
                    accessibleStart = { beginVoice(VoiceStage.Locked) },
                    send = ::sendRecording,
                    cancelGesture = { voiceCancelArmed = it },
                )
            }
            if (reactionTarget != null) {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                    ChatReactionBar(reactionTarget.ownReaction) { value ->
                        action(reactionTarget, ChatAction.REACT, if (reactionTarget.ownReaction == value) "" else value)
                        selection = emptySet()
                    }
                }
            }
        }
        if (showStickers && selection.isEmpty() && voiceStage == VoiceStage.Idle && editing == null) {
            ChatExpressionPicker(
                emojiTab, { emojiTab = it; pickerPrefs.emojiTab = it },
                stickerLibrary, recentStickers, recentEmoji, importing, importError,
                onImport = {
                    togetherActivity?.showingExternalPicker = true
                    try { pickStickers.launch(arrayOf("image/png", "image/webp", "image/gif", "image/jpeg", "application/zip", "application/octet-stream")) }
                    catch (_: android.content.ActivityNotFoundException) {
                        togetherActivity?.showingExternalPicker = false
                        importError = "No file picker is available."
                    }
                },
                onSticker = { stickerItem ->
                    val reference = reply
                    showStickers = false
                    scope.launch {
                        try {
                            if (pairing.sendSticker(stickerItem, reference, callSession)) {
                                recentStickers = pickerPrefs.used("stickers", stickerItem.id)
                                if (reply == reference) reply = null
                                error = null
                            } else error = "Secure chat is unavailable."
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { error = "Couldn’t send the sticker. Try again." }
                    }
                },
                onDelete = { stickerIds ->
                    scope.launch {
                        try { pairing.removeSavedStickers(stickerIds) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { importError = "Couldn’t delete this sticker." }
                    }
                },
                onEmoji = { emoji ->
                    val from = draft.selection.min
                    val to = draft.selection.max
                    val next = draft.text.replaceRange(from, to, emoji)
                    if (next.length <= 2000) {
                        draft = TextFieldValue(next, TextRange(from + emoji.length))
                        recentEmoji = pickerPrefs.used("emoji", emoji)
                        pairing.typing()
                    }
                }, pairing = pairing,
            )
        }
    }
    if (headerSelection == null && selection.isNotEmpty()) {
        Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth().zIndex(1f)) {
            Row(Modifier.height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ChatSelectionActions(selectionState)
            }
        }
    }
    }
    selected?.let { item ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text("Message") }, text = {
            Column {
                if (!item.deleted) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (emojiValue in chatReactions) {
                            AssistChip(onClick = {
                                action(item, ChatAction.REACT, if (item.ownReaction == emojiValue) "" else emojiValue)
                                selected = null
                            }, label = { Text(emojiValue) })
                        }
                    }
                    TextButton({ selectReply(item); selected = null }) { Text("Reply") }
                    if (item.attachment == null) TextButton({
                        clipboard.setText(AnnotatedString(item.body))
                        selected = null
                    }) { Text("Copy") }
                    if (item.outgoing && item.attachment == null) TextButton({
                        editing = item
                        draft = TextFieldValue(item.body, TextRange(item.body.length))
                        reply = null
                        selected = null
                    }) { Text("Edit") }
                    if (item.outgoing) TextButton({ confirmDelete = true }) { Text("Delete for everyone") }
                }
                TextButton({
                    scope.launch { pairing.hideMessages(listOf(item)) }
                    selected = null
                }) { Text("Delete for me") }
                TextButton({ toggleSelection(item); selected = null }) { Text("Select messages") }
            }
        }, confirmButton = { TextButton({ selected = null }) { Text("Close") } })
    }
    if (confirmDelete) {
        val items = selected?.let(::listOf) ?: shown.filter { "${it.outgoing}:${it.id}" in selection }
        val canDeleteForEveryone = items.isNotEmpty() && items.all { it.outgoing && !it.deleted && it.call == null }
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${items.size} message${if (items.size == 1) "" else "s"}?") },
            text = {
                Column {
                    TextButton({
                        scope.launch { pairing.hideMessages(items) }
                        selection = emptySet()
                        selected = null
                        confirmDelete = false
                    }) { Text("Delete for me") }
                    if (canDeleteForEveryone) TextButton({
                        scope.launch {
                            for (item in items) {
                                try {
                                    if (!pairing.messageAction(item, ChatAction.DELETE)) error = "Couldn’t delete every message."
                                } catch (cancel: CancellationException) { throw cancel }
                                catch (_: Exception) { error = "Couldn’t delete every message." }
                            }
                        }
                        selection = emptySet()
                        selected = null
                        confirmDelete = false
                    }) { Text("Delete for everyone") }
                }
            },
            confirmButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
    }
}

@Composable
private fun ChatSelectionRow(outgoing: Boolean, marked: Boolean, highlighted: Boolean,
    reserveSelectionSpace: Boolean = true, transparentArtwork: Boolean = false, onHold: (() -> Unit)? = null, onToggle: (() -> Unit)? = null,
    content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val leading = if (outgoing) Alignment.CenterStart else Alignment.CenterEnd
    val shading = when {
        marked -> Color.Gray.copy(alpha = .24f)
        highlighted -> colors.primary.copy(alpha = .24f)
        else -> Color.Transparent
    }
    val currentHold by rememberUpdatedState(onHold)
    val hold = if (onHold == null) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val held = withTimeoutOrNull(maxOf(550L, viewConfiguration.longPressTimeoutMillis)) {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                    if (!change.pressed || event.changes.count { it.pressed } > 1 ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        return@withTimeoutOrNull false
                    }
                } while (true)
            }
            if (held == null) {
                currentHold?.invoke()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
    val shape = RoundedCornerShape(13.dp)
    val highlight = if (transparentArtwork) {
        if (marked || highlighted) Modifier.border(1.dp, colors.primary, shape) else Modifier
    } else Modifier.background(shading, shape)
    Box(Modifier.fillMaxWidth().then(highlight).then(hold)
        .then(if (onToggle == null) Modifier else Modifier.clickable(onClick = onToggle))
        .semantics { selected = marked }) {
        val selectionSpace = if (reserveSelectionSpace || marked) 32.dp else 0.dp
        Box(Modifier.fillMaxWidth().padding(start = if (outgoing) selectionSpace else 0.dp,
            end = if (outgoing) 0.dp else selectionSpace),
            contentAlignment = if (outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
            content()
        }
        if (marked) ChatSelectionCheck(Modifier.align(leading).padding(horizontal = 5.dp))
    }
}

@Composable
private fun ChatSelectionCheck(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.size(21.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Check, null, Modifier.size(15.dp), tint = colors.onPrimary)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatReplyPreview(
    pairing: TogetherPairing,
    reference: ChatReference,
    loadedOriginal: PairedMessage?,
    partner: String?,
    modifier: Modifier = Modifier,
    onOpen: (() -> Unit)?,
    onSelect: (() -> Unit)? = null,
) {
    val storedOriginal by produceState<PairedMessage?>(null, reference, loadedOriginal, pairing.conversationId) {
        value = if (loadedOriginal == null) pairing.chat.replyOriginal(reference) else null
    }
    val original = loadedOriginal ?: storedOriginal
    val item = original?.attachment
    val video = item?.mime?.startsWith("video/") == true
    val visual = item?.isVisualMedia == true
    val voice = item?.voice == true
    val colors = MaterialTheme.colorScheme
    val sender = if (reference.outgoing) "You" else partner ?: "Partner"
    val foreground = colors.onSurfaceVariant
    val shape = RoundedCornerShape(9.dp)
    val open = if (onOpen == null) Modifier else Modifier.combinedClickable(
        onClick = onOpen, onClickLabel = "Go to original message", onLongClick = onSelect,
    )
    Row(modifier.then(if (item != null) Modifier.width(240.dp) else Modifier.widthIn(max = 240.dp))
        .heightIn(min = 39.dp).clip(shape).background(colors.surfaceVariant).drawBehind {
            val stripe = 3.dp.toPx()
            val x = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - stripe
            drawRect(colors.primary, Offset(x, 0f), androidx.compose.ui.geometry.Size(stripe, size.height))
        }.then(open),
        verticalAlignment = Alignment.CenterVertically) {
            Column((if (visual) Modifier.weight(1f) else Modifier)
                .padding(start = 10.dp, end = 7.dp, top = 4.dp, bottom = 4.dp)
                .then(if (item != null && !visual) Modifier.fillMaxWidth() else Modifier)) {
                Text(sender, color = colors.primary, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (item != null && (visual || voice)) {
                        val glyph = when {
                            voice -> R.drawable.ic_mic
                            video -> R.drawable.ic_camera
                            else -> R.drawable.ic_chat_photo
                        }
                        Icon(painterResource(glyph), if (voice) "Voice note" else null, Modifier.size(15.dp), foreground)
                    }
                    if (voice && item != null) {
                        ChatWaveform(item.waveform, foreground, Modifier.weight(1f)
                            .semantics { contentDescription = "Voice note waveform" })
                        Text(chatMediaDuration(item.duration), color = foreground, style = MaterialTheme.typography.labelSmall)
                    } else {
                        val preview = when {
                            original?.deleted == true -> "Message deleted"
                            video && item != null && item.duration > 0 -> "Video · ${chatMediaDuration(item.duration)}"
                            original != null -> original.previewLabel()
                            else -> "Original message unavailable"
                        }
                        Text(preview, color = foreground, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        if (visual && original != null) {
            val sticker = item?.sticker == true
            Box(Modifier.size(60.dp, 43.dp).clip(shape)
                .then(if (sticker) Modifier else Modifier.background(colors.surface)), contentAlignment = Alignment.Center) {
                if (!video && !sticker) Icon(painterResource(R.drawable.ic_chat_photo), null, Modifier.size(17.dp), foreground)
                ChatTilePreview(pairing, original, Modifier.fillMaxSize(), loadOriginal = false,
                    description = if (video) "Video thumbnail" else "Photo thumbnail")
                if (video) Box(Modifier.size(22.dp).background(Color.Black.copy(alpha = .58f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_media_play), null, Modifier.size(11.dp), Color.White)
                }
            }
        }
    }
}


@Composable
internal fun ChatMessageField(value: String, change: (String) -> Unit, openCamera: () -> Unit, modifier: Modifier,
    openAttachments: (() -> Unit)? = null, mediaEnabled: Boolean = true) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    ChatMessageField(field.copy(text = value), { field = it; change(it.text) }, openCamera, modifier,
        openAttachments = openAttachments, mediaEnabled = mediaEnabled)
}

@Composable
private fun ChatMessageField(value: TextFieldValue, change: (TextFieldValue) -> Unit, openCamera: () -> Unit,
    modifier: Modifier, openAttachments: (() -> Unit)? = null, openStickers: (() -> Unit)? = null,
    mediaEnabled: Boolean = true, onFieldFocus: () -> Unit = {}, pickerOpen: Boolean = false,
    textEnabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val tones = premiumChatColors()
    val fieldStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, letterSpacing = 0.sp)
    Surface(modifier, shape = RoundedCornerShape(22.dp), color = tones.composerSurface,
        border = BorderStroke(1.dp, tones.outline)) {
        Row(Modifier.heightIn(min = 44.dp).padding(start = if (openStickers == null) 13.dp else 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (openStickers != null) IconButton(openStickers, Modifier.size(44.dp), enabled = mediaEnabled) {
                Icon(painterResource(if (pickerOpen) R.drawable.ic_close_picker else R.drawable.ic_chat_sticker),
                    if (pickerOpen) "Close sticker and emoji picker" else "Stickers and emoji",
                    Modifier.size(20.dp), tones.controlTint)
            }
            BasicTextField(value, change, Modifier.weight(1f).padding(vertical = 6.dp)
                .onFocusChanged { if (it.isFocused) onFieldFocus() }
                .semantics { contentDescription = "Message" },
                enabled = textEnabled, textStyle = fieldStyle.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary), maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { input ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        if (value.text.isEmpty()) Text("Message", color = tones.metadata,
                            style = fieldStyle)
                        input()
                    }
                })
            if (openAttachments != null) IconButton(openAttachments, Modifier.size(44.dp), enabled = mediaEnabled) {
                Icon(painterResource(R.drawable.ic_chat_attachment), "Attach files", Modifier.size(20.dp), tones.controlTint)
            }
            IconButton(openCamera, Modifier.size(44.dp), enabled = mediaEnabled) {
                Icon(painterResource(R.drawable.ic_chat_photo), "Camera", Modifier.size(20.dp), tones.controlTint)
            }
        }
    }
}

@Composable
internal fun chatComposerActionColors(): IconButtonColors {
    val tones = premiumChatColors()
    return IconButtonDefaults.filledIconButtonColors(containerColor = tones.composerAction, contentColor = tones.composerActionTint)
}

private val PairedMessage.hasMediaCaption: Boolean
    get() = attachment?.let { !it.voice && !it.sticker && body.isNotBlank() && body != it.name } == true

@Composable
internal fun ChatReactionBar(selected: String?, react: (String) -> Unit) {
    val tones = premiumChatColors()
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(22.dp), color = tones.composerSurface, border = BorderStroke(1.dp, tones.outline)) {
            Row(Modifier.padding(horizontal = 3.dp, vertical = 2.dp).horizontalScroll(rememberScrollState())) {
                for (emoji in chatReactions) {
                    IconButton({ react(emoji) }, Modifier.size(42.dp).clip(CircleShape)
                        .background(if (selected == emoji) tones.controlActive else Color.Transparent)) {
                        Text(emoji, fontSize = 22.sp, modifier = Modifier.semantics {
                            contentDescription = if (selected == emoji) "Remove $emoji reaction" else "React $emoji"
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatReactionBadge(reactions: List<String>, reacted: Boolean, onClick: () -> Unit) {
    val tones = premiumChatColors()
    val grouped = reactions.groupingBy { it }.eachCount()
    Surface(Modifier.padding(top = 2.dp, start = 5.dp, end = 5.dp)
        .clip(CircleShape).clickable(onClickLabel = "Message reactions", onClick = onClick),
        shape = CircleShape, color = if (reacted) tones.controlActive else tones.chip,
        border = BorderStroke(1.dp, tones.outline), contentColor = tones.text) {
        Text(grouped.entries.joinToString("  ") { (emoji, count) -> if (count == 1) emoji else "$emoji $count" },
            Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun ChatMediaCaption(item: PairedMessage, modifier: Modifier = Modifier, interactive: Boolean = true,
    collapse: Boolean = true, onSelect: () -> Unit = {}, onExpansion: () -> Unit = {}, metadata: PairedMessage = item) {
    val tones = premiumChatColors(item.outgoing)
    Column(modifier.background(tones.captionSurface).padding(start = 10.dp, end = 9.dp, top = 8.dp, bottom = 5.dp)) {
        CompositionLocalProvider(LocalContentColor provides tones.text) {
            ChatLongMessage(item.body, MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 19.sp),
                tones.receipt, tones.captionSurface, Modifier.fillMaxWidth(),
                interactive = interactive, collapse = collapse, onSelect = onSelect, onExpansion = onExpansion)
        }
        Box(Modifier.align(Alignment.End).padding(top = 2.dp)) {
            ChatMessageMetadata(metadata, tones.captionSurface, tones.metadata, tones.receipt)
        }
    }
}

@Composable
internal fun ChatMessageMetadata(item: PairedMessage, background: Color, foreground: Color, readTint: Color = chatReadColor(background)) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        val style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp, lineHeight = 12.sp, letterSpacing = 0.sp)
        val color = foreground.copy(alpha = .84f)
        if (item.edited) Text("Edited", style = style, color = color)
        Text(pairedChatTime(item.time), style = style, color = color)
        if (item.outgoing) {
            if (item.played && item.attachment?.voice == true) {
                Text("Played", style = style, color = chatReadColor(background))
            } else ChatReceipt(item.status, background, foreground, readTint)
        }
    }
}

@Composable
internal fun VoiceNoteMetadata(message: PairedMessage, interactive: Boolean, retry: () -> Unit) {
    val tones = premiumChatColors(message.outgoing)
    Row(Modifier.fillMaxWidth().heightIn(min = 17.dp).padding(end = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically) {
        Text(pairedChatTime(message.time), color = tones.metadata, style = MaterialTheme.typography.labelSmall)
        if (message.outgoing) {
            val failed = message.status in setOf(-1, -3)
            val action = if (failed) Modifier.clickable(enabled = interactive, onClickLabel = "Retry voice note", onClick = retry)
                else Modifier
            Box(Modifier.then(if (failed) Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp) else Modifier).then(action),
                contentAlignment = Alignment.Center) {
                if (message.played && message.status > 0) {
                    Icon(painterResource(R.drawable.ic_chat_ticks), "Played", Modifier.size(16.dp), tones.receipt)
                } else ChatReceipt(message.status, tones.voiceSurface, tones.metadata, tones.receipt)
            }
        }
    }
}

private fun chatReadColor(background: Color): Color =
    if (background.luminance() > .43f) Color(0xff004b9b) else Color(0xff67bcff)

@Composable
private fun ChatReceipt(status: Int, background: Color, foreground: Color, readTint: Color = chatReadColor(background)) {
    val (icon, label) = when (status) {
        -3 -> R.drawable.ic_chat_retry to "Cancelled, tap to retry"
        -2 -> R.drawable.ic_chat_clock to "Preparing"
        -1 -> R.drawable.ic_chat_retry to "Failed, tap to retry"
        0 -> R.drawable.ic_chat_clock to "Pending"
        1 -> R.drawable.ic_chat_tick to "Sent"
        2 -> R.drawable.ic_chat_ticks to "Delivered"
        3 -> R.drawable.ic_chat_ticks to "Read"
        else -> R.drawable.ic_chat_saved to "Restored from backup"
    }
    val tint = if (status == 3) readTint else foreground
    Icon(painterResource(icon), label, Modifier.size(if (status in 2..3) 16.dp else 12.dp), tint)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatCallCard(call: PairedCallEntry, partner: String?, open: () -> Unit, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = if (call.outcome == "missed") TogetherMissedRed else colors.primary
    val shape = RoundedCornerShape(12.dp)
    val caller = if (call.incoming) "${partner ?: "Partner"} called" else "You called"
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = if (call.incoming) Arrangement.Start else Arrangement.End) {
        Surface(modifier = Modifier.widthIn(max = 220.dp).clip(shape).combinedClickable(onClick = open, onLongClick = select), shape = shape,
            color = colors.onSurface.copy(alpha = .045f).compositeOver(colors.surface),
            border = BorderStroke(1.dp, accent.copy(alpha = .26f))) {
            Row(Modifier.background(Brush.verticalGradient(listOf(accent.copy(alpha = .08f), Color.Transparent)))
                .padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Surface(shape = RoundedCornerShape(8.dp), color = accent.copy(alpha = .12f), contentColor = accent) {
                    Icon(painterResource(if (call.kind == PairKind.VIDEO) R.drawable.ic_camera else R.drawable.ic_call),
                        null, Modifier.padding(7.dp).size(15.dp))
                }
                Column(Modifier.weight(1f, fill = false)) {
                    val duration = call.duration.takeIf { it > 0L }?.let { " · ${chatMediaDuration(it)}" }.orEmpty()
                    Text(call.title + duration, style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 0.sp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(painterResource(if (call.incoming) R.drawable.ic_chat_incoming else R.drawable.ic_chat_outgoing),
                            null, Modifier.size(10.dp), accent)
                        Text("$caller · ${pairedChatTime(call.time)}",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.sp))
                    }
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Open call history", Modifier.size(14.dp),
                    colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ConversationBackdrop(pairing: TogetherPairing, modifier: Modifier) {
    val wallpaper by pairing.appearance.wallpaper.collectAsStateWithLifecycle()
    if (LocalPairedDark.current && wallpaper == ChatWallpaperOption()) DefaultChatBackdrop(modifier)
    else ChatWallpaper(wallpaper, pairing.appearance.pictureSource, modifier)
}

@Composable
private fun DefaultChatBackdrop(modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.background(Color(0xff0d1014))) {
        val w = size.width
        val h = size.height
        if (w == 0f || h == 0f) return@Canvas
        drawRect(Brush.radialGradient(listOf(accent.copy(alpha = .085f), Color.Transparent),
            center = Offset(w * .93f, h * .06f), radius = w * .58f))
        val curve = Path().apply {
            moveTo(-w * .12f, h * .57f)
            cubicTo(w * .22f, h * .61f, w * .52f, h * .91f, w * 1.12f, h * .70f)
        }
        val edge = Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = .24f),
            accent.copy(alpha = .045f), Color.Transparent), endX = w)
        drawPath(curve, edge, style = Stroke(width = 1.dp.toPx()))
        drawPath(curve, Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = .035f),
            Color.Transparent), endX = w), style = Stroke(width = 18.dp.toPx()))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatAlbum(pairing: TogetherPairing, items: List<PairedMessage>, outgoing: Boolean,
    selecting: Boolean, select: () -> Unit, hold: () -> Unit,
    quote: @Composable () -> Unit) {
    var current by remember { mutableIntStateOf(-1) }
    val expectedCount = maxOf(items.size, items.maxOfOrNull { it.attachment?.albumCount ?: 0 } ?: 0)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start) {
        val tones = premiumChatColors(outgoing)
        val shape = RoundedCornerShape(14.dp)
        Column(horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start) {
        Column(Modifier.width(if (items.first().hasMediaCaption) 248.dp else 220.dp).clip(shape).background(tones.captionSurface).border(1.dp, tones.outline, shape)
            .combinedClickable(onClick = {
                if (!selecting) current = 0 else select()
            }, onLongClick = hold)) {
            quote()
            val first = items.first()
            val indexed = items.any { it.attachment?.albumIndex != null }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val tileHeight = (maxWidth - 2.dp) / 2
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val visibleCount = minOf(expectedCount, 4)
                    for (start in 0 until visibleCount step 2) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            for (index in start until minOf(start + 2, visibleCount)) {
                                val item = if (indexed) items.firstOrNull { it.attachment?.albumIndex == index }
                                    else items.getOrNull(index)
                                Box(Modifier.weight(1f).height(tileHeight).then(if (item == null) Modifier else
                                    Modifier.combinedClickable(
                                        onClick = { if (!selecting) current = index else select() },
                                        onLongClick = hold)), contentAlignment = Alignment.Center) {
                                    if (item != null) {
                                        ChatTilePreview(pairing, item, Modifier.fillMaxSize())
                                        if (item.attachment?.let { !it.privateMedia && it.mime.startsWith("video/") } == true)
                                            Icon(painterResource(R.drawable.ic_media_play), "Video", tint = Color.White)
                                        item.attachment?.takeIf { it.mime.startsWith("video/") && it.duration > 0 }?.let {
                                            VideoDurationChip(it.duration, Modifier.align(Alignment.TopEnd).padding(4.dp))
                                        }
                                        if (index == 3 && expectedCount > 4)
                                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)),
                                                contentAlignment = Alignment.Center) { Text("+" + (expectedCount - 4), color = Color.White) }
                                    } else {
                                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                                            contentAlignment = Alignment.Center) {
                                            Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(19.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                ChatThumbnailTransferFooter(pairing, items, !selecting,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(start = 5.dp, end = 5.dp, bottom = 5.dp, top = 18.dp),
                    metadata = if (first.hasMediaCaption) null else {
                        { ChatMessageMetadata(items.last(), Color(0xff17171a), Color.White) }
                    })
            }
            if (first.hasMediaCaption) ChatMediaCaption(first, Modifier.fillMaxWidth(),
                interactive = !selecting, onSelect = hold, metadata = items.last())
        }
        val reacted = items.firstOrNull { it.reactions.isNotEmpty() }
        if (reacted != null) ChatReactionBadge(items.flatMap { it.reactions }, reacted.ownReaction != null,
            onClick = select)
        }
    }
    if (current >= 0) {
        ChatGroupedMediaViewer(pairing, items) { current = -1 }
    }
}
