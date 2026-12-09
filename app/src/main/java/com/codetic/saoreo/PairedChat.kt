package com.codetic.saoreo

import android.content.Context
import android.content.ContentValues
import android.net.Uri
import java.io.File
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.nimbusds.jose.EncryptionMethod
import com.nimbusds.jose.JWEAlgorithm
import com.nimbusds.jose.JWEHeader
import com.nimbusds.jose.JWEObject
import com.nimbusds.jose.Payload
import com.nimbusds.jose.crypto.DirectDecrypter
import com.nimbusds.jose.crypto.DirectEncrypter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey

internal data class ChatPeer(val conversation: String, val self: String, val partner: String)
internal data class PairedMessage(
    val id: String, val body: String, val outgoing: Boolean, val time: Long, val status: Int,
    val attachment: ChatAttachment? = null,
    val reply: ChatReference? = null, val edited: Boolean = false, val deleted: Boolean = false,
    val reactions: List<String> = emptyList(), val ownReaction: String? = null, val seen: Boolean = true, val call: PairedCallEntry? = null, val played: Boolean = false,
    val callSession: String? = null, val remoteTransferState: String? = null,
    val stickerSource: String? = null,
)

internal data class PairedPhotoChoices(val conversation: String, val partnerPhoto: String?, val myPhoto: String?,
    val partnerName: String?, val myName: String?)

internal data class ChatReference(val id: String, val outgoing: Boolean, val preview: String)
internal const val STICKER_LIBRARY_EVENT = "sticker_library"
internal enum class SharedChatTab { Media, Files, Links, Voice }
internal enum class ChatAction(val wire: String) { EDIT("edit"), DELETE("delete"), REACT("react") }
internal val chatReactions = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

internal data class PairedCallEntry(
    val id: String, val kind: PairKind, val incoming: Boolean, val time: Long,
    val outcome: String, val connected: Long = 0L, val duration: Long = 0L, val ended: Long = 0L, val silent: Boolean = false,
) {
    val title: String get() = when (outcome) {
        "missed" -> "Missed ${kind.title.lowercase()}"
        "completed", "accepted", "connected" -> kind.title
        else -> "${kind.title} · ${outcome.replaceFirstChar(Char::uppercaseChar)}"
    }
}

