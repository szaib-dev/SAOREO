package com.codetic.saoreo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal const val TOGETHER_SERVER = "https://szaibdev.duckdns.org:8765"

internal data class PairLink(val server: String, val code: String, val callSecret: String?) {
    companion object {
        fun parse(uri: Uri?): PairLink? {
            if (uri == null || !uri.isHierarchical) return null
            val endpoint = when {
                uri.scheme == "saoreo" && uri.host == "together" && uri.path == "/pair" ->
                    uri.getQueryParameter("server") ?: TOGETHER_SERVER
                uri.scheme == "https" && uri.path?.endsWith("/together/pair") == true ->
                    uri.buildUpon().clearQuery().fragment(null).path(uri.path.orEmpty().removeSuffix("/together/pair")).build().toString()
                else -> return null
            }
            val server = TogetherSources.endpoint(endpoint) ?: return null
            val code = uri.getQueryParameter("code")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) } ?: return null
            val secret = uri.fragment?.takeIf {
                it.matches(Regex("[A-Za-z0-9_-]{43}"))
            }
            return PairLink(server, code, secret)
        }
    }
}

internal enum class PairKind(val wire: String, val title: String) {
    WATCH("watch", "Watch together"), AUDIO("audio", "Audio call"), VIDEO("video", "Video call");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
    }
}

internal data class PairRing(val id: String, val kind: PairKind, val incoming: Boolean, val until: Long, val silent: Boolean, val delivered: Boolean = false, val started: Long = 0L, val warmTicket: JSONObject? = null)
internal class PairDeliveryHttpError(val code: Int) : IOException("Call delivery HTTP $code") {
    val retryable get() = code == 408 || code == 429 || code >= 500
}
internal data class PairLaunch(
    val id: String, val server: String, val kind: PairKind, val ticket: JSONObject,
    val recoverable: Boolean = false, val estimatedAcceptanceAt: Long? = null, val voiceOnly: Boolean = false,
)
internal data class PairState(
    val partner: String? = null,
    val online: Boolean = false,
    val reachableInBackground: Boolean = false,
    val typing: Boolean = false,
    val connected: Boolean = false,
    val visible: Boolean = false,
    val availableInBackground: Boolean = false,
    val ring: PairRing? = null,
    val requesting: PairKind? = null,
    val launch: PairLaunch? = null,
    val failedIncomingVideo: String? = null,
    val call: PairedCallState? = null,
    val error: String? = null,
    val vanishAvailable: Boolean = false,
    val vanishSession: String? = null,
    val requestingSilent: Boolean = false,
)

/** The pairing socket discovers the paired device. Each accepted request has separate room credentials. */
internal class TogetherPairing(app: Application, val chat: PairedChat = PairedChat(app)) {
    private val application = app
    private val callIdentity = CallIdentity(app)
    private val callConsent = PairCallConsent()
    private var lifecycle = PairedCallLifecycle()
    private var knownCallId: String? = null
    private var knownCallKind: PairKind? = null
    private var joinedCallId: String? = null
    private var callMonitor: kotlinx.coroutines.Job? = null
    private var recoverableCalls = false
    private var localCallProgress: String? = null
    private val pendingEnds = app.getSharedPreferences("together-call-ends", Context.MODE_PRIVATE)
    private var outgoingCallId: String? = null
    private val notificationGrant = app.getSharedPreferences("together-ring-grant", Context.MODE_PRIVATE)
    private val incomingDelivery = IncomingRingDelivery()
    private val alertAck = Mutex()

    private fun consentPeer(): String? = chatPeer?.let { "${server}:${it.conversation}:${it.partner}" }

    fun notificationAnswerToken(id: String): String? {
        val now = SystemClock.elapsedRealtime()
        val ring = state.value.ring?.takeIf { it.id == id && it.incoming && it.until > now } ?: return null
        val nonce = newCallPairingSecret()
        val secondsLeft = (ring.until - now).coerceAtMost(30_000L)
        notificationGrant.edit().putString("id", id).putString("nonce", nonce)
            .putLong("deadline", System.currentTimeMillis() + secondsLeft).apply()
        return nonce
    }

    fun consumeNotificationAnswer(id: String?, nonce: String?): String? {
        if (id == null || nonce == null || notificationGrant.getString("id", null) != id ||
            notificationGrant.getString("nonce", null) != nonce) return null
        val remaining = notificationGrant.getLong("deadline", 0) - System.currentTimeMillis()
        notificationGrant.edit().remove("id").remove("nonce").remove("deadline").apply()
        if (remaining !in 1L..30_000L) return null
        val snapshot = state.value
        if (snapshot.connected && snapshot.ring?.let {
                it.id == id && it.incoming && it.until > SystemClock.elapsedRealtime()
            } != true) return null
        // The activity only accepts once its authenticated pairing socket confirms this exact ring.
        return id
    }

    val appearance = PairedAppearance(app)
    private val chatViewers = mutableSetOf<Any>()
    private val presentedCallMessages = linkedSetOf<String>()

    fun callPreviewPresented(ids: List<String>) {
        if (!state.value.visible || !presentedCallMessages.addAll(ids)) return
        while (presentedCallMessages.size > 128) presentedCallMessages.remove(presentedCallMessages.first())
        scope.launch { updateChatNotification() }
    }
    private val storagePrefs = app.getSharedPreferences("paired-chat-storage", 0)

    fun mediaDownload() = MediaAutoDownload.entries.firstOrNull { it.name == storagePrefs.getString("auto", null) }
        ?: MediaAutoDownload.Always
    fun mediaDownload(value: MediaAutoDownload) {
        storagePrefs.edit().putString("auto", value.name).apply()
        if (value != MediaAutoDownload.Never) TogetherMessagingService.scheduleChatSync(application)
    }

    fun chatVisible(viewer: Any, visible: Boolean) {
        if (visible) {
            chatViewers.add(viewer)
        } else if (chatViewers.remove(viewer)) scope.launch { updateChatNotification() }
    }

    private val galleryExport = Mutex()
    fun saveReceivedMediaToGallery() = storagePrefs.getBoolean("received-gallery", false)
    fun saveReceivedMediaToGallery(enabled: Boolean) {
        storagePrefs.edit().putBoolean("received-gallery", enabled).apply()
    }

    private suspend fun exportReceivedMedia(peer: ChatPeer, message: PairedMessage, file: java.io.File) {
        val item = message.attachment ?: return
        if (message.outgoing || item.privateMedia || item.sticker || !saveReceivedMediaToGallery() ||
            !(item.mime.startsWith("image/") || item.mime.startsWith("video/"))) return
        galleryExport.withLock {
            val key = "gallery:${peer.conversation}:${item.id}"
            if (storagePrefs.getBoolean(key, false)) return@withLock
            try {
                saveChatGallery(application, item, file)
                storagePrefs.edit().putBoolean(key, true).apply()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                Log.w("TogetherDelivery", "Gallery export failed")
            }
        }
    }

    suspend fun storageSize() = chatPeer?.let { chat.storage(it) } ?: Triple(0L, 0L, 0L)

    suspend fun chatBackup(uri: Uri, password: CharArray, restore: Boolean) {
        val peer = checkNotNull(chatPeer) { "Secure pairing is required." }
        if (restore) chat.restoreBackup(peer, uri, password)
        else chat.exportBackup(peer, uri, password)
    }
    private val chatSync = Mutex()
    private val notificationDisplay = Mutex()
    private class MediaQueue {
        val lock = Mutex()
        var job: Job? = null
        var dirty = false
    }
    private val mediaQueue = MediaQueue()
    private val stickerQueue = MediaQueue()
    private val stickerImport = Mutex()
    private val savedStickers = SavedChatStickers(application)
    private var recoveredCachedStickers = false
    val savedStickerLibrary get() = savedStickers.state
    private val missedNotifications = Mutex()
    private var socketChat = false
    private var requestSequence = 0L
    private val socketRequests = mutableMapOf<String, CompletableDeferred<JSONObject>>()
    private var reconcileChat = false
    private var activeNetwork: Network? = null
    private var networkWasLost = false
    private var chatJob: Job? = null
    private var chatPeer: ChatPeer? = null
    val conversationId get() = chatPeer?.conversation
    private var chatDirty = false
    private val preferences = app.getSharedPreferences("together-pairing", 0)
    private val credentialStore = PairingCredentialStore(preferences)
    init {
        if (!preferences.getBoolean("backgroundCallsV2", false)) {
            preferences.edit().putBoolean("backgroundCallsV2", true).putBoolean("backgroundCalls", true).apply()
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val random = SecureRandom()
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .pingInterval(20, TimeUnit.SECONDS).build()
    private val ringHttp = http.newBuilder().callTimeout(2500, TimeUnit.MILLISECONDS).build()
    private val alertAckHttp = http.newBuilder().callTimeout(1500, TimeUnit.MILLISECONDS).build()
    private val mutable = MutableStateFlow(PairState(partner = preferences.getString("partner", null),
        availableInBackground = preferences.getBoolean("backgroundCalls", true)))
    val state = mutable.asStateFlow()
    val server: String? get() = preferences.getString("server", null)
    val resumeAvailabilityAtBoot: Boolean get() = server != null && preferences.getBoolean("backgroundCalls", true)
    fun setAvailabilityPreference(enabled: Boolean) {
        preferences.edit().putBoolean("backgroundCalls", enabled).apply()
        mutable.value = mutable.value.copy(availableInBackground = enabled)
        if (!enabled) TogetherIncomingNotifications.clear(application)
        TogetherMessagingService.register(application)
    }

    private fun readChatPeer(endpoint: String, state: JSONObject): ChatPeer? {
        val pairId = state.optString("conversation").takeIf { it.matches(Regex("[a-f0-9]{32}")) } ?: return null
        val partner = state.optString("peer").takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
        val me = java.security.MessageDigest.getInstance("SHA-256").digest(token(endpoint).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return ChatPeer(pairId, me, partner)
    }

    private fun setChatPeer(peer: ChatPeer?) {
        if (peer != chatPeer) {
            if (chatPeer != null) TogetherActiveCallService.revokePairedCall()
            callConsent.clear()
            outgoingCallId = null
            notificationGrant.edit().clear().apply()
            presentedCallMessages.clear()
            callMonitor?.cancel()
            knownCallId = null
            joinedCallId = null
            lifecycle = PairedCallLifecycle()
            mutable.value = mutable.value.copy(call = null, launch = null)
        }
        chatPeer = peer
        preferences.edit().putString("chatConversation", peer?.conversation)
            .putString("chatSelf", peer?.self).putString("chatPartner", peer?.partner).apply()
        scope.launch {
            chat.activate(peer)
            val endpoint = server
            if (peer != null && endpoint != null) requestMediaSync(endpoint, peer, stickers = true)
        }
    }

    private fun requestChatSync(reconcile: Boolean = false) {
        val endpoint = server ?: return
        val peer = chatPeer ?: return
        chatDirty = true
        reconcileChat = reconcileChat || reconcile
        if (chatJob?.isActive == true) return
        chatJob = scope.launch {
            while (chatDirty && peer == chatPeer && endpoint == server) {
                chatDirty = false
                val reconcileNow = reconcileChat
                reconcileChat = false
                try {
                    syncChat(endpoint, peer, reconcileNow)
                    requestMediaSync(endpoint, peer)
                    requestMediaSync(endpoint, peer, stickers = true)
                    notifyUnread(peer, state.value.partner.orEmpty())
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: IOException) {
                    TogetherMessagingService.scheduleChatSync(application)
                }
            }
            if (chatDirty) {
                chatJob = null
                requestChatSync()
            }
        }
    }

    private suspend fun syncChat(endpoint: String, peer: ChatPeer, reconcile: Boolean = true, useSocket: Boolean = true) {
        chatSync.withLock {
            if (chatPeer != peer || server != endpoint) return
            chat.sync(peer, { route, body ->
                if (useSocket) chatRequest(endpoint, route, body) else post(endpoint, route, body)
            },
                { request -> transferAttachment(endpoint, peer, request) }, mediaOnly = false,
                reconcileReceipts = reconcile || !socketChat,
                onInboxPage = {
                    TogetherMessagingService.scheduleVoiceDownloads(application)
                    requestMediaSync(endpoint, peer, stickers = true)
                    updateChatNotification(peer, state.value.partner.orEmpty())
                })
        }
        sendQueuedText(endpoint, peer)
    }

    private suspend fun sendQueuedText(endpoint: String, peer: ChatPeer) {
        if (chatPeer != peer || server != endpoint) return
        chat.flushText(peer) { route, body ->
            if (chatPeer != peer || server != endpoint) throw IOException("Pairing changed")
            chatRequest(endpoint, route, body)
        }
    }

    private suspend fun syncMedia(endpoint: String, peer: ChatPeer, stickers: Boolean = false) {
        val queue = if (stickers) stickerQueue else mediaQueue
        queue.lock.withLock {
            if (chatPeer != peer || server != endpoint) return
            val transfer: suspend (AttachmentRequest) -> String = { transferAttachment(endpoint, peer, it) }
            if (stickers) shareSavedStickers(peer, endpoint)
            chat.sync(peer, { route, body -> post(endpoint, route, body) }, transfer,
                mediaOnly = true, stickersOnly = stickers)
            if (chat.pendingMediaEvents(peer)) requestChatSync()
            if (stickers) {
                val saved = savedStickers.state.value
                val known = saved.removed + saved.files.map { it.savedStickerId }
                chat.downloadStickerLibrary(peer, known, transfer) { message, file ->
                    stickerImport.withLock { withContext(Dispatchers.IO) { savedStickers.keep(message, file) } }
                }
            }
        }
    }

    private fun requestMediaSync(endpoint: String, peer: ChatPeer, stickers: Boolean = false) {
        if (chatPeer != peer || server != endpoint) return
        val queue = if (stickers) stickerQueue else mediaQueue
        queue.dirty = true
        if (queue.job?.isActive == true) return
        queue.job = scope.launch {
            try {
                while (queue.dirty && chatPeer == peer && server == endpoint) {
                    queue.dirty = false
                    try { syncMedia(endpoint, peer, stickers) }
                    catch (_: IOException) { TogetherMessagingService.scheduleChatSync(application) }
                }
            } finally {
                queue.job = null
                if (queue.dirty) {
                    val next = chatPeer
                    val nextEndpoint = server
                    if (next != null && nextEndpoint != null) requestMediaSync(nextEndpoint, next, stickers)
                }
            }
        }
    }

    private suspend fun chatRequest(endpoint: String, route: String, body: JSONObject): JSONObject {
        val current = socket
        if (!socketChat || current == null || endpoint != server) return post(endpoint, route, body)
        val id = (++requestSequence).toString()
        val response = CompletableDeferred<JSONObject>()
        socketRequests[id] = response
        try {
            val sent = current.send(JSONObject(body.toString()).put("type", route).put("requestId", id).put("pushInbox", true).toString())
            val reply = if (sent) withTimeoutOrNull(if (route == "chat-send") 1_500L else 5_000L) {
                response.await()
            } else null
            if (reply == null || reply === nullSocketResponse) return post(endpoint, route, body)
            if (reply.has("code")) throw ChatHttpError(reply.getInt("code"))
            return reply.getJSONObject("result")
        } finally {
            socketRequests.remove(id)
        }
    }

    private fun resetChatSocket() {
        socketChat = false
        val pending = socketRequests.values.toList()
        socketRequests.clear()
        pending.forEach { it.complete(nullSocketResponse) }
    }

    private val nullSocketResponse = JSONObject()

    suspend fun refreshMessages() = withContext(Dispatchers.Main.immediate) {
        val endpoint = server ?: return@withContext
        val cachedPeer = chatPeer
        if (cachedPeer != null) {
            try {
                chat.activate(cachedPeer)
                syncChat(endpoint, cachedPeer, useSocket = false)
                notifyUnread(cachedPeer, state.value.partner.orEmpty())
                return@withContext
            } catch (error: ChatHttpError) {
                if (error.code !in setOf(401, 403, 404, 409)) throw error
            }
        }
        val state = post(endpoint, "state", JSONObject())
        if (server != endpoint) return@withContext
        val peer = readChatPeer(endpoint, state) ?: return@withContext
        if (chatPeer != peer) setChatPeer(peer)
        chat.activate(peer)
        syncChat(endpoint, peer, useSocket = false)
        notifyUnread(peer, state.optString("partner", "Your partner"))
    }

    suspend fun refreshVoiceDownloads() = withContext(Dispatchers.Main.immediate) {
        val endpoint = server ?: return@withContext
        val peer = chatPeer ?: return@withContext
        chat.activate(peer)
        chat.autoDownload(peer, voiceOnly = true) { request -> transferAttachment(endpoint, peer, request) }
    }

    suspend fun refreshMedia() = withContext(Dispatchers.Main.immediate) {
        val endpoint = server ?: return@withContext
        val peer = chatPeer ?: return@withContext
        for (id in chat.pendingPreparation(peer)) prepareAttachment(peer, endpoint, id)
        for (id in chat.pendingPreparation(peer, sticker = true)) prepareAttachment(peer, endpoint, id, sticker = true)
        val download = mediaDownload()
        val network = application.getSystemService(android.net.ConnectivityManager::class.java)
        supervisorScope {
            val upload = async { syncMedia(endpoint, peer) }
            val stickers = async { syncMedia(endpoint, peer, stickers = true) }
            val receive = async {
                if (chatPeer == peer && (download == MediaAutoDownload.Always ||
                        download == MediaAutoDownload.Unmetered && !network.isActiveNetworkMetered)) {
                    chat.autoDownload(peer, onDownloaded = { message, file -> exportReceivedMedia(peer, message, file) }) { request ->
                        transferAttachment(endpoint, peer, request)
                    }
                }
            }
            val uploadFailure = try { upload.await(); null } catch (error: IOException) { error }
            val receiveFailure = try { receive.await(); null } catch (error: IOException) { error }
            val stickerFailure = try { stickers.await(); null } catch (error: IOException) { error }
            (uploadFailure ?: receiveFailure ?: stickerFailure)?.let { throw it }
        }
    }

    private suspend fun notifyUnread(peer: ChatPeer, name: String) {
        if (chatPeer != peer) return
        val nameToShow = displayedPartnerName(name).orEmpty().ifBlank { "Your partner" }
        missedNotifications.withLock {
            var more = true
            while (chatPeer == peer && more) {
                val missed = chat.missedCalls(peer)
                for (call in missed) {
                    if (!PairedChatNotifications.missed(application, call, nameToShow)) break
                    chat.missedNotified(peer, call.id)
                }
                more = missed.size == 50 && chat.missedCalls(peer).firstOrNull()?.id != missed.first().id
            }
        }
        updateChatNotification(peer, nameToShow)
    }

    suspend fun updateChatNotification() {
        val peer = chatPeer ?: return
        updateChatNotification(peer, state.value.partner.orEmpty())
    }

    private suspend fun updateChatNotification(peer: ChatPeer, name: String) = notificationDisplay.withLock {
        if (chatViewers.isNotEmpty() || chatPeer != peer) return@withLock
        val conversation = peer.conversation
        var dismissed: Long
        var snapshot: ChatNotificationSnapshot
        do {
            dismissed = PairedChatNotifications.dismissed(application, conversation)
            snapshot = chat.notificationSnapshot(peer, dismissed,
                PairedChatNotifications.announced(application, conversation), presentedCallMessages.toList())
        } while (dismissed != PairedChatNotifications.dismissed(application, conversation))
        if (chatViewers.isEmpty() && chatPeer == peer) {
            PairedChatNotifications.show(application, peer, name.ifBlank { "Your partner" },
                appearance.theme.value.accent, snapshot, quiet = TogetherActiveCallService.inCall.value)
        }
    }

    suspend fun handleNotificationAction(conversation: String, after: Long, through: Long, text: String?) {
        val peer = chatPeer?.takeIf { it.conversation == conversation } ?: return
        if (text != null && !sendMessage(text)) return
        if (chatPeer == peer && chat.seenNotification(peer, after, through)) {
            TogetherMessagingService.scheduleChatSync(application)
            requestChatSync()
        }
        updateChatNotification()
    }

    suspend fun sendMessage(text: String, reply: ChatReference? = null, callSession: String? = null): Boolean {
        val peer = chatPeer ?: return false
        return chat.enqueue(peer, text.trim(), reply, callSession ?: TogetherActiveCallService.activeChatSession()).also {
            if (it) {
                server?.let { endpoint ->
                    scope.launch {
                        try { sendQueuedText(endpoint, peer) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: IOException) { TogetherMessagingService.scheduleInbox(application) }
                    }
                }
                TogetherMessagingService.scheduleChatSync(application)
                requestChatSync()
            }
        }
    }

    suspend fun messageAction(message: PairedMessage, action: ChatAction, value: String = ""): Boolean {
        val peer = chatPeer ?: return false
        return chat.act(peer, message, action, value.trim()).also {
            if (it) {
                TogetherMessagingService.scheduleChatSync(application)
                requestChatSync()
            }
        }
    }

    suspend fun markVoicePlayed(message: PairedMessage) {
        val peer = chatPeer ?: return
        try {
            if (chat.voicePlayed(peer, message)) {
                TogetherMessagingService.scheduleChatSync(application)
                requestChatSync()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A receipt must not interrupt local playback.
        }
    }

    private fun displayedPartnerName(fallback: String?): String? =
        appearance.partnerAlias(conversationId) ?:
            chat.photos.value?.takeIf { it.conversation == conversationId }?.partnerName?.takeIf(String::isNotBlank) ?:
            fallback

    fun renamePartnerLocally(name: String) {
        val id = conversationId ?: return
        require(name == name.trim() && name.length <= 64 && name.none(Char::isISOControl))
        appearance.setPartnerAlias(id, name)
        mutable.value = mutable.value.copy(partner = displayedPartnerName(preferences.getString("partner", null)))
        scope.launch { updateChatNotification() }
    }

    internal fun localProfileName(): String = preferences.getString("local-profile-name", null)
        ?.takeIf { it.isNotBlank() }
        ?: application.getSharedPreferences("together", 0).getString("name", null)?.takeIf { it.isNotBlank() }
        ?: "Guest"

    suspend fun saveMyName(name: String) {
        val peer = checkNotNull(chatPeer) { "Secure pairing is required." }
        check(chat.updateProfile(peer, "profile_name", name)) { "Couldn’t save your display name." }
        TogetherMessagingService.scheduleChatSync(application)
        requestChatSync()
    }

    suspend fun choosePartnerPhoto(uri: Uri?, zoom: Float = 1f) {
        val peer = checkNotNull(chatPeer) { "Secure pairing is required." }
        val value = uri?.let { appearance.encodeProfilePhoto(it, zoom) }.orEmpty()
        check(peer == chatPeer) { "Pairing changed." }
        appearance.setPartnerPhotoOverride(peer.conversation, value)
    }

    suspend fun chooseMyPhoto(uri: Uri?, zoom: Float = 1f) {
        val peer = checkNotNull(chatPeer) { "Secure pairing is required." }
        val value = uri?.let { appearance.encodeProfilePhoto(it, zoom) }.orEmpty()
        check(peer == chatPeer && chat.updateProfile(peer, "profile_own_photo", value)) { "Couldn’t save your photo." }
        TogetherMessagingService.scheduleChatSync(application)
        requestChatSync()
    }

    suspend fun hideMessages(messages: List<PairedMessage>) {
        val peer = chatPeer ?: return
        chat.hide(peer, messages)
    }

    suspend fun sendAttachment(uri: Uri, voiceDuration: Long = 0, waveform: List<Int> = emptyList(),
        reply: ChatReference? = null, caption: String = "", album: String? = null, callSession: String? = null): Boolean {
        val peer = chatPeer ?: return false
        val endpoint = server ?: return false
        return chat.enqueueAttachment(peer, uri, voiceDuration, waveform, reply, caption, album,
            callSession ?: TogetherActiveCallService.activeChatSession()).also {
            if (it) {
                TogetherMessagingService.scheduleChatSync(application)
                requestMediaSync(endpoint, peer)
            }
        }
    }

    suspend fun sendVoiceNote(note: RecordedNote, reply: ChatReference?, callSession: String?): Boolean {
        val peer = chatPeer ?: return false
        val endpoint = server ?: return false
        val id = chat.reserveVoice(peer, note, reply, callSession ?: TogetherActiveCallService.activeChatSession()) ?: return false
        prepareAttachment(peer, endpoint, id)
        TogetherMessagingService.scheduleChatSync(application)
        return true
    }

    suspend fun sendAlbum(uris: List<Uri>, reply: ChatReference?, caption: String, album: String?, callSession: String?,
        originalQuality: Boolean, privateItems: Set<Uri> = emptySet(), sticker: Boolean = false): Boolean {
        val peer = chatPeer ?: return false
        val endpoint = server ?: return false
        val ids = chat.reserveAlbum(peer, uris, album, reply, caption,
            callSession ?: TogetherActiveCallService.activeChatSession(), normalQuality = !originalQuality, privateItems = privateItems, sticker = sticker)
        if (ids.size != uris.size) return false
        ids.forEach { prepareAttachment(peer, endpoint, it, sticker) }
        TogetherMessagingService.scheduleChatSync(application)
        return true
    }

    suspend fun syncImportedStickers(uris: List<Uri> = emptyList()) {
        val importError = stickerImport.withLock {
            recoverCachedStickers()
            withContext(Dispatchers.IO) {
                var failure: IOException? = null
                val removed = savedStickers.refresh().removed
                for (uri in uris) {
                    try { importChatStickers(application, uri, removed) }
                    catch (error: IOException) { if (failure == null) failure = error }
                }
                if (uris.isNotEmpty()) savedStickers.refresh()
                failure
            }
        }
        val peer = chatPeer
        val endpoint = server
        if (peer != null && endpoint != null) requestMediaSync(endpoint, peer, stickers = true)
        importError?.let { throw it }
    }

    suspend fun removeSavedStickers(ids: Set<String>) = stickerImport.withLock {
        withContext(Dispatchers.IO) { savedStickers.remove(ids) }
        chatPeer?.let { chat.cancelSavedStickerShares(it, ids) }
    }

    private suspend fun recoverCachedStickers() {
        if (recoveredCachedStickers) return
        val saved = withContext(Dispatchers.IO) { savedStickers.refresh() }
        val known = saved.removed + saved.files.map { it.savedStickerId }
        val cached = chat.recoverCachedLibraryStickers(known)
        withContext(Dispatchers.IO) { cached.forEach { (message, file) -> savedStickers.keep(message, file) } }
        recoveredCachedStickers = true
    }

    private suspend fun shareSavedStickers(peer: ChatPeer, endpoint: String) = stickerImport.withLock {
        recoverCachedStickers()
        val files = withContext(Dispatchers.IO) { savedStickers.refresh().files }
        if (chatPeer != peer) return@withLock
        val known = chat.stickerLibrary.value.mapTo(hashSetOf()) { it.id }
        val additions = files.filterNot { it.savedStickerId in known }
        for ((pack, stickers) in additions.groupBy { it.parentFile?.name.orEmpty().ifBlank { "Imported" } }) {
            for (batch in stickers.chunked(20)) {
                val ids = chat.reserveAlbum(peer, batch.map(Uri::fromFile), null, null, "", null,
                    sticker = true, stickerPack = pack)
                if (ids.isEmpty()) return@withLock
                ids.forEach { prepareAttachment(peer, endpoint, it, sticker = true) }
            }
        }
        if (additions.isNotEmpty()) TogetherMessagingService.scheduleMediaSync(application)
    }

    suspend fun sendSticker(sticker: PairedMessage, reply: ChatReference?, callSession: String?): Boolean {
        val peer = chatPeer ?: return false
        val local = sticker.stickerLocalSource()?.takeIf { it.isFile }
        val source = if (local != null) local else {
            val file = openAttachment(sticker)
            withContext(Dispatchers.IO) { durableStickerSource(application, sticker, file) }
        }
        if (peer != chatPeer) return false
        return sendAlbum(listOf(Uri.fromFile(source)), reply, "", null, callSession, originalQuality = true, sticker = true)
    }

    private fun prepareAttachment(peer: ChatPeer, endpoint: String, id: String, sticker: Boolean = false) {
        scope.launch {
            if (chatPeer != peer || server != endpoint) return@launch
            if (chat.prepareReserved(peer, id, sticker)) {
                requestMediaSync(endpoint, peer, stickers = sticker)
                TogetherMessagingService.scheduleChatSync(application)
            }
        }
    }

    fun cachedAttachment(message: PairedMessage): java.io.File? = chatPeer?.let { chat.cachedAttachment(it, message) }

    fun setDownloadPaused(message: PairedMessage, paused: Boolean) {
        chatPeer?.let { chat.setDownloadPaused(it, message, paused) }
    }

    fun downloadAttachment(message: PairedMessage, retry: Boolean = false) {
        val peer = chatPeer ?: return
        val endpoint = server ?: return
        val item = message.attachment ?: return
        val key = "${peer.conversation}:${item.id}"
        if (item.privateMedia || message.outgoing || cachedAttachment(message) != null ||
            message.remoteTransferState in setOf("cancelled", "failed")) return
        if (retry) chat.setDownloadPaused(peer, message, false)
        if (key in chat.pausedDownloads.value ||
            !retry && chat.downloadStates.value[key] == ChatDownloads.State.Failed) return
        val download = chat.startDownload(peer, message) { request -> transferAttachment(endpoint, peer, request) }
        if (saveReceivedMediaToGallery()) scope.launch {
            try { exportReceivedMedia(peer, message, download.await()) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { }
        }
    }

    suspend fun openPreview(message: PairedMessage): java.io.File? {
        val preview = message.attachment?.preview ?: return null
        val peer = chatPeer ?: return null
        val endpoint = server ?: return null
        return chat.openAttachment(peer, message.copy(attachment = preview.attachment()), preview = true) { request ->
            transferAttachment(endpoint, peer, request)
        }
    }

    suspend fun openAttachment(message: PairedMessage): java.io.File {
        val endpoint = server ?: throw IOException("Together is unavailable")
        val peer = chatPeer ?: throw IOException("Secure chat is unavailable")
        return chat.openAttachment(peer, message) { request -> transferAttachment(endpoint, peer, request) }
    }

    suspend fun withPrivateAttachment(message: PairedMessage, show: suspend (java.io.File) -> Unit) {
        val endpoint = server ?: throw IOException("Together is unavailable")
        val peer = chatPeer ?: throw IOException("Secure chat is unavailable")
        val directory = java.io.File(privateChatViewCache(application), java.util.UUID.randomUUID().toString())
        try {
            val file = chat.viewPrivateAttachment(peer, message, directory) { transferAttachment(endpoint, peer, it) }
            show(file)
        } finally {
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { directory.deleteRecursively() }
        }
    }

    private suspend fun transferAttachment(endpoint: String, peer: ChatPeer, part: AttachmentRequest): String {
        if (peer != chatPeer || endpoint != server) throw IOException("Pairing changed")
        // Bulk parts are deliberately paced while the real-time call service is active.
        if (!part.interactive && part.method in setOf("PUT", "GET")) BulkTransferBudget.beforePart(part.partBytes)
        val request = Request.Builder()
            .url("$endpoint/together/api/pair/attachment/${peer.conversation}/${part.id}/${part.part}")
            .header("Authorization", "Bearer ${token(endpoint)}")
            .apply {
                if (part.total > 0) {
                    header("X-Part-Count", part.total.toString())
                    if (part.partBytes == 512 * 1024) header("X-Part-Bytes", part.partBytes.toString())
                }
            }
            .method(part.method, part.envelope?.toRequestBody("application/jose".toMediaType())).build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw ChatHttpError(response.code)
                if (part.method == "HEAD") response.header("X-Parts-Stored").orEmpty()
                else response.body?.readTogetherText().orEmpty()
            }
        }
    }

    fun callMedia(id: String, connectedAt: Long, duration: Long, ended: Boolean) {
        val peer = chatPeer ?: return
        scope.launch { chat.callMedia(peer, id, connectedAt, duration, ended) }
    }

    private var typingJob: Job? = null
    private var lastTyping = -3_000L

    fun typing() {
        val peer = chatPeer ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTyping < 2500 || !state.value.connected) return
        if (socket?.send(JSONObject().put("type", "chatTyping").put("conversation", peer.conversation).toString()) == true)
            lastTyping = now
    }

    fun acknowledgeIncomingAlert(id: String) {
        scope.launch {
            repeat(3) { attempt ->
                try {
                    sendAlertAcknowledgement(id)
                    return@launch
                } catch (failure: IOException) {
                    if (failure is PairDeliveryHttpError && !failure.retryable) return@launch
                    if (attempt < 2) delay(400L shl attempt)
                }
            }
        }
    }

    fun presentIncomingAlert(id: String) {
        if (!state.value.visible || suppressIncoming(id)) return
        TogetherIncomingNotifications.clear(application, id)
        Log.i("TogetherDelivery", "event=in_app_alert call_id=$id")
        acknowledgeIncomingAlert(id)
    }

    private suspend fun sendAlertAcknowledgement(id: String) = withContext(Dispatchers.Main.immediate) {
        alertAck.withLock {
            val endpoint = server ?: return@withLock
            val activeState = state.value.ring?.let { it.incoming && it.id == id && it.until > SystemClock.elapsedRealtime() } == true
            if (incomingDelivery.isAcknowledged(id) || suppressIncoming(id) ||
                (!activeState && !TogetherIncomingNotifications.isPosted(application, id)))
                return@withLock
            val response = post(endpoint, "received", JSONObject().put("id", id), alertAckHttp)
            // Older servers respond with just "ok".
            if (response.optBoolean("acknowledged", response.optBoolean("ok"))) {
                incomingDelivery.acknowledge(id)
                Log.i("TogetherDelivery", "event=alert_ack call_id=$id")
            } else {
                resolveIncomingAlert(id)
            }
        }
    }

    private suspend fun confirmIncomingNotification(id: String): Boolean {
        if (!TogetherIncomingNotifications.isPosted(application, id)) delay(150)
        val posted = TogetherIncomingNotifications.isPosted(application, id)
        Log.i("TogetherDelivery", "event=notification_post call_id=$id posted=$posted")
        return posted
    }

    suspend fun markMessagesRead(ids: List<String>) {
        if (chat.seen(ids)) {
            TogetherMessagingService.scheduleChatSync(application)
            requestChatSync()
        }
    }

    fun retryMessage(id: String) {
        scope.launch {
            chat.retry(id)
            TogetherMessagingService.scheduleChatSync(application)
            requestChatSync()
            val peer = chatPeer
            val endpoint = server
            if (peer != null && endpoint != null) {
                if (id in chat.pendingPreparation(peer)) prepareAttachment(peer, endpoint, id)
                if (id in chat.pendingPreparation(peer, sticker = true)) prepareAttachment(peer, endpoint, id, sticker = true)
                requestMediaSync(endpoint, peer)
                requestMediaSync(endpoint, peer, stickers = true)
            }
        }
    }

    fun cancelUpload(id: String) {
        val peer = chatPeer ?: return
        scope.launch {
            chat.cancelUpload(peer, id)
            requestChatSync()
            TogetherMessagingService.scheduleChatSync(application)
        }
    }

    init {
        scope.launch {
            chat.photos.collect { photos ->
                if (photos != null && photos.conversation == conversationId) {
                    try {
                        appearance.applyProfileChoices(photos)
                        if (chatPeer?.conversation == photos.conversation) {
                            mutable.value = mutable.value.copy(partner = displayedPartnerName(preferences.getString("partner", null)))
                            updateChatNotification()
                        }
                    }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: IOException) { }
                }
            }
        }
        val pairId = preferences.getString("chatConversation", null)
        val self = preferences.getString("chatSelf", null)
        val partner = preferences.getString("chatPartner", null)
        if (pairId != null && self != null && partner != null && mutable.value.partner != null) {
            chatPeer = ChatPeer(pairId, self, partner)
            scope.launch { chat.activate(chatPeer) }
        }
        val connectivity = application.getSystemService(ConnectivityManager::class.java)
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    val switched = networkWasLost || activeNetwork?.let { it != network } == true
                    activeNetwork = network
                    networkWasLost = false
                    if (switched) {
                        if (listening) {
                            stop()
                            connect()
                        }
                        if (server != null && state.value.partner != null) {
                            TogetherMessagingService.register(application)
                            TogetherMessagingService.scheduleInbox(application)
                            TogetherMessagingService.scheduleVoiceDownloads(application)
                        }
                    }
                }
            }