internal class PairedChat(private val context: Context, private val databaseName: String = "paired-chat-v1.db",
    private val deriveKey: ((ChatPeer, String, String) -> ByteArray)? = null) {
    private val attachments = PairedAttachments(context)
    private val activeUploads = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, java.util.concurrent.atomic.AtomicBoolean>()
    val transferProgress get() = attachments.progress
    private val database = object : SQLiteOpenHelper(context, databaseName, null, 9) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE message (
                conversation TEXT NOT NULL, id TEXT NOT NULL, body TEXT NOT NULL,
                outgoing INTEGER NOT NULL, time INTEGER NOT NULL, status INTEGER NOT NULL,
                envelope TEXT, attachment TEXT, delivered INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL DEFAULT 0,
                read_ack INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(conversation, outgoing, id)
            )""")
            db.execSQL("CREATE INDEX chat_time ON message(conversation, time, id)")
            addActions(db)
            addCalls(db)
            addSyncState(db)
            addCallSession(db)
            addPreparationSource(db)
            addMediaQuality(db)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) db.execSQL("ALTER TABLE message ADD COLUMN attachment TEXT")
            if (oldVersion < 3) addActions(db)
            if (oldVersion < 4) addCalls(db)
            else if (oldVersion < 5) {
                db.execSQL("ALTER TABLE paired_call ADD COLUMN ended INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE paired_call ADD COLUMN silent INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 6) addSyncState(db)
            if (oldVersion < 7) addCallSession(db)
            if (oldVersion < 8) addPreparationSource(db)
            if (oldVersion < 9) addMediaQuality(db)
        }
        private fun addMediaQuality(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN compress_media INTEGER NOT NULL DEFAULT 0")
        }
        private fun addPreparationSource(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN source_uri TEXT")
        }
        private fun addCallSession(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN call_session TEXT")
            db.execSQL("CREATE INDEX chat_call_session ON message(conversation,call_session,time)")
        }

        private fun addSyncState(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE paired_call ADD COLUMN notified INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE TABLE call_sync (conversation TEXT PRIMARY KEY,cursor TEXT NOT NULL)")
            db.execSQL("CREATE INDEX missed_call_notice ON paired_call(conversation,incoming,outcome,silent,notified,time)")
        }

        private fun addCalls(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE paired_call (
                conversation TEXT NOT NULL,id TEXT NOT NULL,kind TEXT NOT NULL,incoming INTEGER NOT NULL,
                time INTEGER NOT NULL,outcome TEXT NOT NULL,connected INTEGER NOT NULL DEFAULT 0,
                duration INTEGER NOT NULL DEFAULT 0, ended INTEGER NOT NULL DEFAULT 0, silent INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(conversation,id)
            )""")
            db.execSQL("CREATE INDEX paired_call_time ON paired_call(conversation,time DESC)")
        }

        private fun addActions(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN reply TEXT")
            db.execSQL("ALTER TABLE message ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE message ADD COLUMN event TEXT")
            db.execSQL("ALTER TABLE message ADD COLUMN target TEXT")
            db.execSQL("ALTER TABLE message ADD COLUMN target_outgoing INTEGER")
            db.execSQL("ALTER TABLE message ADD COLUMN revision INTEGER")
            db.execSQL("CREATE INDEX chat_action ON message(conversation,target,target_outgoing,event,outgoing,revision)")
        }
    }
    private val lock = Mutex()
    private val textOutbox = Mutex()
    private val preparationSlots = Semaphore(2)
    private val stickerPreparation = Semaphore(1)
    private val downloads = ChatDownloads(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO))
    val downloadStates get() = downloads.states
    private val preparing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val mutable = MutableStateFlow(emptyList<PairedMessage>())
    val messages = mutable.asStateFlow()
    private val mutablePhotos = MutableStateFlow<PairedPhotoChoices?>(null)
    val photos = mutablePhotos.asStateFlow()
    private val mutableCalls = MutableStateFlow(emptyList<PairedCallEntry>())
    val calls = mutableCalls.asStateFlow()
    private var callLimit = 80
    private var active: ChatPeer? = null
    private var limit = 80
    private val idPattern = Regex("[a-f0-9]{32}")

    suspend fun activate(peer: ChatPeer?) = onDatabase {
        if (peer != active) {
            ChatThumbnailCache.clear()
            downloads.retainConversation(peer?.conversation)
            limit = 80
            callLimit = 80
        }
        active = peer
        publish()
        publishCalls()
    }

    suspend fun older() = onDatabase {
        limit += 80
        publish()
    }

    suspend fun replyOriginal(reference: ChatReference): PairedMessage? = onDatabase {
        val peer = active ?: return@onDatabase null
        readMessages(peer, 1, reference = reference).singleOrNull()
    }

    suspend fun revealReplyOriginal(reference: ChatReference): Boolean = onDatabase {
        val peer = active ?: return@onDatabase false
        if (mutable.value.any { it.id == reference.id && it.outgoing == reference.outgoing }) return@onDatabase true
        val count = database.readableDatabase.rawQuery(
            """SELECT count(*) FROM message WHERE conversation=? AND hidden=0 AND event IS NULL
                AND time >= (SELECT time FROM message WHERE conversation=? AND id=? AND outgoing=?
                    AND hidden=0 AND event IS NULL)""",
            arrayOf(peer.conversation, peer.conversation, reference.id, if (reference.outgoing) "1" else "0"),
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        if (count == 0) return@onDatabase false
        limit = maxOf(limit, count)
        publish()
        true
    }

    suspend fun olderCalls() = onDatabase {
        callLimit += 80
        publishCalls()
    }

    suspend fun callMedia(peer: ChatPeer, id: String, connectedAt: Long, duration: Long, ended: Boolean) = onDatabase {
        val db = database.writableDatabase
        db.execSQL("""UPDATE paired_call SET connected=?, duration=?, outcome=?, ended=? WHERE conversation=? AND id=?""",
            arrayOf<Any>(connectedAt, duration, if (!ended) "connected" else if (connectedAt > 0) "completed" else "failed",
                if (ended) System.currentTimeMillis() else 0L, peer.conversation, id))
        publishCalls()
    }

    suspend fun acceptedCall(peer: ChatPeer, id: String, kind: PairKind, incoming: Boolean, time: Long) = onDatabase {
        if (kind == PairKind.WATCH) return@onDatabase
        recordCall(database.writableDatabase, peer, id, kind, incoming, time, "accepted")
        publishCalls()
    }

    private fun recordCall(db: SQLiteDatabase, peer: ChatPeer, id: String, kind: PairKind, incoming: Boolean,
        time: Long, outcome: String, ended: Long = 0L, silent: Boolean = false) {
        db.insertWithOnConflict("paired_call", null, ContentValues().apply {
            put("conversation", peer.conversation)
            put("id", id)
            put("kind", kind.wire)
            put("incoming", if (incoming) 1 else 0)
            put("time", time)
            put("outcome", outcome)
            put("ended", ended)
            put("silent", if (silent) 1 else 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    suspend fun missedCalls(peer: ChatPeer): List<PairedCallEntry> = onDatabase {
        database.readableDatabase.rawQuery("""SELECT id,kind,time FROM paired_call WHERE conversation=?
            AND incoming=1 AND outcome='missed' AND silent=0 AND notified=0 ORDER BY time,id LIMIT 50""",
            arrayOf(peer.conversation)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val kind = PairKind.fromWire(cursor.getString(1)) ?: continue
                    add(PairedCallEntry(cursor.getString(0), kind, true, cursor.getLong(2), "missed"))
                }
            }
        }
    }

    suspend fun missedNotified(peer: ChatPeer, id: String) = onDatabase {
        database.writableDatabase.execSQL("UPDATE paired_call SET notified=1 WHERE conversation=? AND id=?",
            arrayOf(peer.conversation, id))
    }

    suspend fun applyReceipts(peer: ChatPeer, statuses: JSONArray) = onDatabase {
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            for (i in 0 until statuses.length()) {
                val row = statuses.optJSONObject(i) ?: continue
                val id = row.optString("id").takeIf(idPattern::matches) ?: continue
                writeStatus(peer, id, row)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        publish()
    }

    private fun publishCalls() {
        val peer = active
        val hidden = peer?.let { context.getSharedPreferences("paired-hidden-calls", Context.MODE_PRIVATE)
            .getStringSet(it.conversation, emptySet()) }.orEmpty()
        mutableCalls.value = if (peer == null) emptyList() else database.readableDatabase.rawQuery(
            "SELECT id,kind,incoming,time,outcome,connected,duration,ended,silent FROM paired_call WHERE conversation=? ORDER BY time DESC LIMIT ?",
            arrayOf(peer.conversation, callLimit.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val kind = PairKind.fromWire(cursor.getString(1)) ?: continue
                    if (cursor.getString(0) in hidden) continue
                    add(PairedCallEntry(cursor.getString(0), kind, cursor.getInt(2) == 1, cursor.getLong(3),
                        cursor.getString(4), cursor.getLong(5), cursor.getLong(6), cursor.getLong(7), cursor.getInt(8) == 1))
                }
            }
        }
    }

    suspend fun enqueue(peer: ChatPeer, text: String, reply: ChatReference? = null, callSession: String? = null): Boolean = onDatabase {
        if (peer != active || text.isBlank() || text.length > 2000) return@onDatabase false
        insertOutgoing(peer, newId(), text, key(peer, peer.self), null, reply, callSession = callSession)
    }

    suspend fun enqueueAttachment(peer: ChatPeer, uri: Uri, duration: Long, waveform: List<Int>, reply: ChatReference? = null, caption: String = "", album: String? = null, callSession: String? = null, albumIndex: Int? = null): Boolean {
        if (!onDatabase { peer == active }) return false
        val id = newId()
        val localKey = withContext(Dispatchers.IO) { key(peer, peer.self) }
        var committed = false
        try {
            val attachment = attachments.stage(peer, withContext(Dispatchers.IO) { key(peer, peer.self, "attachment") },
                id, uri, duration > 0, duration, waveform).copy(album = album, albumIndex = albumIndex)
            return onDatabase {
                if (peer != active) return@onDatabase false
                val descriptor = if (caption.encodeToByteArray().size > 2700) attachment.copy(thumbnail = null) else attachment
                insertOutgoing(peer, id, if (caption.isNotBlank()) caption else if (attachment.voice) "Voice note" else attachment.name, localKey, descriptor, reply, callSession = callSession)
                    .also { committed = it }
            }
        } finally {
            if (!committed) withContext(kotlinx.coroutines.NonCancellable) { attachments.discardOutgoing(peer, id) }
        }
    }

    suspend fun reserveVoice(peer: ChatPeer, note: RecordedNote, reply: ChatReference?, session: String?): String? =
        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            if (!onDatabase { peer == active }) return@withContext null
            val id = newId()
            var saved = false
            try {
                val item = attachments.reserveVoice(peer, id, note)
                onDatabase {
                    if (peer != active) return@onDatabase null
                    database.writableDatabase.insertOrThrow("message", null, ContentValues().apply {
                        put("conversation", peer.conversation)
                        put("id", id)
                        put("body", "Voice note")
                        put("outgoing", 1)
                        put("time", System.currentTimeMillis())
                        put("status", -2)
                        put("attachment", item.json().toString())
                        put("source_uri", Uri.fromFile(attachments.voiceDraftFile(peer, id)).toString())
                        put("call_session", session?.takeIf(::validCallChatSession))
                        reply?.let { put("reply", JSONObject().put("id", it.id).put("own", it.outgoing)
                            .put("preview", it.preview.take(120)).toString()) }
                    })
                    saved = true
                    publish()
                    id
                }
            } finally {
                if (!saved) attachments.voiceDraftFile(peer, id).delete()
            }
        }

    /** Reserve the full group in one transaction before doing any expensive encryption. */
    suspend fun reserveAlbum(peer: ChatPeer, uris: List<Uri>, album: String?, reply: ChatReference?, caption: String, session: String?,
        normalQuality: Boolean = false, privateItems: Set<Uri> = emptySet(), sticker: Boolean = false, stickerPack: String? = null): List<String> {
        if (uris.isEmpty() || uris.size > 20) return emptyList()
        val drafts = withContext(Dispatchers.IO) {
            uris.mapIndexed { index, uri ->
                if (uri.scheme == "content") runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val id = if (stickerPack == null) newId() else uri.lastPathSegment.orEmpty()
                    .substringBeforeLast('.').replace("-", "").also { require(idPattern.matches(it)) }
                uri to attachments.placeholder(id, uri, album, index, uris.size, uri in privateItems, sticker)
            }
        }
        return onDatabase {
            if (peer != active) return@onDatabase emptyList()
            val db = database.writableDatabase
            db.beginTransaction()
            try {
                val now = System.currentTimeMillis()
                drafts.forEachIndexed { index, (uri, item) ->
                    val text = when {
                        stickerPack != null -> stickerPack
                        sticker -> "Sticker"
                        index == 0 && caption.isNotBlank() -> caption
                        else -> item.name
                    }
                    db.insertWithOnConflict("message", null, ContentValues().apply {
                        put("conversation", peer.conversation); put("id", item.id); put("body", text)
                        put("outgoing", 1); put("time", now + index); put("status", -2)
                        put("attachment", item.json().toString()); put("source_uri", uri.toString())
                        put("compress_media", if (normalQuality) 1 else 0)
                        if (stickerPack != null) {
                            putEvent(JSONObject().put("type", STICKER_LIBRARY_EVENT).put("target", item.id)
                                .put("own", true).put("revision", now), true)
                        }
                        put("call_session", session?.takeIf(::validCallChatSession))
                        if (index == 0) reply?.let { put("reply", JSONObject().put("id", it.id)
                            .put("own", it.outgoing).put("preview", it.preview.take(120)).toString()) }
                    }, if (stickerPack == null) SQLiteDatabase.CONFLICT_ABORT else SQLiteDatabase.CONFLICT_IGNORE)
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            publish()
            drafts.map { it.second.id }
        }
    }

    suspend fun prepareReserved(peer: ChatPeer, id: String, sticker: Boolean = false): Boolean =
        (if (sticker) stickerPreparation else preparationSlots).withPermit {
        if (!preparing.add(id)) return@withPermit false
        val preparationKey = peer.conversation to id
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        var committed = false
        var started = false
        var voiceSource: File? = null
        try {
            val row = onDatabase {
                if (peer != active) null else database.readableDatabase.rawQuery(
                    "SELECT source_uri,attachment,body,reply,call_session,compress_media,event,revision FROM message WHERE conversation=? AND id=? AND outgoing=1 AND status=-2",
                    arrayOf(peer.conversation, id)).use { cursor ->
                    if (cursor.moveToFirst()) List(8) { cursor.getString(it) } else null
                }
            } ?: return@withPermit false
            val draft = ChatAttachment.parse(JSONObject(row[1])) ?: return@withPermit false
            val source = Uri.parse(row[0])
            if (draft.voice) {
                voiceSource = attachments.voiceDraftFile(peer, id)
                check(source == Uri.fromFile(voiceSource))
            }
            if (activeUploads.putIfAbsent(preparationKey, cancelled) != null) return@withPermit false
            started = true
            attachments.discardOutgoing(peer, id)
            val item = attachments.stage(peer, withContext(Dispatchers.IO) { key(peer, peer.self, "attachment") },
                id, source, draft.voice, draft.duration, draft.waveform, normalQuality = row[5] == "1", privateMedia = draft.privateMedia, sticker = draft.sticker) { !cancelled.get() }
                .copy(album = draft.album, albumIndex = draft.albumIndex, albumCount = draft.albumCount)
            val descriptor = if (row[2].encodeToByteArray().size > 2700) item.copy(thumbnail = null) else item
            onDatabase {
                if (peer != active) return@onDatabase
                val text = if (row[2] == draft.name) item.name else row[2]
                val clear = JSONObject().put("id", id).put("text", text).put("attachment", descriptor.json())
                if (row[6] == STICKER_LIBRARY_EVENT) clear.put("event", JSONObject()
                    .put("type", STICKER_LIBRARY_EVENT).put("target", id).put("own", true).put("revision", row[7].toLong()))
                row[3]?.let { clear.put("reply", JSONObject(it)) }
                row[4]?.let { clear.put("callSession", it) }
                committed = database.writableDatabase.update("message", ContentValues().apply {
                    put("body", text); put("attachment", descriptor.json().toString())
                    put("envelope", encryptChatEnvelope(key(peer, peer.self), clear.toString()))
                    put("status", 0)
                    if (!item.sticker) putNull("source_uri")
                }, "conversation=? AND id=? AND outgoing=1 AND status=-2", arrayOf(peer.conversation, id)) > 0
                publish()
            }
            committed
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            onDatabase {
                database.writableDatabase.execSQL("UPDATE message SET status=-1 WHERE conversation=? AND id=? AND outgoing=1 AND status=-2",
                    arrayOf(peer.conversation, id))
                publish()
            }
            false
        } finally {
            if (started) withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                if (committed) voiceSource?.delete()
                else attachments.discardOutgoing(peer, id)
            }
            preparing.remove(id)
            activeUploads.remove(preparationKey, cancelled)
        }
    }

    suspend fun pendingPreparation(peer: ChatPeer, sticker: Boolean = false): List<String> = onDatabase {
        val stickerValue = if (sticker) 1 else 0
        ids(peer, "outgoing=1 AND status=-2 AND source_uri IS NOT NULL AND coalesce(json_extract(attachment,'$.sticker'),0)=$stickerValue")
    }

    private val mutableStickerLibrary = MutableStateFlow(emptyList<PairedMessage>())
    val stickerLibrary = mutableStickerLibrary.asStateFlow()

    suspend fun downloadStickerLibrary(peer: ChatPeer, known: Set<String>, transfer: suspend (AttachmentRequest) -> String,
        onAvailable: suspend (PairedMessage, File) -> Unit) {
        val incoming = onDatabase {
            if (active != peer) emptyList() else mutableStickerLibrary.value.filter { !it.outgoing && it.id !in known }
        }
        for (message in incoming) {
            try { onAvailable(message, openAttachment(peer, message, transfer = transfer)) }
            catch (error: ChatHttpError) { if (error.code !in setOf(404, 410)) throw error }
        }
    }

    suspend fun recoverCachedLibraryStickers(known: Set<String>): List<Pair<PairedMessage, File>> {
        val records = onDatabase {
            database.readableDatabase.rawQuery("""SELECT conversation,id,body,time,attachment FROM message
                WHERE event=? AND outgoing=0 ORDER BY time DESC""", arrayOf(STICKER_LIBRARY_EVENT)).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(1)
                        if (id in known) continue
                        val item = ChatAttachment.parse(JSONObject(cursor.getString(4))) ?: continue
                        add(cursor.getString(0) to PairedMessage(id, cursor.getString(2), false,
                            cursor.getLong(3), 2, item))
                    }
                }
            }
        }
        return withContext(Dispatchers.IO) {
            records.mapNotNull { (conversation, message) ->
                attachments.cachedLibrarySticker(conversation, checkNotNull(message.attachment))?.let { message to it }
            }
        }
    }

    suspend fun cancelSavedStickerShares(peer: ChatPeer, ids: Set<String>) = onDatabase {
        val db = database.writableDatabase
        for (id in ids) activeUploads[peer.conversation to id]?.set(true)
        for (batch in ids.chunked(100)) {
            val slots = batch.joinToString(",") { "?" }
            db.execSQL("""UPDATE message SET status=-3 WHERE conversation=? AND event=?
                AND outgoing=1 AND status IN (-2,0) AND id IN ($slots)""",
                (listOf(peer.conversation, STICKER_LIBRARY_EVENT) + batch).toTypedArray())
        }
        publish()
    }

    suspend fun pendingMediaEvents(peer: ChatPeer): Boolean = onDatabase {
        ids(peer, "outgoing=1 AND status=0 AND event='media_state'").isNotEmpty()
    }

    suspend fun hide(peer: ChatPeer, items: List<PairedMessage>) = onDatabase {
        if (peer != active) return@onDatabase
        val db = database.writableDatabase
        val callIds = items.mapNotNull { it.call?.id }
        if (callIds.isNotEmpty()) {
            val prefs = context.getSharedPreferences("paired-hidden-calls", Context.MODE_PRIVATE)
            val hidden = prefs.getStringSet(peer.conversation, emptySet()).orEmpty()
            prefs.edit().putStringSet(peer.conversation, hidden + callIds).apply()
            publishCalls()
        }
        for (item in items.filter { it.call == null }) {
            if (item.outgoing && item.attachment != null) activeUploads[peer.conversation to item.id]?.set(true)
            db.execSQL("""UPDATE message SET hidden=1,
                status=CASE WHEN outgoing=1 AND attachment IS NOT NULL AND status IN (0,-2,-1) THEN -3 ELSE status END
                WHERE conversation=? AND id=? AND outgoing=? AND event IS NULL""",
                arrayOf<Any>(peer.conversation, item.id, if (item.outgoing) 1 else 0))
        }
        publish()
    }

    suspend fun act(peer: ChatPeer, item: PairedMessage, action: ChatAction, value: String): Boolean = onDatabase {
        if (peer != active || item.deleted || (action != ChatAction.REACT && !item.outgoing) ||
            (action == ChatAction.EDIT && (item.attachment != null || value.isBlank() || value.length > 2000)) ||
            (action == ChatAction.REACT && value.isNotEmpty() && value !in chatReactions)) return@onDatabase false
        enqueueEvent(peer, action.wire, item.id, item.outgoing, value)
    }

    suspend fun voicePlayed(peer: ChatPeer, item: PairedMessage): Boolean = onDatabase {
        if (peer != active || item.outgoing || item.deleted || item.attachment?.voice != true) return@onDatabase false
        val db = database.readableDatabase
        val alreadyQueued = db.rawQuery("""SELECT 1 FROM message WHERE conversation=? AND event='played'
            AND outgoing=1 AND target=? AND target_outgoing=0 AND status>=0 LIMIT 1""",
            arrayOf(peer.conversation, item.id)).use { it.moveToFirst() }
        if (alreadyQueued) return@onDatabase false
        enqueueEvent(peer, "played", item.id, false, "")
    }

    suspend fun choosePhoto(peer: ChatPeer, value: String): Boolean = onDatabase {
        if (peer != active || !validPhotoChoice(value)) return@onDatabase false
        enqueueEvent(peer, "profile_photo", peer.conversation, false, value)
    }

    suspend fun updateProfile(peer: ChatPeer, event: String, value: String): Boolean = onDatabase {
        if (peer != active || when (event) {
                "profile_name" -> !validProfileName(value)
                "profile_own_photo" -> !validPhotoChoice(value)
                else -> true
            }) return@onDatabase false
        enqueueEvent(peer, event, peer.conversation, true, value)
    }

    private fun enqueueEvent(peer: ChatPeer, type: String, target: String, own: Boolean, value: String): Boolean {
        val db = database.writableDatabase
        val revision = db.rawQuery("SELECT coalesce(max(revision),0)+1 FROM message WHERE conversation=? AND outgoing=1",
            arrayOf(peer.conversation)).use { it.moveToFirst(); it.getLong(0) }
        val event = JSONObject().put("type", type).put("target", target).put("own", own).put("revision", revision)
        return insertOutgoing(peer, newId(), value, key(peer, peer.self), null, event = event)
    }

    suspend fun storage(peer: ChatPeer): Triple<Long, Long, Long> = onDatabase {
        val (media, cache) = attachments.size(peer)
        val dbFile = context.getDatabasePath(databaseName)
        Triple(media, cache, dbFile.length() + File(dbFile.path + "-wal").length())
    }

    suspend fun clearMediaCache() { ChatThumbnailCache.clear(); attachments.clearCache() }

    suspend fun autoDownload(peer: ChatPeer, voiceOnly: Boolean = false,
        onDownloaded: suspend (PairedMessage, File) -> Unit = { _, _ -> }, transfer: suspend (AttachmentRequest) -> String) {
        val recent = onDatabase {
            if (active != peer) emptyList() else readMessages(peer, 150).asReversed()
        }
        val candidates = recent.filter { message ->
            val item = message.attachment
            val downloadKey = item?.let { "${peer.conversation}:${it.id}" }
            !message.outgoing && item != null && !item.privateMedia && item.voice == voiceOnly &&
                message.remoteTransferState !in setOf("cancelled", "failed") &&
                downloadKey !in pausedDownloads.value &&
                (!voiceOnly || downloadStates.value[downloadKey] != ChatDownloads.State.Failed) &&
                !attachments.contains(peer, peer.partner, item)
        }.sortedBy { it.attachment?.size }
        val slots = Semaphore(if (voiceOnly) 4 else if (BulkTransferBudget.realtime()) 1 else 2)
        val results = coroutineScope {
            candidates.map { message -> async {
                slots.withPermit {
                    try { onDownloaded(message, openAttachment(peer, message, transfer = transfer)); false }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: AttachmentDownloadPaused) { false }
                    catch (error: ChatHttpError) { !voiceOnly && error.code != 410 }
                    catch (_: java.io.IOException) { !voiceOnly }
                    catch (_: com.nimbusds.jose.JOSEException) { false }
                }
            } }.awaitAll()
        }
        if (results.any { it }) throw java.io.IOException("Some attachments are still transferring")
    }

    suspend fun exportBackup(peer: ChatPeer, uri: Uri, password: CharArray) = onDatabase {
        check(peer == active)
        val db = database.readableDatabase
        val senderKey by lazy { key(peer, peer.self, "attachment") }
        val recipientKey by lazy { key(peer, peer.partner, "attachment") }
        checkNotNull(context.contentResolver.openOutputStream(uri, "w")).use { file ->
            PairedBackup.write(file, password) { output ->
                db.rawQuery("""SELECT id,body,outgoing,time,status,attachment,reply,hidden,event,target,target_outgoing,revision,seen,call_session
                    FROM message WHERE conversation=? ORDER BY rowid""", arrayOf(peer.conversation)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val row = JSONObject()
                        for (column in cursor.columnNames) {
                            val index = cursor.getColumnIndexOrThrow(column)
                            if (!cursor.isNull(index)) row.put(column, cursor.getString(index))
                        }
                        val outgoing = cursor.getInt(2) == 1
                        val author = if (outgoing) peer.self else peer.partner
                        val item = cursor.getString(5)?.let { ChatAttachment.parse(JSONObject(it)) }
                        val media = item != null && !item.privateMedia && attachments.contains(peer, author, item)
                        output.writeByte(1)
                        output.writeUTF(row.put("media", media).toString())
                        if (media) attachments.exportMedia(peer, author, checkNotNull(item), if (outgoing) senderKey else recipientKey, output)
                    }
                }
                db.rawQuery("""SELECT id,kind,incoming,time,outcome,connected,duration,ended,silent FROM paired_call
                    WHERE conversation=? ORDER BY time""", arrayOf(peer.conversation)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val row = JSONObject()
                        for (column in cursor.columnNames) row.put(column, cursor.getString(cursor.getColumnIndexOrThrow(column)))
                        output.writeByte(2)
                        output.writeUTF(row.toString())
                    }
                }
                output.writeByte(0)
            }
        }
    }

    suspend fun restoreBackup(peer: ChatPeer, uri: Uri, password: CharArray) = onDatabase {
        check(peer == active)
        val db = database.writableDatabase
        val work = java.nio.file.Files.createTempDirectory(context.filesDir.toPath(), "backup-import-").toFile()
        val staged = mutableListOf<Pair<File, File>>()
        val moved = mutableListOf<File>()
        val senderKey by lazy { key(peer, peer.self, "attachment") }
        val recipientKey by lazy { key(peer, peer.partner, "attachment") }
        var count = 0
        var bytes = 0L
        var complete = false
        db.beginTransaction()
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { file ->
                PairedBackup.read(file, password) { input ->
                    while (true) {
                        val type = input.readUnsignedByte()
                        if (type == 0) break
                        check(++count <= 250_000) { "Backup has too many records" }
                        val row = JSONObject(input.readUTF())
                        val id = row.getString("id")
                        val time = row.getLong("time").also { check(it > 0) }
                        when (type) {
                            1 -> {
                                check(idPattern.matches(id))
                                val body = row.getString("body")
                                val outgoing = row.getInt("outgoing").also { check(it in 0..1) }
                                val item = row.optString("attachment").takeIf(String::isNotEmpty)?.let {
                                    checkNotNull(ChatAttachment.parse(JSONObject(it))).also { descriptor -> check(descriptor.id == id) }
                                }
                                val event = row.optString("event")
                                val target = if (event in profileEvents) peer.conversation else row.optString("target")
                                check(event in photoEvents || body.length <= 2000)
                                val reference = row.optString("reply").takeIf(String::isNotEmpty)?.let(::JSONObject)?.let {
                                    check(idPattern.matches(it.getString("id")) && it.getString("preview").length <= 120)
                                    check(it.opt("own") is Boolean)
                                    it.toString()
                                }
                                val originalStatus = row.getInt("status")
                                if (event.isNotEmpty()) {
                                    val command = JSONObject().put("type", event).put("target", target).put("revision", row.getLong("revision"))
                                        .put("own", row.getInt("target_outgoing") == outgoing)
                                    check(validEvent(command, body, peer.conversation))
                                }
                                if (row.optBoolean("media")) {
                                    val descriptor = checkNotNull(item)
                                    bytes += descriptor.size
                                    check(bytes <= 2L * 1024 * 1024 * 1024) { "Backup media exceeds 2 GB" }
                                    val author = if (outgoing == 1) peer.self else peer.partner
                                    staged += attachments.restoreMedia(peer, author, descriptor,
                                        if (outgoing == 1) senderKey else recipientKey, input, work)
                                }
                                val storedStatus = if (outgoing == 1 && originalStatus <= 0) 4 else originalStatus.coerceIn(1, 4)
                                db.insertWithOnConflict("message", null, ContentValues().apply {
                                    put("conversation", peer.conversation)
                                    put("id", id)
                                    put("time", time)
                                    put("outgoing", outgoing)
                                    put("body", body)
                                    put("status", if (item?.hash == "0".repeat(64) || event.isNotEmpty() && originalStatus < 0) -1 else storedStatus)
                                    put("attachment", item?.json()?.toString())
                                    put("reply", reference)
                                    put("call_session", row.optString("call_session").takeIf(::validCallChatSession))
                                    put("hidden", row.optInt("hidden").coerceIn(0, 1))
                                    put("seen", 1)
                                    put("delivered", 1)
                                    put("read_ack", 1)
                                    if (event.isNotEmpty()) {
                                        put("event", event)
                                        put("target", target)
                                        put("target_outgoing", row.getInt("target_outgoing").coerceIn(0, 1))
                                        put("revision", row.getLong("revision"))
                                    }
                                }, SQLiteDatabase.CONFLICT_IGNORE)
                            }
                            2 -> {
                                check(id.matches(Regex("[a-f0-9]{16}")))
                                val kind = checkNotNull(PairKind.fromWire(row.getString("kind")))
                                val outcome = row.getString("outcome")
                                check(kind != PairKind.WATCH && outcome in setOf("accepted", "connected", "completed", "failed",
                                    "unavailable", "missed", "declined", "cancelled", "busy"))
                                recordCall(db, peer, id, kind, row.getInt("incoming") == 1, time, outcome, row.optLong("ended"), row.optInt("silent") == 1)
                                db.execSQL("""UPDATE paired_call SET connected=?, duration=? WHERE conversation=? AND id=?
                                    AND connected=0 AND outcome=?""", arrayOf<Any>(row.getLong("connected"), row.getLong("duration"),
                                    peer.conversation, id, outcome))
                            }
                            else -> error("Unknown backup record")
                        }
                    }
                    check(input.read() == -1) { "Unexpected backup contents" }
                }
            }
            for ((source, destination) in staged) {
                if (destination.exists()) continue
                destination.parentFile?.mkdirs()
                check(source.renameTo(destination)) { "Couldn’t restore encrypted media" }
                moved += destination
            }
            db.setTransactionSuccessful()
            complete = true
        } finally {
            try { db.endTransaction() }
            catch (failure: Exception) { complete = false; throw failure }
            finally {
                if (!complete) moved.forEach { it.deleteRecursively() }
                work.deleteRecursively()
            }
        }
        publish()
        publishCalls()
    }

    suspend fun shared(tab: SharedChatTab, maximum: Int): List<PairedMessage> = onDatabase {
        val peer = active ?: return@onDatabase emptyList()
        readMessages(peer, maximum, shared = tab)
    }

    suspend fun mediaAround(anchor: PairedMessage, newer: Boolean, maximum: Int = 40): List<PairedMessage> = onDatabase {
        val peer = active ?: return@onDatabase emptyList()
        readMessages(peer, maximum.coerceIn(1, 80), shared = SharedChatTab.Media, mediaAnchor = anchor, newer = newer)
    }

    suspend fun callMessages(session: String): List<PairedMessage> = onDatabase {
        val peer = active ?: return@onDatabase emptyList()
        if (!validCallChatSession(session)) return@onDatabase emptyList()
        readMessages(peer, 1000, callSession = session)
    }

    suspend fun sharedCount(): Long = onDatabase {
        val peer = active ?: return@onDatabase 0L
        val body = """coalesce((SELECT e.body FROM message e WHERE e.conversation=m.conversation
            AND e.target=m.id AND e.target_outgoing=m.outgoing AND e.outgoing=m.outgoing
            AND e.status>=0 AND e.event='edit' ORDER BY e.revision DESC LIMIT 1),m.body)"""
        database.readableDatabase.rawQuery("""SELECT count(*) FROM message m
            WHERE m.conversation=? AND m.hidden=0 AND m.event IS NULL
            AND NOT EXISTS (SELECT 1 FROM message e WHERE e.conversation=m.conversation AND e.target=m.id
                AND e.target_outgoing=m.outgoing AND e.outgoing=m.outgoing AND e.status>=0 AND e.event='delete')
            AND ((m.attachment IS NOT NULL AND json_extract(m.attachment,'$.voice')=0
                AND json_extract(m.attachment,'$.mime')!='application/x-saoreo-private')
                OR (m.attachment IS NULL AND ($body LIKE '%https://%' OR $body LIKE '%http://%' OR $body LIKE '%www.%')))""",
            arrayOf(peer.conversation)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
    }

    suspend fun search(query: String): List<PairedMessage> = onDatabase {
        val peer = active ?: return@onDatabase emptyList()
        if (query.isBlank()) return@onDatabase mutable.value
        readMessages(peer, 150, query.trim())
    }

    val pausedDownloads get() = attachments.pausedDownloads

    fun setDownloadPaused(peer: ChatPeer, message: PairedMessage, paused: Boolean) {
        if (!message.outgoing) message.attachment?.let {
            attachments.setDownloadPaused(peer, it.id, paused)
            if (paused) downloads.cancel("${peer.conversation}:${it.id}")
        }
    }

    fun cachedAttachment(peer: ChatPeer, message: PairedMessage): File? = message.attachment?.takeUnless { it.privateMedia }?.let {
        attachments.cached(peer, if (message.outgoing) peer.self else peer.partner, it).takeIf(File::isFile)
    }

    fun startDownload(peer: ChatPeer, message: PairedMessage, transfer: suspend (AttachmentRequest) -> String): kotlinx.coroutines.Deferred<File> {
        val item = requireNotNull(message.attachment)
        require(!item.privateMedia) { "Private media is view-only." }
        return downloads.start("${peer.conversation}:${item.id}") {
            var attempt = 0
            while (true) {
                try {
                    return@start openAttachmentFile(peer, message, false, transfer)
                } catch (failure: java.io.IOException) {
                    val retryable = if (item.voice) retryableVoiceTransfer(failure)
                        else failure is ChatHttpError && failure.code == 404
                    if (!retryable || attempt == 4) throw failure
                    kotlinx.coroutines.delay(1500L shl attempt)
                    attempt++
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Download loop exited")
        }
    }

    suspend fun openAttachment(peer: ChatPeer, message: PairedMessage, preview: Boolean = false,
        transfer: suspend (AttachmentRequest) -> String): File =
        if (message.outgoing || preview) openAttachmentFile(peer, message, preview, transfer)
        else startDownload(peer, message, transfer).await()

    suspend fun viewPrivateAttachment(peer: ChatPeer, message: PairedMessage, directory: File,
        transfer: suspend (AttachmentRequest) -> String): File =
        openAttachmentFile(peer, message, preview = false, transfer = transfer, privateView = directory)

    private suspend fun openAttachmentFile(peer: ChatPeer, message: PairedMessage, preview: Boolean,
        transfer: suspend (AttachmentRequest) -> String, privateView: File? = null): File {
        val item = requireNotNull(message.attachment)
        if (item.hash == "0".repeat(64)) throw java.io.IOException("Attachment is still preparing")
        check(onDatabase { peer == active })
        val author = if (message.outgoing) peer.self else peer.partner
        val decryptionKey = withContext(Dispatchers.IO) { key(peer, author, "attachment") }
        return attachments.open(peer, author, item, decryptionKey, preview, privateView, transfer)
    }

    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    private fun insertOutgoing(peer: ChatPeer, id: String, text: String, key: ByteArray, attachment: ChatAttachment?,
        reply: ChatReference? = null, event: JSONObject? = null, callSession: String? = null): Boolean {
        val clear = JSONObject().put("id", id).put("text", text)
        attachment?.let { clear.put("attachment", it.json()) }
        val reference = reply?.let { JSONObject().put("id", it.id).put("own", it.outgoing).put("preview", it.preview.take(120)) }
        reference?.let { clear.put("reply", it) }
        event?.let { clear.put("event", it) }
        val session = callSession?.takeIf(::validCallChatSession)
        session?.let { clear.put("callSession", it) }
        val envelope = encryptChatEnvelope(key, clear.toString())
        database.writableDatabase.insertOrThrow("message", null, ContentValues().apply {
            put("conversation", peer.conversation)
            put("id", id)
            put("body", text)
            put("outgoing", 1)
            put("time", System.currentTimeMillis())
            put("status", 0)
            put("envelope", envelope)
            put("attachment", attachment?.json()?.toString())
            put("reply", reference?.toString())
            put("call_session", session)
            if (event != null) putEvent(event, true)
        })
        publish()
        return true
    }

    suspend fun retry(id: String) = onDatabase {
        val peer = active ?: return@onDatabase
        val notify = database.readableDatabase.rawQuery("SELECT 1 FROM message WHERE conversation=? AND id=? AND outgoing=1 AND hidden=0 AND status IN (-1,-3) AND attachment IS NOT NULL AND envelope IS NOT NULL",
            arrayOf(peer.conversation, id)).use { it.moveToFirst() }
        database.writableDatabase.execSQL("UPDATE message SET status=CASE WHEN envelope IS NULL THEN -2 ELSE 0 END WHERE conversation=? AND id=? AND outgoing=1 AND hidden=0 AND status IN (-1,-3) AND (envelope IS NOT NULL OR source_uri IS NOT NULL)",
            arrayOf<Any>(peer.conversation, id))
        if (notify) enqueueEvent(peer, "media_state", id, true, "resumed")
        publish()
    }

    suspend fun cancelUpload(peer: ChatPeer, id: String) {
        activeUploads[peer.conversation to id]?.set(true)
        onDatabase {
            // Catch an upload registered while cancellation was waiting for the database lock.
            activeUploads[peer.conversation to id]?.set(true)
            val notify = database.readableDatabase.rawQuery("SELECT 1 FROM message WHERE conversation=? AND id=? AND outgoing=1 AND status=0 AND attachment IS NOT NULL AND envelope IS NOT NULL",
                arrayOf(peer.conversation, id)).use { it.moveToFirst() }
            database.writableDatabase.execSQL("UPDATE message SET status=-3 WHERE conversation=? AND id=? AND outgoing=1 AND status IN (0,-2) AND attachment IS NOT NULL",
                arrayOf(peer.conversation, id))
            if (notify && peer == active) enqueueEvent(peer, "media_state", id, true, "cancelled")
            publish()
        }
    }

    suspend fun seen(ids: List<String>): Boolean = onDatabase {
        val peer = active ?: return@onDatabase false
        val values = ContentValues().apply { put("seen", 1) }
        var changed = false
        ids.forEach { id ->
            changed = database.writableDatabase.update("message", values,
                "conversation=? AND id=? AND outgoing=0 AND seen=0", arrayOf(peer.conversation, id)) > 0 || changed
        }
        changed
    }

    suspend fun notificationSnapshot(peer: ChatPeer, dismissed: Long, announced: Long,
        presented: List<String> = emptyList()): ChatNotificationSnapshot = onDatabase {
        val db = database.readableDatabase
        val exclude = if (presented.isEmpty()) "" else " AND m.id NOT IN (${presented.joinToString(",") { "?" }})"
        val eligible = """m.conversation=? AND m.outgoing=0 AND m.seen=0 AND m.hidden=0 AND m.event IS NULL
            AND NOT EXISTS (SELECT 1 FROM message e WHERE e.conversation=m.conversation AND e.target=m.id
                AND e.target_outgoing=0 AND e.outgoing=0 AND e.status>=0 AND e.event='delete')""" + exclude
        val total = db.rawQuery("SELECT count(*) FROM message m WHERE $eligible",
            (listOf(peer.conversation) + presented).toTypedArray()).use { it.moveToFirst(); it.getInt(0) }
        val messages = db.rawQuery("""SELECT m.rowid, m.id, m.time,
            CASE WHEN m.attachment IS NULL THEN coalesce((SELECT e.body FROM message e
                WHERE e.conversation=m.conversation AND e.target=m.id AND e.target_outgoing=0 AND e.outgoing=0
                    AND e.status>=0 AND e.event='edit' ORDER BY e.revision DESC LIMIT 1),m.body) ELSE '' END,
            json_extract(m.attachment,'$.mime'), json_extract(m.attachment,'$.voice'),
            json_extract(m.attachment,'$.album'),
            CASE WHEN m.rowid>? AND json_extract(m.attachment,'$.album') IS NOT NULL THEN EXISTS (
                SELECT 1 FROM message old WHERE old.conversation=m.conversation AND old.outgoing=0
                    AND old.rowid<=? AND json_extract(old.attachment,'$.album')=json_extract(m.attachment,'$.album')
            ) ELSE 0 END
            FROM message m WHERE $eligible AND m.rowid>? ORDER BY m.time, m.rowid""",
            (listOf(announced.toString(), announced.toString(), peer.conversation) + presented + dismissed.toString()).toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val media = NotificationMedia.from(cursor.getString(4), cursor.getInt(5) != 0)
                    add(NotificationMessage(cursor.getLong(0), cursor.getString(1), cursor.getLong(2),
                        cursor.getString(3), media, cursor.getString(6).takeIf {
                            media == NotificationMedia.Photo || media == NotificationMedia.Video
                        }, cursor.getInt(7) != 0))
                }
            }
        }
        chatNotificationSnapshot(messages, total, dismissed, announced)
    }

    suspend fun seenNotification(peer: ChatPeer, after: Long, through: Long): Boolean = onDatabase {
        if (peer != active) return@onDatabase false
        database.writableDatabase.update("message", ContentValues().apply { put("seen", 1) },
            "conversation=? AND rowid>? AND rowid<=? AND outgoing=0 AND seen=0 AND hidden=0 AND event IS NULL",
            arrayOf(peer.conversation, after.toString(), through.toString())) > 0
    }

    suspend fun flushText(peer: ChatPeer, post: suspend (String, JSONObject) -> JSONObject) = textOutbox.withLock {
        while (true) {
            val pending = onDatabase {
                database.readableDatabase.rawQuery(
                    """SELECT id,envelope FROM message WHERE conversation=? AND outgoing=1
                       AND status=0 AND envelope IS NOT NULL AND attachment IS NULL ORDER BY rowid LIMIT 12""",
                    arrayOf(peer.conversation)
                ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) } }
            }
            for ((id, envelope) in pending) {
                try {
                    val ack = post("chat-send", JSONObject().put("conversation", peer.conversation).put("id", id)
                        .put("envelope", envelope).put("attachment", false))
                    updateStatus(peer, id, ack)
                } catch (error: ChatHttpError) {
                    if (error.code !in setOf(400, 409, 410, 413)) throw error
                    failPending(peer, id)
                }
            }
            if (pending.size < 12) return@withLock
        }
    }

    suspend fun sync(peer: ChatPeer, post: suspend (String, JSONObject) -> JSONObject,
        transfer: suspend (AttachmentRequest) -> String, mediaOnly: Boolean? = null, reconcileReceipts: Boolean = true,
        stickersOnly: Boolean = false, onInboxPage: suspend () -> Unit = {}): Boolean {
        if (mediaOnly != false && !stickersOnly) attachments.acknowledgeDownloads(peer, transfer)
        val stickerValue = if (stickersOnly) 1 else 0
        val pendingFilter = when (mediaOnly) {
            true -> "AND attachment IS NOT NULL AND coalesce(json_extract(attachment,'$.sticker'),0)=$stickerValue"
            false -> "AND attachment IS NULL"
            null -> ""
        }
        val receiptSince = System.currentTimeMillis()
        var reject = emptyList<String>()
        while (true) {
            suspend fun loadPending() = onDatabase {
                database.readableDatabase.rawQuery(
                    "SELECT id,envelope,attachment FROM message WHERE conversation=? AND outgoing=1 AND status=0 AND envelope IS NOT NULL $pendingFilter ORDER BY " +
                        (if (mediaOnly == true) "coalesce(json_extract(attachment,'$.voice'),0) DESC, json_extract(attachment,'$.size'),rowid LIMIT 50" else "rowid LIMIT 12"),
                    arrayOf(peer.conversation)
                ).use { cursor -> buildList { while (cursor.moveToNext()) add(Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2))) } }
            }
            val pending = if (mediaOnly == false) emptyList() else loadPending()
            suspend fun sendOne(row: Triple<String, String, String?>): ChatHttpError? {
                val (id, envelope, descriptor) = row
                val uploadKey = peer.conversation to id
                val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
                if (descriptor != null && activeUploads.putIfAbsent(uploadKey, cancelled) != null) return null
                try {
                    if (descriptor != null) {
                        val item = ChatAttachment.parse(JSONObject(descriptor)) ?: error("Invalid stored attachment")
                        val stillPending = onDatabase {
                            database.readableDatabase.rawQuery("SELECT status FROM message WHERE conversation=? AND id=? AND outgoing=1",
                                arrayOf(peer.conversation, id)).use { it.moveToFirst() && it.getInt(0) == 0 }
                        }
                        if (!stillPending || cancelled.get() || !attachments.upload(peer, item, transfer, onAvailable = {
                            if (!item.sticker) {
                                // Older servers return 409. Publish on completion in that case.
                                try {
                                    post("chat-send", JSONObject().put("conversation", peer.conversation).put("id", id)
                                        .put("envelope", envelope).put("attachment", true).put("progressive", true))
                                } catch (error: ChatHttpError) {
                                    if (error.code != 409) throw error
                                }
                            }
                        }) { !cancelled.get() }) return null
                    }
                    if (cancelled.get()) return null
                    val ack = post("chat-send", JSONObject().put("conversation", peer.conversation).put("id", id)
                        .put("envelope", envelope).put("attachment", descriptor != null))
                    updateStatus(peer, id, ack)
                } catch (error: java.io.FileNotFoundException) {
                    failPending(peer, id)
                } catch (error: ChatHttpError) {
                    if (descriptor == null && error.code in listOf(403, 404)) return error
                    if (error.code == 429) return error
                    val permanent = error.code in listOf(400, 409, 413, 410) ||
                        descriptor != null && error.code in listOf(401, 403, 404, 405, 415, 422)
                    if (!permanent) throw error
                    failPending(peer, id)
                } finally {
                    if (descriptor != null) activeUploads.remove(uploadKey, cancelled)
                }
                return null
            }
            if (mediaOnly == true) {
                val laneCount = if (stickersOnly) 1 else 2
                val claim = Mutex()
                val attempted = mutableSetOf<String>()
                var activeCount = 0
                var largeInFlight = false
                fun large(row: Triple<String, String, String?>): Boolean =
                    (row.third?.let { ChatAttachment.parse(JSONObject(it))?.size } ?: 0L) > 8L * 1024 * 1024
                val failures = coroutineScope {
                    List(laneCount) {
                        async {
                            val errors = mutableListOf<java.io.IOException>()
                            while (true) {
                                val snapshot = mutable.value
                                val (row, shouldWait) = claim.withLock {
                                    val next = loadPending().firstOrNull {
                                        it.first !in attempted && !activeUploads.containsKey(peer.conversation to it.first) &&
                                            (!large(it) || !largeInFlight)
                                    }
                                    if (next != null) {
                                        attempted.add(next.first)
                                        activeCount++
                                        if (large(next)) largeInFlight = true
                                    }
                                    next to (activeCount > 0 || preparing.isNotEmpty())
                                }
                                if (row == null) {
                                    if (!shouldWait) break
                                    // Wake when a new attachment is prepared, when a lane
                                    // completes, or on a bounded timeout for a cancellation.
                                    withTimeoutOrNull(3000) { mutable.first { it !== snapshot } }
                                    continue
                                }
                                try {
                                    sendOne(row)?.let { errors.add(it) }
                                } catch (cancel: CancellationException) { throw cancel }
                                catch (error: java.io.IOException) { errors.add(error) }
                                finally {
                                    claim.withLock {
                                        activeCount--
                                        if (large(row)) largeInFlight = false
                                    }
                                }
                            }
                            errors
                        }
                    }.awaitAll().flatten()
                }
                failures.firstOrNull()?.let { throw it }
            }

            if (mediaOnly == true) {
                if (pending.size < 12) return true
                continue
            }

            val (delivered, read, tracked) = onDatabase {
                val cutoff = System.currentTimeMillis() - 14L * 86_400_000
                database.writableDatabase.execSQL("""UPDATE message SET status=-1 WHERE conversation=? AND outgoing=1
                    AND status=1 AND time<=? AND envelope IS NOT NULL""", arrayOf<Any>(peer.conversation, cutoff))
                val read = ids(peer, "outgoing=0 AND event IS NULL AND seen=1 AND read_ack=0")
                val delivered = (read + ids(peer, "outgoing=0 AND delivered=0")).distinct().take(50)
                Triple(delivered, read,
                    if (reconcileReceipts) ids(peer, "outgoing=1 AND status BETWEEN 1 AND 2 AND checked < $receiptSince AND time > $cutoff",
                        order = "checked, time DESC") else emptyList())
            }
            val callCursor = onDatabase {
                database.readableDatabase.rawQuery("SELECT cursor FROM call_sync WHERE conversation=?", arrayOf(peer.conversation))
                    .use { if (it.moveToFirst()) it.getString(0) else "0:" }
            }
            val reply = post("chat-sync", JSONObject().put("conversation", peer.conversation).put("callCursor", callCursor)
                .put("delivered", JSONArray(delivered)).put("read", JSONArray(read)).put("status", JSONArray(tracked)).put("rejected", JSONArray(reject)))
            val rejected = mutableListOf<String>()
            val added = onDatabase {
                val db = database.writableDatabase
                db.beginTransaction()
                try {
                    for (id in delivered) db.execSQL(
                        "UPDATE message SET delivered=1 WHERE conversation=? AND outgoing=0 AND id=?", arrayOf(peer.conversation, id))
                    for (id in read) db.execSQL(
                        "UPDATE message SET read_ack=1 WHERE conversation=? AND outgoing=0 AND id=?", arrayOf(peer.conversation, id))
                    val inbox = reply.optJSONArray("inbox") ?: JSONArray()
                    var count = 0
                    val decrypter by lazy { DirectDecrypter(key(peer, peer.partner)) }
                    for (i in 0 until inbox.length()) {
                        val row = inbox.getJSONObject(i)
                        when (storeIncoming(db, peer, row) { decrypter }) {
                            1 -> count++
                            -1 -> rejected.add(row.getString("id"))
                        }
                    }
                    for (id in tracked) db.execSQL(
                        "UPDATE message SET checked=? WHERE conversation=? AND outgoing=1 AND id=?",
                        arrayOf<Any>(receiptSince, peer.conversation, id))
                    val statuses = reply.optJSONArray("status") ?: JSONArray()
                    for (i in 0 until statuses.length()) {
                        val row = statuses.getJSONObject(i)
                        writeStatus(peer, row.getString("id"), row)
                    }
                    val callHistory = reply.optJSONArray("calls") ?: JSONArray()
                    for (i in 0 until callHistory.length()) {
                        val row = callHistory.optJSONObject(i) ?: continue
                        val id = row.optString("id").takeIf { it.matches(Regex("[a-f0-9]{16}")) } ?: continue
                        val kind = PairKind.fromWire(row.optString("kind")) ?: continue
                        val result = row.optString("outcome")
                        if (kind == PairKind.WATCH || result !in setOf("accepted", "unavailable", "missed", "declined", "cancelled", "busy", "failed")) continue
                        recordCall(db, peer, id, kind, row.optBoolean("incoming"), row.optLong("started"), result,
                            row.optLong("ended"), row.optBoolean("silent"))
                    }
                    val next = reply.optString("callCursor").takeIf { it.matches(Regex("[0-9]{1,15}:[a-f0-9]{16}")) }
                    if (next != null) db.execSQL("INSERT OR REPLACE INTO call_sync(conversation,cursor) VALUES(?,?)",
                        arrayOf(peer.conversation, next))
                    db.setTransactionSuccessful()
                    count
                } finally {
                    db.endTransaction()
                    publish()
                    publishCalls()
                }
            }
            if (added > 0) {
                android.util.Log.i("TogetherDelivery", "Authenticated inbox stored count=$added")
                onInboxPage()
            }
            if (delivered.isNotEmpty()) android.util.Log.i("TogetherDelivery", "Delivery acknowledged count=${delivered.size}")
            val repeatedRejection = reject.isNotEmpty() && rejected == reject
            reject = rejected
            if (added > 0 || delivered.isNotEmpty() || read.isNotEmpty() || tracked.size == 50 ||
                reply.optBoolean("moreCalls") || reject.isNotEmpty() && !repeatedRejection) continue

            for (row in pending) {
                val failure = sendOne(row) ?: continue
                if (row.third == null && failure.code in listOf(403, 404)) return false
                throw failure
            }
            if (pending.size < 12) return true
        }
    }

    suspend fun receiveLive(peer: ChatPeer, row: JSONObject) = onDatabase {
        val db = database.writableDatabase
        if (storeIncoming(db, peer, row) { DirectDecrypter(key(peer, peer.partner)) } == 1) publish()
    }

    // The socket and catch-up share the same authenticated decoding and durable insert.
    private fun storeIncoming(db: SQLiteDatabase, peer: ChatPeer, row: JSONObject, decrypter: () -> DirectDecrypter): Int {
        if (row.optString("sender") != peer.partner) return 0
        val id = row.optString("id").takeIf(idPattern::matches) ?: return 0
        val reader = decrypter()
        val clear = runCatching { JSONObject(decryptChatEnvelope(reader, row.getString("envelope"))) }
            .getOrNull()?.takeIf { it.optString("id") == id }
        val body = clear?.optString("text").orEmpty()
        val event = clear?.optJSONObject("event")
        val attachment = ChatAttachment.parse(clear?.optJSONObject("attachment"))
        val photoEvent = event?.optString("type") in photoEvents
        val stickerEvent = event?.optString("type") == STICKER_LIBRARY_EVENT
        if (stickerEvent && (attachment?.sticker != true || event?.optString("target") != id)) return -1
        if (clear == null || !photoEvent && body.length > 2000 || event == null && body.isBlank() ||
            clear.has("event") && !validEvent(event, body, peer.conversation) ||
            clear.has("attachment") && (attachment?.id != id || attachment?.hash == "0".repeat(64) || event != null && !stickerEvent)) return -1
        val reference = clear.optJSONObject("reply")?.takeIf {
            idPattern.matches(it.optString("id")) && it.opt("own") is Boolean &&
                it.optString("preview").length <= 120
        }
        val inserted = db.insertWithOnConflict("message", null, ContentValues().apply {
            put("conversation", peer.conversation)
            put("id", id)
            put("body", body)
            put("attachment", attachment?.json()?.toString())
            put("reply", reference?.toString())
            put("call_session", clear.optString("callSession").takeIf(::validCallChatSession))
            if (event != null) {
                putEvent(event, false)
                put("seen", 1)
            }
            put("outgoing", 0)
            put("time", row.getLong("queued"))
            put("status", 2)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        return if (inserted == -1L) 0 else 1
    }

    private suspend fun failPending(peer: ChatPeer, id: String) = onDatabase {
        val notify = peer == active && database.readableDatabase.rawQuery(
            "SELECT 1 FROM message WHERE conversation=? AND id=? AND outgoing=1 AND status=0 AND attachment IS NOT NULL AND envelope IS NOT NULL",
            arrayOf(peer.conversation, id)).use { it.moveToFirst() }
        database.writableDatabase.execSQL("UPDATE message SET status=-1 WHERE conversation=? AND id=? AND outgoing=1 AND status=0",
            arrayOf(peer.conversation, id))
        if (notify) enqueueEvent(peer, "media_state", id, true, "failed")
        publish()
    }

    private suspend fun updateStatus(peer: ChatPeer, id: String, ack: JSONObject) = onDatabase {
        writeStatus(peer, id, ack, uploadComplete = true)
        publish()
    }

    private fun writeStatus(peer: ChatPeer, id: String, ack: JSONObject, uploadComplete: Boolean = false) {
        if (!ack.isNull("rejected")) {
            database.writableDatabase.execSQL("""UPDATE message SET status=-1
                WHERE conversation=? AND outgoing=1 AND id=? AND status<2""", arrayOf(peer.conversation, id))
            return
        }
        val status = when {
            !ack.isNull("read") -> 3
            !ack.isNull("delivered") -> 2
            else -> 1
        }
        database.writableDatabase.execSQL(
            "UPDATE message SET status=max(status, ?), time=CASE WHEN json_extract(attachment,'$.albumIndex') IS NOT NULL OR json_extract(attachment,'$.sticker')=1 THEN time ELSE coalesce(?,time) END WHERE conversation=? AND outgoing=1 AND id=?" +
                if (uploadComplete) " AND status=0" else " AND (attachment IS NULL OR status>0)",
            arrayOf<Any?>(status, ack.optLong("queued").takeIf { it > 0 }, peer.conversation, id))
    }

    private fun ids(peer: ChatPeer, where: String, order: String = "time, id"): List<String> =
        database.readableDatabase.rawQuery("SELECT id FROM message WHERE conversation=? AND $where ORDER BY $order LIMIT 50",
            arrayOf(peer.conversation)).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun validEvent(event: JSONObject?, body: String, conversation: String): Boolean {
        event ?: return false
        if (!idPattern.matches(event.optString("target")) || event.opt("own") !is Boolean ||
            event.optLong("revision") !in 1..Long.MAX_VALUE) return false
        return when (event.optString("type")) {
            STICKER_LIBRARY_EVENT -> event.optBoolean("own") && body.isNotBlank() && validProfileName(body)
            "edit" -> event.optBoolean("own") && body.isNotBlank()
            "delete" -> event.optBoolean("own") && body.isEmpty()
            "react" -> body.isEmpty() || body in chatReactions
            "played" -> !event.optBoolean("own") && body.isEmpty()
            "media_state" -> event.optBoolean("own") && body in setOf("cancelled", "resumed", "failed")
            "profile_photo" -> !event.optBoolean("own") && event.optString("target") == conversation && validPhotoChoice(body)
            "profile_name", "profile_own_photo" -> event.optBoolean("own") && event.optString("target") == conversation &&
                if (event.optString("type") == "profile_name") validProfileName(body) else validPhotoChoice(body)
            else -> false
        }
    }

    private val photoEvents = setOf("profile_photo", "profile_own_photo")
    private val profileEvents = photoEvents + "profile_name"

    private fun validProfileName(body: String): Boolean = body.length <= 64 && body == body.trim() &&
        body.none(Char::isISOControl)

    private fun validPhotoChoice(body: String): Boolean = body.length <= 8000 && body.length % 4 == 0 &&
        body.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' }

    private fun ContentValues.putEvent(event: JSONObject, outgoing: Boolean) {
        put("event", event.getString("type"))
        put("target", event.getString("target"))
        put("target_outgoing", if (event.getBoolean("own") == outgoing) 1 else 0)
        put("revision", event.getLong("revision"))
    }

    private fun publish() {
        mutable.value = active?.let { readMessages(it, limit) }.orEmpty()
        mutableStickerLibrary.value = active?.let { peer ->
            database.readableDatabase.rawQuery("""SELECT id,body,outgoing,time,status,attachment,source_uri FROM message
                WHERE conversation=? AND event=? AND hidden=0 ORDER BY time DESC,id DESC""",
                arrayOf(peer.conversation, STICKER_LIBRARY_EVENT)).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val item = ChatAttachment.parse(JSONObject(cursor.getString(5))) ?: continue
                        if (item.sticker) add(PairedMessage(cursor.getString(0), cursor.getString(1), cursor.getInt(2) == 1,
                            cursor.getLong(3), cursor.getInt(4), item, stickerSource = cursor.getString(6)))
                    }
                }
            }
        }.orEmpty()
        mutablePhotos.value = active?.let { peer ->
            fun choice(event: String, outgoing: String): String? = database.readableDatabase.rawQuery("""SELECT body FROM message
                WHERE conversation=? AND event=? AND outgoing=? AND status>=0
                ORDER BY revision DESC LIMIT 1""", arrayOf(peer.conversation, event, outgoing)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            PairedPhotoChoices(peer.conversation,
                choice("profile_own_photo", "0") ?: choice("profile_photo", "1"),
                choice("profile_own_photo", "1") ?: choice("profile_photo", "0"),
                choice("profile_name", "0"), choice("profile_name", "1"))
        }
    }

    private fun readMessages(peer: ChatPeer, limit: Int, query: String? = null, shared: SharedChatTab? = null,
        reference: ChatReference? = null, callSession: String? = null,
        mediaAnchor: PairedMessage? = null, newer: Boolean = false): List<PairedMessage> {
        val actions = """SELECT e.body FROM message e WHERE e.conversation=m.conversation AND e.target=m.id
            AND e.target_outgoing=m.outgoing AND e.status>=0"""
        val edit = "($actions AND e.event='edit' AND e.outgoing=m.outgoing ORDER BY e.revision DESC LIMIT 1)"
        val deleted = "EXISTS ($actions AND e.event='delete' AND e.outgoing=m.outgoing)"
        val selfReaction = "($actions AND e.event='react' AND e.outgoing=1 ORDER BY e.revision DESC LIMIT 1)"
        val peerReaction = "($actions AND e.event='react' AND e.outgoing=0 ORDER BY e.revision DESC LIMIT 1)"
        val played = "EXISTS ($actions AND e.event='played' AND e.outgoing<>m.outgoing)"
        val mediaState = "($actions AND e.event='media_state' AND e.outgoing=m.outgoing ORDER BY e.revision DESC LIMIT 1)"
        val search = if (query == null) "" else "AND NOT ($deleted) AND instr(lower(coalesce($edit, m.body)), lower(?))>0"
        val category = when (shared) {
            SharedChatTab.Media -> "m.attachment IS NOT NULL AND (json_extract(m.attachment,'$.mime') LIKE 'image/%' OR json_extract(m.attachment,'$.mime') LIKE 'video/%' )"
            SharedChatTab.Voice -> "json_extract(m.attachment,'$.voice')=1"
            SharedChatTab.Files -> "m.attachment IS NOT NULL AND json_extract(m.attachment,'$.voice')=0 AND json_extract(m.attachment,'$.mime') NOT LIKE 'image/%' AND json_extract(m.attachment,'$.mime') NOT LIKE 'video/%' AND json_extract(m.attachment,'$.mime')!='application/x-saoreo-private'"
            SharedChatTab.Links -> "m.attachment IS NULL AND (coalesce($edit,m.body) LIKE '%https://%' OR coalesce($edit,m.body) LIKE '%http://%' OR coalesce($edit,m.body) LIKE '%www.%')"
            null -> ""
        }.let { if (it.isEmpty()) "" else "AND NOT ($deleted) AND ($it)" }
        val target = if (reference == null) "" else "AND m.id=? AND m.outgoing=?"
        val sessionFilter = if (callSession == null) "" else "AND m.call_session=?"
        val comparison = if (newer) ">" else "<"
        val mediaFilter = if (mediaAnchor == null) "" else
            "AND (m.time $comparison ? OR (m.time=? AND m.rowid $comparison (SELECT rowid FROM message WHERE conversation=m.conversation AND id=? AND outgoing=?)))"
        val order = if (newer) "ASC" else "DESC"
        val args = buildList {
            add(peer.conversation)
            query?.let(::add)
            if (reference != null) {
                add(reference.id)
                add(if (reference.outgoing) "1" else "0")
            }
            callSession?.let(::add)
            if (mediaAnchor != null) {
                add(mediaAnchor.time.toString()); add(mediaAnchor.time.toString())
                add(mediaAnchor.id); add(if (mediaAnchor.outgoing) "1" else "0")
            }
            add(limit.toString())
        }.toTypedArray()
        return database.readableDatabase.rawQuery("""SELECT m.id,m.body,m.outgoing,m.time,m.status,m.attachment,m.reply,
            $edit,$deleted,$selfReaction,$peerReaction,m.seen,$played,m.call_session,$mediaState,
            CASE WHEN json_extract(m.attachment,'$.sticker')=1 THEN m.source_uri END FROM message m WHERE m.conversation=? AND m.hidden=0
            AND m.event IS NULL $search $category $target $sessionFilter $mediaFilter ORDER BY m.time $order,m.rowid $order LIMIT ?""", args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val outgoing = cursor.getInt(2) == 1
                    val deletedMessage = cursor.getInt(8) == 1
                    val revised = cursor.getString(7)
                    val own = cursor.getString(9)?.takeIf(String::isNotEmpty)
                    val partner = cursor.getString(10)?.takeIf(String::isNotEmpty)
                    val reply = cursor.getString(6)?.let(::JSONObject)?.let {
                        ChatReference(it.getString("id"), it.getBoolean("own") == outgoing, it.getString("preview"))
                    }
                    add(PairedMessage(cursor.getString(0), if (deletedMessage) "Message deleted" else revised ?: cursor.getString(1),
                        outgoing, cursor.getLong(3), cursor.getInt(4),
                        if (deletedMessage) null else cursor.getString(5)?.let { ChatAttachment.parse(JSONObject(it)) },
                        reply.takeUnless { deletedMessage }, revised != null && !deletedMessage, deletedMessage,
                        if (deletedMessage) emptyList() else listOfNotNull(own, partner), own, cursor.getInt(11) == 1, played = cursor.getInt(12) == 1, callSession = cursor.getString(13),
                        remoteTransferState = cursor.getString(14),
                        stickerSource = cursor.getString(15)))
                }
            }.let { if (newer) it else it.asReversed() }
        }
    }

    suspend fun encryptVanish(peer: ChatPeer, session: String, id: String, text: String,
        media: VanishMedia? = null): String = onDatabase {
        require(peer == active && text.encodeToByteArray().size <= 2000 && (media != null || text.isNotBlank()))
        encryptChatEnvelope(key(peer, peer.self, "vanish-v1:$session"),
            JSONObject().put("session", session).put("id", id).put("text", text).put("media", media?.wire).toString())
    }

    suspend fun decryptVanish(peer: ChatPeer, session: String, id: String, own: Boolean, envelope: String): JSONObject? = onDatabase {
        if (peer != active) return@onDatabase null
        val sender = if (own) peer.self else peer.partner
        runCatching {
            val clear = JSONObject(decryptChatEnvelope(DirectDecrypter(key(peer, sender, "vanish-v1:$session")), envelope))
            clear.takeIf { it.getString("session") == session && it.getString("id") == id }
        }.getOrNull()
    }

    suspend fun encryptVanishBytes(peer: ChatPeer, session: String, id: String, bytes: ByteArray): String = onDatabase {
        require(peer == active && bytes.size in 1..VANISH_MAX_BYTES)
        val key = key(peer, peer.self, "vanish-media-v1:$session:$id")
        try {
            JWEObject(JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM), Payload(bytes)).apply {
                encrypt(DirectEncrypter(key))
            }.serialize()
        } finally { key.fill(0) }
    }

    suspend fun decryptVanishBytes(peer: ChatPeer, session: String, id: String, own: Boolean,
        envelope: String): ByteArray = onDatabase {
        check(peer == active)
        val key = key(peer, if (own) peer.self else peer.partner, "vanish-media-v1:$session:$id")
        try {
            JWEObject.parse(envelope).run {
                require(header.algorithm == JWEAlgorithm.DIR && header.encryptionMethod == EncryptionMethod.A256GCM)
                decrypt(DirectDecrypter(key))
                payload.toBytes().also { require(it.size in 1..VANISH_MAX_BYTES) }
            }
        } finally { key.fill(0) }
    }

    private suspend fun <T> onDatabase(block: () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

    // RFC 5869 HKDF-Expand with the uniformly random pairing secret as PRK.
    // Keystore performs HMAC without exporting the existing pairing key.
    private fun key(peer: ChatPeer, sender: String, scope: String = "chat"): ByteArray {
        deriveKey?.let { return it(peer, sender, scope) }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val pairing = store.getKey("saoreo-call-identity-v1:pairing-key", null) as? SecretKey
            ?: throw java.io.IOException("Secure pairing key unavailable")
        return Mac.getInstance("HmacSHA256").run {
            init(pairing)
            update("SAOREO $scope JWE v1|${peer.conversation}|$sender".encodeToByteArray())
            doFinal(byteArrayOf(1))
        }
    }
}

internal class ChatHttpError(val code: Int) : java.io.IOException("Chat request returned HTTP $code")


internal fun encryptChatEnvelope(key: ByteArray, clear: String): String =
    JWEObject(JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM), Payload(clear)).apply {
        encrypt(DirectEncrypter(key))
    }.serialize()

internal fun decryptChatEnvelope(decrypter: DirectDecrypter, envelope: String): String =
    JWEObject.parse(envelope).run {
        require(header.algorithm == JWEAlgorithm.DIR && header.encryptionMethod == EncryptionMethod.A256GCM)
        decrypt(decrypter)
        payload.toString()
    }

internal fun PairedMessage.previewLabel(): String {
    val media = attachment ?: return body
    return when {
        media.privateMedia -> "Private media"
        media.sticker -> "Sticker"
        media.voice -> "Voice note"
        media.mime.startsWith("image/") -> "Photo"
        media.mime.startsWith("video/") -> "Video"
        else -> "Attachment"
    }
}