            override fun onLost(network: Network) {
                scope.launch {
                    if (activeNetwork == network) {
                        activeNetwork = null
                        networkWasLost = true
                    }
                }
            }
        })
    }

    suspend fun registerPush(token: String): PushRegistration {
        val endpoint = server ?: return PushRegistration.NOT_PAIRED
        val callsEnabled = resumeAvailabilityAtBoot
        val result = post(endpoint, "push", JSONObject().put("token", token)
            .put("enabled", callsEnabled).put("chat", true))
        if (result.optBoolean("invalidToken")) return PushRegistration.INVALID_TOKEN
        if (result.has("chatRegistered") && !result.optBoolean("chatRegistered") &&
            !result.optBoolean("registered")) return PushRegistration.NOT_PAIRED
        // Together 1.3 responds with the call registration flag; newer servers
        // also confirm chat registration explicitly.
        if (!result.has("registered") || result.optBoolean("registered") != callsEnabled ||
            !result.optBoolean("chatRegistered", true)) throw IOException("Push registration was not confirmed")
        application.getSharedPreferences("together-push", 0).edit().remove("token").apply()
        return PushRegistration.REGISTERED
    }

    suspend fun refreshIncoming(id: String) = withContext(Dispatchers.Main.immediate) {
        val endpoint = server ?: return@withContext
        if (!resumeAvailabilityAtBoot || suppressIncoming(id)) return@withContext
        val requestedAt = SystemClock.elapsedRealtime()
        val revision = incomingDelivery.socketRevision
        val current = state.value.ring
        // Socket state and previously posted alerts already came from the authenticated server.
        val incoming = if (current?.id == id && current.incoming && current.until > requestedAt) current else {
            val result = try {
                post(endpoint, "state?ringId=$id", JSONObject(), ringHttp)
            } catch (failure: IOException) {
                Log.w("TogetherDelivery", "event=state_lookup_failed call_id=$id ms=${SystemClock.elapsedRealtime() - requestedAt}")
                throw failure
            }
            if (endpoint != server || !resumeAvailabilityAtBoot || suppressIncoming(id)) return@withContext
            val latest = state.value.ring
            val ring = result.optJSONObject("ring")?.let { parseRing(it, requestedAt) }
                ?.takeIf { it.id == id && it.incoming }
            Log.i("TogetherDelivery", "event=state_lookup call_id=$id active=${ring != null} ms=${SystemClock.elapsedRealtime() - requestedAt}")
            if (!incomingDelivery.canApplyLookup(id, revision, latest?.id)) return@withContext
            if (ring == null) {
                resolveIncomingAlert(id)
                TogetherMessagingService.scheduleInbox(application)
                return@withContext
            }
            ring
        }
        if (TogetherActiveCallService.inCall.value && incoming.kind != PairKind.WATCH) {
            post(endpoint, "answer", JSONObject().put("id", id).put("busy", true), ringHttp)
            resolveIncomingAlert(id)
            return@withContext
        }
        mutable.value = mutable.value.copy(ring = incoming)
        if (!state.value.visible && TogetherIncomingNotifications.show(application, this@TogetherPairing,
                incoming, state.value.partner.orEmpty().ifBlank { "Your partner" }) && confirmIncomingNotification(id)) {
            sendAlertAcknowledgement(id)
        }
    }

    private fun suppressIncoming(id: String): Boolean = incomingDelivery.isResolved(id) || lifecycle.isFinished(id) ||
        joinedCallId == id || state.value.launch?.id == id ||
        id == notificationGrant.getString("declined", null)

    private fun rememberRingResolution(id: String) {
        incomingDelivery.resolve(id)
        TogetherIncomingNotifications.clear(application, id)
    }

    suspend fun resolveIncomingAlert(id: String) = withContext(Dispatchers.Main.immediate) {
        rememberRingResolution(id)
        if (state.value.ring?.let { it.id == id && it.incoming } == true)
            mutable.value = mutable.value.copy(ring = null)
    }

    fun declineIncomingNotification(id: String) {
        notificationGrant.edit().putString("declined", id).apply()
        scope.launch { resolveIncomingAlert(id) }
        Log.i("TogetherDelivery", "event=decline_requested call_id=$id")
    }

    suspend fun vanish(operation: String, session: String? = null, id: String? = null,
        text: String? = null): VanishSnapshot {
        val endpoint = server ?: throw IOException("Pair with your partner first")
        val peer = chatPeer?.takeIf { state.value.vanishAvailable } ?: throw IOException("Vanish Mode is unavailable")
        val body = JSONObject().put("operation", operation)
        if (session != null) body.put("session", session)
        if (id != null) body.put("id", id)
        if (text != null && session != null && id != null) {
            body.put("envelope", chat.encryptVanish(peer, session, id, text))
        }
        val requestedAt = SystemClock.elapsedRealtime()
        val result = post(endpoint, "vanish-v1", body)
        if (server != endpoint || chatPeer != peer || !state.value.vanishAvailable) throw IOException("Pairing changed")
        val active = result.optString("session").takeIf(::isVanishId)
        val expires = requestedAt + result.optLong("remaining").coerceIn(0L, 900_000L)
        val entries = result.optJSONArray("messages")
        val messages = if (active == null || entries == null) emptyList() else buildList {
            for (index in 0 until minOf(entries.length(), 48)) {
                val row = entries.optJSONObject(index) ?: continue
                val messageId = row.optString("id").takeIf(::isVanishId) ?: continue
                val own = row.optBoolean("own")
                val clear = chat.decryptVanish(peer, active, messageId, own, row.optString("envelope")) ?: continue
                val media = VanishMedia.fromWire(clear.optString("media"))
                if (row.optBoolean("media") != (media != null)) continue
                val deadline = minOf(expires, requestedAt + row.optLong("remaining").coerceIn(0L, 300_000L))
                if (deadline > SystemClock.elapsedRealtime()) add(VanishText(messageId, own, clear.getString("text"), deadline, media))
            }
        }
        if (server != endpoint || chatPeer != peer) throw IOException("Pairing changed")
        return VanishSnapshot(active, expires, messages)
    }

    suspend fun sendVanishMedia(session: String, media: VanishMedia, bytes: ByteArray) {
        val endpoint = server ?: throw IOException("Pairing changed")
        val peer = chatPeer?.takeIf { state.value.vanishAvailable } ?: throw IOException("Vanish Mode is unavailable")
        val id = newVanishId()
        val envelope = chat.encryptVanishBytes(peer, session, id, bytes)
        val metadata = chat.encryptVanish(peer, session, id, "", media)
        if (server != endpoint || chatPeer != peer) throw IOException("Pairing changed")
        val request = vanishMediaRequest(endpoint, session, id)
            .header("X-Vanish-Envelope", metadata)
            .put(envelope.toRequestBody("text/plain".toMediaType())).build()
        withContext(Dispatchers.IO) {
            http.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("Could not send disappearing media")
            }
        }
    }

    suspend fun openVanishMedia(session: String, entry: VanishText): ByteArray {
        val endpoint = server ?: throw IOException("Pairing changed")
        val peer = chatPeer?.takeIf { state.value.vanishAvailable } ?: throw IOException("Vanish Mode is unavailable")
        val request = vanishMediaRequest(endpoint, session, entry.id).build()
        val envelope = withContext(Dispatchers.IO) {
            http.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("Disappearing media has expired")
                it.body?.readTogetherText(4_200_000) ?: throw IOException("Missing encrypted media")
            }
        }
        if (server != endpoint || chatPeer != peer) throw IOException("Pairing changed")
        return chat.decryptVanishBytes(peer, session, entry.id, entry.own, envelope)
    }

    private fun vanishMediaRequest(endpoint: String, session: String, id: String): Request.Builder {
        require(isVanishId(session) && isVanishId(id))
        return Request.Builder().url("$endpoint/together/api/pair/vanish-v1/$session/$id")
            .header("Authorization", "Bearer ${token(endpoint)}").cacheControl(CacheControl.FORCE_NETWORK)
    }

    suspend fun respondRing(id: String, accepted: Boolean) {
        if (accepted) return // Acceptance must be a local UI action.
        val endpoint = server ?: return
        post(endpoint, "answer", JSONObject().put("id", id).put("accepted", accepted), ringHttp)
        Log.i("TogetherDelivery", "event=decline_confirmed call_id=$id")
    }
    private var socket: WebSocket? = null
    private var retry: Job? = null
    private var generation = 0
    private var reconnectDelay = 1_000L
    private var requestGeneration = 0

    private fun token(server: String): String = credentialStore.token(server)

    private suspend fun post(server: String, route: String, body: JSONObject, client: OkHttpClient = http): JSONObject {
        val request = Request.Builder().url("$server/together/api/pair/$route")
            .header("Authorization", "Bearer ${token(server)}")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                val reply = runCatching { JSONObject(response.body?.readTogetherText().orEmpty()) }.getOrNull()
                if (!response.isSuccessful) {
                    if (client === ringHttp || client === alertAckHttp) throw PairDeliveryHttpError(response.code)
                    if (route.startsWith("chat-")) throw ChatHttpError(response.code)
                    val error = reply?.optString("error").orEmpty()
                    throw IOException(error.takeUnless { it.isBlank() || it == "404: Not Found" }
                        ?: if (response.code == 404) "This Together server needs the pairing update." else "Couldnâ€™t reach pairing (${response.code}).")
                }
                reply ?: throw IOException("Invalid pairing response")
            }
        }
    }

    suspend fun invite(address: String, name: String, key: String): String {
        val endpoint = TogetherSources.endpoint(address) ?: throw IOException("Enter a valid HTTPS server address")
        check(mutable.value.partner == null) { "Unpair your current partner first." }
        val reply = post(endpoint, "invite", JSONObject().put("name", name).put("key", key))
        val secret = newCallPairingSecret()
        check(callIdentity.startPairing(secret)) { "Couldnâ€™t store the secure pairing key." }
        use(endpoint, null)
        preferences.edit().putString("local-profile-name", name.trim()).apply()
        return Uri.parse("$endpoint/together/pair").buildUpon()
            .appendQueryParameter("code", reply.getString("code"))
            .fragment(secret).build().toString()
    }

    suspend fun preview(link: PairLink): String = post(link.server, "preview", JSONObject().put("code", link.code)).getString("name")

    suspend fun accept(link: PairLink, name: String) {
        check(mutable.value.partner == null) { "Unpair your current partner first." }
        val secret = requireNotNull(link.callSecret) { "Ask your partner for a new secure pairing link." }
        val reply = post(link.server, "accept", JSONObject().put("code", link.code).put("name", name))
        check(callIdentity.startPairing(secret)) { "Couldnâ€™t store the secure pairing key." }
        use(link.server, reply.getString("name"))
        preferences.edit().putString("local-profile-name", name.trim()).apply()
        TogetherMessagingService.register(application)
    }

    suspend fun unpair() {
        val endpoint = server ?: return
        post(endpoint, "unpair", JSONObject())
        setChatPeer(null)
        callIdentity.forgetAll()
        savePartner(null)
        mutable.value = mutable.value.copy(partner = null, online = false, ring = null, launch = null)
    }

    private fun use(endpoint: String, partner: String?) {
        if (server != endpoint) {
            stop()
            setChatPeer(null)
            TogetherIncomingNotifications.clear(application)
        }
        preferences.edit().putString("server", endpoint).apply()
        savePartner(partner)
        mutable.value = mutable.value.copy(partner = partner)
        connect()
    }

    private fun savePartner(partner: String?) {
        preferences.edit().putString("partner", partner).apply()
    }

    fun visible(visible: Boolean) {
        mutable.value = mutable.value.copy(visible = visible)
        if (!visible) {
            chatViewers.clear()
            presentedCallMessages.clear()
            val ring = state.value.ring?.takeIf { it.incoming }
            if (ring != null && resumeAvailabilityAtBoot &&
                TogetherIncomingNotifications.show(application, this, ring, state.value.partner.orEmpty().ifBlank { "Your partner" },
                    allowFullscreen = false)) {
                scope.launch { if (confirmIncomingNotification(ring.id)) acknowledgeIncomingAlert(ring.id) }
            }
            scope.launch { updateChatNotification() }
        }
        if (listening) connect() else stop()
    }

    private val listening get() = mutable.value.visible

    private fun stop() {
        generation++
        resetChatSocket()
        retry?.cancel()
        retry = null
        socket?.close(1000, null)
        socket = null
        mutable.value = mutable.value.copy(connected = false, online = false, ring = null, requesting = null)
    }

    private fun connect() {
        val endpoint = server ?: return
        if (!listening || socket != null || retry?.isActive == true) return
        val run = ++generation
        val request = Request.Builder().url(endpoint.replaceFirst("https://", "wss://") + "/together/pair-ws")
            .header("Authorization", "Bearer ${token(endpoint)}").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length.toLong() > TOGETHER_JSON_LIMIT) { webSocket.close(1009, "Message too large"); return }
                scope.launch { if (generation == run) runCatching { receive(endpoint, JSONObject(text)) } }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch { if (generation == run) disconnected() }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch {
                    if (generation == run) {
                        if (response?.code in setOf(401, 404)) {
                            stop()
                            error(if (response?.code == 404) "This Together server needs the pairing update." else "Your pairing connection has expired.")
                        } else disconnected()
                    }
                }
            }
        })
    }

    private fun disconnected() {
        resetChatSocket()
        socket = null
        mutable.value = mutable.value.copy(online = false, connected = false, ring = null)
        if (!listening) return
        retry = scope.launch {
            delay(reconnectDelay)
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(15_000)
            retry = null
            connect()
        }
    }

    private var lastResolvedRing: PairRing? = null
    private var cancelPending = false

    private fun parseRing(item: JSONObject, clockBase: Long): PairRing? {
        val wire = item.optString("kind")
        val kind = PairKind.fromWire(wire.removeSuffix("_silent")) ?: return null
        val remaining = item.optLong("remaining").coerceIn(0L, 30_000L)
        val until = clockBase + remaining
        val id = item.optString("id")
        val incoming = item.optBoolean("incoming")
        if (!id.matches(Regex("[a-f0-9]{16}")) || until <= SystemClock.elapsedRealtime() ||
            incomingDelivery.isResolved(id) || lifecycle.isFinished(id) || joinedCallId == id ||
            mutable.value.launch?.id == id || (incoming && suppressIncoming(id))) return null
        return PairRing(id, kind, incoming, until, wire.endsWith("_silent"), item.optBoolean("delivered"),
            item.optLong("started", System.currentTimeMillis()), item.optJSONObject("warmTicket"))
    }

    private fun receive(endpoint: String, message: JSONObject, fromSocket: Boolean = true,
        ringClockBase: Long = SystemClock.elapsedRealtime()) {
        when (message.getString("type")) {
            "pairState" -> {
                if (fromSocket) incomingDelivery.socketState()
                reconnectDelay = 1_000
                val verifiedChat = readChatPeer(endpoint, message)
                val reconnecting = fromSocket && !mutable.value.connected
                if (fromSocket) {
                    socketChat = message.optBoolean("socketChat")
                    recoverableCalls = message.optBoolean("recoverableCalls")
                }
                val changedChat = verifiedChat != chatPeer
                if (changedChat) setChatPeer(verifiedChat)
                val partner = message.optString("partner").takeUnless { it.isBlank() || it == "null" }
                val previousPartner = preferences.getString("partner", null)
                if (partner != previousPartner) savePartner(partner)
                val ring = message.optJSONObject("ring")?.let { parseRing(it, ringClockBase) }
                val pendingOutgoing = outgoingCallId
                if (ring?.incoming == false && pendingOutgoing != null && ring.kind == mutable.value.requesting) {
                    if (ring.id != pendingOutgoing) {
                        outgoingCallId = null
                        callConsent.clear()
                        send("cancel", JSONObject().put("id", ring.id))
                        error("The Together server changed the call ID. Update the backend and try again.")
                        return
                    }
                    outgoingCallId = null
                }
                if (ring?.incoming == true && ring.kind != PairKind.WATCH && TogetherActiveCallService.inCall.value) {
                    scope.launch { runCatching { post(endpoint, "answer", JSONObject().put("id", ring.id).put("busy", true)) } }
                    return
                }
                if (cancelPending && ring?.incoming == false) {
                    cancelPending = false
                    if (ring.kind != PairKind.WATCH) cancel(ring.id)
                }
                if (partner != null && (previousPartner != partner || reconnecting))
                    TogetherMessagingService.register(application)
                mutable.value = mutable.value.copy(connected = fromSocket || mutable.value.connected, partner = partner?.let(::displayedPartnerName), online = message.optBoolean("online"), reachableInBackground = message.optBoolean("reachableInBackground"), ring = ring, requesting = if (ring != null) null else mutable.value.requesting,
                    launch = mutable.value.launch.takeIf { partner != null },
                    vanishAvailable = false, vanishSession = null)
                if (ring?.incoming == true) {
                    val requested = crossedCallIntent
                    if (requested != null && requested.until > SystemClock.elapsedRealtime() && ring.kind != PairKind.WATCH) {
                        crossedCallIntent = null
                        answer(ring.id, true, voiceOnly = requested.kind == PairKind.AUDIO)
                    }
                } else TogetherIncomingNotifications.clear(application)
                if (verifiedChat != null) {
                    receiveCallState(endpoint, message.optJSONObject("call"))
                    if (fromSocket && reconnecting && recoverableCalls) scope.launch { flushCallEnds(endpoint) }
                }
                if (fromSocket && verifiedChat != null && (changedChat || reconnecting)) requestChatSync(reconcile = true)
            }
            "chatResponse" -> socketRequests[message.optString("requestId")]?.complete(message)
            "chatReceipts" -> {
                val peer = chatPeer ?: return
                if (message.optString("conversation") == peer.conversation) {
                    val statuses = message.optJSONArray("status") ?: return
                    scope.launch { chat.applyReceipts(peer, statuses) }
                }
            }
            "chatMessage" -> {
                val peer = chatPeer ?: return
                if (message.optString("conversation") != peer.conversation) return
                val row = message.optJSONObject("message") ?: return
                scope.launch {
                    try {
                        chat.receiveLive(peer, row)
                        requestChatSync()
                        if (mediaDownload() != MediaAutoDownload.Never && row.has("envelope"))
                            TogetherMessagingService.scheduleChatSync(application)
                    } catch (_: IOException) {
                        requestChatSync()
                    }
                }
            }
            "chatWake" -> if (message.optString("conversation") == chatPeer?.conversation) {
                requestChatSync(reconcile = true)
                if (mediaDownload() != MediaAutoDownload.Never) TogetherMessagingService.scheduleChatSync(application)
            }
            "chatTyping" -> if (chatPeer != null && message.optString("conversation") == chatPeer?.conversation) {
                typingJob?.cancel()
                mutable.value = mutable.value.copy(typing = true)
                typingJob = scope.launch { delay(4200); mutable.value = mutable.value.copy(typing = false) }
            }
            "callTerminal" -> receiveCallState(endpoint, message)
            "ringResult" -> {
                requestChatSync()
                val ring = mutable.value.ring
                val id = message.getString("id")
                rememberRingResolution(id)
                Log.i("TogetherDelivery", "event=ring_resolved call_id=$id outcome=${message.optString("outcome")}")
                if (ring?.id == id) {
                    lastResolvedRing = ring
                    val accepted = message.optString("outcome") == "accepted"
                    if (!accepted) callConsent.clear()
                    mutable.value = mutable.value.copy(ring = null,
                        failedIncomingVideo = if (!accepted && ring.incoming && ring.kind == PairKind.VIDEO)
                            ring.id else mutable.value.failedIncomingVideo)
                    if (!ring.incoming) when (message.getString("outcome")) {
                        "declined" -> error("Your partner declined.")
                        "missed" -> error("Your partner didnâ€™t answer.")
                    }
                }
            }
            "pairLaunch" -> {
                receiveLaunch(endpoint, message, recoverable = false)
            }
            "error" -> {
                cancelPending = false
                error(message.getString("message"))
            }
        }
    }

    private fun receiveLaunch(endpoint: String, message: JSONObject, recoverable: Boolean) {
        if (endpoint != server) return
        val kind = PairKind.fromWire(message.optString("kind")) ?: return
        val id = message.optString("id")
        if (lifecycle.isFinished(id) || joinedCallId == id || mutable.value.launch?.id == id) return
        val peerKey = consentPeer() ?: return
        val ticket = message.optJSONObject("ticket")?.takeIf { candidate ->
            listOf("room", "member", "token", "invite").all { (candidate.opt(it) as? String)?.isNotBlank() == true }
        } ?: return
        if (!callConsent.consume(peerKey, id, kind, SystemClock.elapsedRealtime())) {
            if (id == knownCallId || id == outgoingCallId || id == lastResolvedRing?.id) {
                error("The call launch could not be verified against your local approval.")
            }
            return
        }
        if (outgoingCallId == id) outgoingCallId = null
        if (!recoverable && knownCallId == id) {
            callMonitor?.cancel()
            knownCallId = null
            lifecycle = PairedCallLifecycle()
            mutable.value = mutable.value.copy(call = null)
        }
        chatPeer?.let { peer ->
            val incoming = message.optBoolean("incoming", lastResolvedRing?.incoming == true)
            val started = message.optLong("started", lastResolvedRing?.started ?: System.currentTimeMillis())
            scope.launch { chat.acceptedCall(peer, id, kind, incoming, started) }
        }
        val estimatedAcceptanceAt = message.optLong("acceptedAgo", -1).takeIf { it in 0..60_000L }
            ?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(1L) }
        rememberRingResolution(id)
        mutable.value = mutable.value.copy(requesting = null,
            ring = mutable.value.ring?.takeUnless { it.id == id },
            launch = PairLaunch(id, endpoint, kind, ticket, recoverable, estimatedAcceptanceAt, voiceOnlyJoinId == id))
    }

    private suspend fun callCommand(endpoint: String, id: String, type: String, fields: JSONObject = JSONObject()) =
        post(endpoint, "call", fields.put("id", id).put("type", type))

    private fun receiveCallReply(endpoint: String, id: String, response: JSONObject) {
        if (endpoint != server || id != knownCallId || lifecycle.isFinished(id)) return
        if (response.optJSONObject("ring")?.optBoolean("incoming") == true && crossedCallIntent != null) {
            receive(endpoint, response, fromSocket = false)
            return
        }
        val returnedRing = response.optJSONObject("ring")?.let { parseRing(it, SystemClock.elapsedRealtime()) }
        if (returnedRing?.id == id) mutable.value = mutable.value.copy(ring = returnedRing, requesting = null)
        val legacy = response.optJSONObject("legacyLaunch")?.takeIf { it.optString("id") == id }
        if (legacy != null) receiveLaunch(endpoint, legacy, recoverable = false)
        else receiveCallState(endpoint, response.optJSONObject("call"))
    }

    private fun identifyCall(id: String, kind: PairKind, phase: CallPhase) {
        knownCallId?.takeIf { it != id && !lifecycle.isFinished(it) }?.let { finishCall(it, "cancel") }
        callMonitor?.cancel()
        localCallProgress = null
        knownCallId = id
        knownCallKind = kind
        lifecycle.observe(PairedCallState(id, phase))
        mutable.value = mutable.value.copy(call = lifecycle.current)
    }

    private fun receiveCallState(endpoint: String, json: JSONObject?) {
        val id = json?.optString("id") ?: return
        if (endpoint != server || id != knownCallId || chatPeer == null) return
        val phase = CallPhase.fromWire(json.optString("phase")) ?: return
        if (!lifecycle.observe(PairedCallState(id, phase, json.optLong("revision")))) return
        if (phase.terminal) {
            mutable.value = mutable.value.copy(call = lifecycle.current, requesting = null,
                ring = mutable.value.ring?.takeUnless { it.id == id },
                launch = mutable.value.launch?.takeUnless { it.id == id },
                failedIncomingVideo = id.takeIf { json.optBoolean("incoming") } ?: mutable.value.failedIncomingVideo,
                error = if (phase == CallPhase.Failed) "Couldn’t connect the call." else mutable.value.error)
            callConsent.clear()
            TogetherActiveCallService.terminatePairedCall(id)
            return
        }
        if (phase >= CallPhase.Accepted) {
            mutable.value = mutable.value.copy(call = lifecycle.current,
                requesting = null, ring = mutable.value.ring?.takeUnless { it.id == id })
        }
        json.optJSONObject("launch")?.let { receiveLaunch(endpoint, it, recoverable = true) }
    }

    private fun monitorCall(endpoint: String, id: String, until: Long) {
        callMonitor?.cancel()
        callMonitor = scope.launch {
            var reported: String? = null
            while (knownCallId == id && server == endpoint && !lifecycle.isFinished(id)) {
                try {
                    val response = callCommand(endpoint, id, "status")
                    receiveCallReply(endpoint, id, response)
                    val phase = lifecycle.current?.phase
                    if (phase != null && phase >= CallPhase.Verifying && phase < CallPhase.Ending) {
                        val stage = localCallProgress
                        if (stage != null && stage != reported) {
                            receiveCallState(endpoint, callCommand(endpoint, id, "progress",
                                JSONObject().put("stage", "verified")).optJSONObject("call"))
                            if (stage != "verified" && !lifecycle.isFinished(id)) {
                                receiveCallState(endpoint, callCommand(endpoint, id, "progress",
                                    JSONObject().put("stage", stage)).optJSONObject("call"))
                            }
                            reported = stage
                        }
                    }
                } catch (_: IOException) { }
                if (SystemClock.elapsedRealtime() >= until && lifecycle.current?.phase?.let { it < CallPhase.Connected } == true) {
                    finishCall(id, "fail")
                    break
                }
                delay(if (lifecycle.current?.phase == CallPhase.Connected) 4500 else 1100)
            }
        }
    }

    fun reportCallProgress(id: String?, stage: String) {
        if (id != null && id == knownCallId && !lifecycle.isFinished(id)) localCallProgress = stage
    }

    fun finishCall(id: String?, operation: String) {
        if (id == null || id != knownCallId || lifecycle.isFinished(id)) return
        val endpoint = server ?: return
        val conversation = conversationId ?: return
        val phase = if (operation == "fail") CallPhase.Failed else CallPhase.Ended
        lifecycle.observe(PairedCallState(id, phase))
        callConsent.clear()
        mutable.value = mutable.value.copy(call = lifecycle.current, requesting = null,
            ring = mutable.value.ring?.takeUnless { it.id == id }, launch = mutable.value.launch?.takeUnless { it.id == id })
        if (!recoverableCalls) return
        val entry = JSONObject().put("endpoint", endpoint).put("conversation", conversation)
            .put("type", operation).putOpt("kind", knownCallKind?.wire).put("created", System.currentTimeMillis())
        pendingEnds.edit().putString(id, entry.toString()).apply()
        TogetherMessagingService.scheduleCallEnd(application)
        scope.launch { flushCallEnds(endpoint) }
    }

    suspend fun syncCallEnds(): Boolean = withContext(Dispatchers.Main.immediate) {
        val endpoint = server ?: return@withContext true
        if (conversationId == null && state.value.partner != null) return@withContext false
        flushCallEnds(endpoint)
        pendingEnds.all.values.none { value ->
            val entry = (value as? String)?.let { runCatching { JSONObject(it) }.getOrNull() }
            entry?.optString("endpoint") == endpoint && entry.optString("conversation") == conversationId
        }
    }

    private val endSync = kotlinx.coroutines.sync.Mutex()
    private suspend fun flushCallEnds(endpoint: String) = endSync.withLock {
        for ((id, value) in pendingEnds.all) {
            val entry = (value as? String)?.let(::JSONObject) ?: continue
            if (System.currentTimeMillis() - entry.optLong("created") > 86_400_000L) {
                pendingEnds.edit().remove(id).apply()
                continue
            }
            if (endpoint != entry.optString("endpoint") || conversationId != entry.optString("conversation")) continue
            for (attempt in 0..2) {
                try {
                    callCommand(endpoint, id, entry.getString("type"), JSONObject().putOpt("kind", entry.opt("kind")))
                    pendingEnds.edit().remove(id).apply()
                    break
                } catch (_: IOException) {
                    if (attempt < 2) delay(400L shl attempt)
                }
            }
        }
    }

    private fun send(type: String, body: JSONObject): Boolean {
        if (mutable.value.connected && socket?.send(body.put("type", type).toString()) == true) return true
        error("Reconnect to Together and try again.")
        return false
    }

    private data class CrossedCallIntent(val kind: PairKind, val until: Long)
    private var crossedCallIntent: CrossedCallIntent? = null
    private var voiceOnlyJoinId: String? = null

    fun ring(kind: PairKind, room: JSONObject? = null, silent: Boolean = false) {
        val incoming = mutable.value.ring?.takeIf { it.incoming && it.kind != PairKind.WATCH }
        if (incoming != null && kind != PairKind.WATCH) {
            answer(incoming.id, true, voiceOnly = kind == PairKind.AUDIO)
            return
        }
        if (knownCallId?.let { !lifecycle.isFinished(it) } == true || cancelPending || mutable.value.requesting != null || mutable.value.ring != null || mutable.value.launch != null ||
            kind != PairKind.WATCH && TogetherActiveCallService.inCall.value) return
        cancelPending = false
        crossedCallIntent = kind.takeUnless { it == PairKind.WATCH }
            ?.let { CrossedCallIntent(it, SystemClock.elapsedRealtime() + 8_000L) }
        val attempt = ++requestGeneration
        val id = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        mutable.value = mutable.value.copy(requesting = kind, requestingSilent = silent, error = null)
        val payload = (room ?: JSONObject()).put("id", id)
            .put("warmCall", kind != PairKind.WATCH)
            .put("kind", if (silent && kind != PairKind.WATCH) "${kind.wire}_silent" else kind.wire)
        val endpoint = server
        val peer = consentPeer()
        if (peer == null) {
            error("The paired device could not be verified. Reconnect to Together and try again.")
            return
        }
        if (kind != PairKind.WATCH && recoverableCalls && endpoint != null) {
            identifyCall(id, kind, CallPhase.Requesting)
            // identifyCall may terminate a previous attempt and clear its grant.
            callConsent.allow(peer, id, kind, SystemClock.elapsedRealtime() + 92_000L)
            scope.launch {
                for (retry in 0..2) {
                    if (knownCallId != id || lifecycle.isFinished(id)) return@launch
                    try {
                        receiveCallReply(endpoint, id, callCommand(endpoint, id, "ring", payload))
                        if (knownCallId == id && !lifecycle.isFinished(id))
                            monitorCall(endpoint, id, SystemClock.elapsedRealtime() + 90_000L)
                        return@launch
                    } catch (failure: IOException) {
                        if (retry == 2) {
                            finishCall(id, "cancel")
                            error(failure.message ?: "The call request could not be delivered.")
                        } else delay(400L shl retry)
                    }
                }
            }
            return
        }
        outgoingCallId = id
        callConsent.allow(peer, id, kind, SystemClock.elapsedRealtime() + 75_000L)
        if (!send("ring", payload)) {
            outgoingCallId = null
            callConsent.clear()
            mutable.value = mutable.value.copy(requesting = null)
            return
        }
        scope.launch {
            delay(10000)
            if (attempt == requestGeneration && mutable.value.requesting != null) {
                outgoingCallId = null
                callConsent.clear()
                mutable.value = mutable.value.copy(requesting = null, error = "The call request was not acknowledged. Please try again.")
            }
        }
    }
    fun answer(id: String, accepted: Boolean, voiceOnly: Boolean = false): Boolean {
        val ring = mutable.value.ring?.takeIf { it.incoming && it.id == id && it.until > SystemClock.elapsedRealtime() } ?: return false
        crossedCallIntent = null
        voiceOnlyJoinId = id.takeIf { accepted && voiceOnly }
        val kind = ring.kind
        val busy = TogetherActiveCallService.inCall.value && kind != PairKind.WATCH
        if (accepted && !busy) {
            val peer = consentPeer() ?: return false
            callConsent.allow(peer, id, kind, ring.until + 45_000L)
        } else callConsent.clear()
        val payload = JSONObject().put("id", id).put("accepted", accepted && !busy).put("busy", busy)
        Log.i("TogetherDelivery", "event=answer_requested call_id=$id accept=${accepted && !busy} busy=$busy")
        val endpoint = server
        if (kind != PairKind.WATCH && recoverableCalls && endpoint != null) {
            if (accepted && !busy) {
                identifyCall(id, kind, CallPhase.Ringing)
                consentPeer()?.let { callConsent.allow(it, id, kind, SystemClock.elapsedRealtime() + 68_000L) }
            }
            scope.launch {
                for (retry in 0..2) {
                    if (accepted && !busy && (knownCallId != id || lifecycle.isFinished(id))) return@launch
                    try {
                        receiveCallReply(endpoint, id, callCommand(endpoint, id, "answer",
                            payload.put("recoverable", true)))
                        if (accepted && !busy && knownCallId == id && !lifecycle.isFinished(id)) {
                            monitorCall(endpoint, id, SystemClock.elapsedRealtime() + 65_000L)
                        }
                        return@launch
                    } catch (failure: IOException) {
                        if (accepted && !busy && (knownCallId != id || lifecycle.isFinished(id))) return@launch
                        if (retry == 2) {
                            if (knownCallId == id) finishCall(id, "fail")
                            error(failure.message ?: "The call answer could not be delivered.")
                        } else delay(400L shl retry)
                    }
                }
            }
            return true
        }
        return send("answer", payload).also { if (!it) callConsent.clear() }
    }
    fun cancelPendingCall() {
        crossedCallIntent = null
        if (mutable.value.requesting == null) return
        if (knownCallId != null && lifecycle.current?.phase == CallPhase.Requesting) {
            finishCall(knownCallId, "cancel")
            return
        }
        cancelPending = true
        outgoingCallId = null
        callConsent.clear()
        mutable.value = mutable.value.copy(requesting = null)
        scope.launch { delay(10_000); cancelPending = false }
    }

    fun cancel(id: String): Boolean {
        if (id == knownCallId && !lifecycle.isFinished(id)) {
            finishCall(id, "cancel")
            return true
        }
        callConsent.clear()
        outgoingCallId = null
        return send("cancel", JSONObject().put("id", id))
    }
    fun joined(launch: PairLaunch) {
        joinedCallId = launch.id
        if (mutable.value.launch?.id == launch.id) mutable.value = mutable.value.copy(launch = null)
        if (!launch.recoverable) send("ack", JSONObject().put("id", launch.id))
    }
    fun error(text: String?) { mutable.value = mutable.value.copy(error = text, requesting = if (text != null) null else mutable.value.requesting) }
}
