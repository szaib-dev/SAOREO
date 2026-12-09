package com.codetic.saoreo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.nimbusds.jose.crypto.DirectDecrypter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.FileOutputStream
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import java.security.MessageDigest
import java.util.Base64

private const val LEGACY_PART_BYTES = 48 * 1024
private const val LARGE_PART_BYTES = 512 * 1024
private const val MAX_BYTES = CHAT_ATTACHMENT_MAX
private val attachmentId = Regex("[a-f0-9]{32}")
private const val MAX_PREVIEW_BYTES = 192 * 1024L
private val digestId = Regex("[a-f0-9]{64}")
private val mimeType = Regex("[a-z0-9.+-]+/[a-z0-9.+-]+")

internal data class ChatAttachment(
    val id: String, val name: String, val mime: String, val size: Long, val hash: String,
    val voice: Boolean, val duration: Long, val waveform: List<Int>, val thumbnail: String? = null, val album: String? = null,
    val albumIndex: Int? = null, val albumCount: Int? = null,
    val preview: AttachmentPreview? = null,
    val privateMedia: Boolean = false,
    val partBytes: Int = LEGACY_PART_BYTES,
    val sticker: Boolean = false,
) {
    val parts get() = ((size + partBytes - 1) / partBytes).toInt()
    private val extension get() = name.substringAfterLast('.', "bin").takeIf { it.matches(Regex("[A-Za-z0-9]{1,12}")) } ?: "bin"
    val storedName get() = "media.$extension"

    fun json() = JSONObject().put("id", id).put("name", name).put("mime", if (privateMedia) "application/x-saoreo-private" else mime).put("size", size)
        .putOpt("privateMime", mime.takeIf { privateMedia })
        .putOpt("partBytes", partBytes.takeIf { it != LEGACY_PART_BYTES }).putOpt("sticker", true.takeIf { sticker })
        .put("hash", hash).put("voice", voice).put("duration", duration).put("waveform", org.json.JSONArray(waveform))
        .putOpt("preview", preview?.json()).putOpt("thumbnail", thumbnail).putOpt("album", album).putOpt("albumIndex", albumIndex).putOpt("albumCount", albumCount)

    fun previewBitmap(): Bitmap? = thumbnail?.let {
        val bytes = runCatching { Base64.getDecoder().decode(it) }.getOrNull() ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..320 && bounds.outHeight in 1..320)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
    }

    companion object {
        fun parse(data: JSONObject?): ChatAttachment? {
            data ?: return null
            val id = data.optString("id").takeIf(attachmentId::matches) ?: return null
            val name = data.optString("name").takeIf { it == safeAttachmentName(it) } ?: return null
            val wireMime = data.optString("mime")
            val privateMedia = wireMime == "application/x-saoreo-private"
            val mime = (if (privateMedia) data.optString("privateMime").takeIf {
                it.startsWith("image/") || it.startsWith("video/")
            } ?: return null else wireMime).takeIf { it.length <= 100 && mimeType.matches(it) } ?: return null
            val size = data.optLong("size").takeIf { it in 1..MAX_BYTES } ?: return null
            val partBytes = data.optInt("partBytes", LEGACY_PART_BYTES)
            if (partBytes != LEGACY_PART_BYTES && partBytes != LARGE_PART_BYTES ||
                size > LEGACY_CHAT_ATTACHMENT_MAX && partBytes == LEGACY_PART_BYTES) return null
            val hash = data.optString("hash").takeIf(digestId::matches) ?: return null
            val voice = data.optBoolean("voice")
            val duration = data.optLong("duration").coerceIn(0, 24L * 60 * 60 * 1000)
            val levels = data.optJSONArray("waveform")
            val waveform = List(minOf(levels?.length() ?: 0, 32)) { levels!!.optInt(it).coerceIn(0, 100) }
            if (voice && (!mime.startsWith("audio/") || duration == 0L)) return null
            val thumbnail = data.optString("thumbnail").takeIf { it.length in 4..6800 && it.all { char ->
                char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "+/="
            } }
            val album = data.optString("album").takeIf(attachmentId::matches)
            val index = data.optInt("albumIndex", -1).takeIf { it in 0..19 }
            val count = data.optInt("albumCount", 0).takeIf { it in 2..20 }
            if (count != null && (album == null || index == null || index >= count)) return null
            val preview = AttachmentPreview.parse(data.optJSONObject("preview"))?.takeIf {
                it.id != id && (mime.startsWith("image/") || mime.startsWith("video/"))
            }
            return ChatAttachment(id, name, mime, size, hash, voice, duration, waveform, thumbnail.takeUnless { privateMedia }, album, index, count, preview.takeUnless { privateMedia }, privateMedia, partBytes,
                data.optBoolean("sticker") && !privateMedia && !voice && mime in chatStickerMimes && size <= MAX_STICKER_BYTES)
        }
    }
}

internal data class AttachmentPreview(val id: String, val size: Long, val hash: String, val width: Int, val height: Int) {
    fun json() = JSONObject().put("id", id).put("size", size).put("hash", hash)
        .put("width", width).put("height", height)

    fun attachment() = ChatAttachment(id, "Preview.jpg", "image/jpeg", size, hash, false, 0, emptyList())

    companion object {
        fun parse(json: JSONObject?): AttachmentPreview? {
            json ?: return null
            val id = json.optString("id").takeIf(attachmentId::matches) ?: return null
            val size = json.optLong("size").takeIf { it in 1..MAX_PREVIEW_BYTES } ?: return null
            val hash = json.optString("hash").takeIf(digestId::matches) ?: return null
            val width = json.optInt("width").takeIf { it in 1..960 } ?: return null
            val height = json.optInt("height").takeIf { it in 1..960 } ?: return null
            return AttachmentPreview(id, size, hash, width, height)
        }
    }
}

private fun safeAttachmentName(value: String): String =
    value.filter { it != '/' && it != '\\' && !it.isISOControl() }.trim().take(140)
        .takeIf { it.isNotEmpty() && it != "." && it != ".." } ?: "Attachment"

internal data class AttachmentRequest(val method: String, val id: String, val part: Int = 0,
    val total: Int = 0, val envelope: String? = null, val partBytes: Int = LEGACY_PART_BYTES, val interactive: Boolean = false)

internal data class ChatTransferProgress(val bytes: Long, val initialBytes: Long, val startedAt: Long, val updatedAt: Long) {
    fun remainingSeconds(total: Long): Long? {
        val transferred = bytes - initialBytes
        val elapsed = updatedAt - startedAt
        if (transferred <= 0 || elapsed <= 0 || bytes >= total) return null
        return kotlin.math.ceil((total - bytes).toDouble() * elapsed / transferred / 1000.0).toLong().coerceAtLeast(1)
    }
}

internal class AttachmentDownloadPaused : IOException("Download paused")

internal class PairedAttachments(private val context: Context) {
    private val root = File(context.filesDir, "paired-media")
    private val downloads = Semaphore(2)
    private val previewDownloads = Semaphore(2)
    private val voiceDownloads = Semaphore(1)
    private val cacheClear = Mutex()
    private val downloadLocks = Array(16) { Mutex() }
    private val mutableProgress = kotlinx.coroutines.flow.MutableStateFlow<Map<String, ChatTransferProgress>>(emptyMap())
    val progress: kotlinx.coroutines.flow.StateFlow<Map<String, ChatTransferProgress>> = mutableProgress
    private val downloadPreferences = context.getSharedPreferences("paired-download-state", Context.MODE_PRIVATE)
    private val paused = kotlinx.coroutines.flow.MutableStateFlow(
        downloadPreferences.getStringSet("paused", emptySet()).orEmpty().toSet())
    val pausedDownloads: kotlinx.coroutines.flow.StateFlow<Set<String>> = paused

    fun setDownloadPaused(peer: ChatPeer, id: String, value: Boolean) {
        require(attachmentId.matches(id))
        val key = "${peer.conversation}:$id"
        synchronized(paused) {
            val next = if (value) paused.value + key else paused.value - key
            if (next == paused.value) return
            downloadPreferences.edit().putStringSet("paused", next).apply()
            paused.value = next
        }
    }
    private fun report(id: String, bytes: Long?) {
        synchronized(mutableProgress) {
            val now = android.os.SystemClock.elapsedRealtime()
            val previous = mutableProgress.value[id]
            mutableProgress.value = if (bytes == null) mutableProgress.value - id else mutableProgress.value +
                (id to (previous?.copy(bytes = bytes, updatedAt = now) ?: ChatTransferProgress(bytes, bytes, now, now)))
        }
    }
    private val cache = File(context.cacheDir, "paired-media")

    private fun folder(peer: ChatPeer, author: String, id: String): File {
        require(attachmentId.matches(peer.conversation) && digestId.matches(author) && attachmentId.matches(id))
        return File(File(File(root, peer.conversation), author), id)
    }
    fun voiceDraftFile(peer: ChatPeer, id: String): File {
        require(attachmentId.matches(peer.conversation) && attachmentId.matches(id))
        return File(context.noBackupFilesDir, "paired-voice/${peer.conversation}/$id.m4a")
    }

    fun reserveVoice(peer: ChatPeer, id: String, note: RecordedNote): ChatAttachment {
        val size = note.file.length()
        if (size !in 1..LEGACY_CHAT_ATTACHMENT_MAX) throw IOException("Voice note is empty or exceeds 24 MB")
        require(note.duration in 1..86_400_000)
        val destination = voiceDraftFile(peer, id)
        destination.parentFile?.mkdirs()
        note.file.copyTo(destination)
        return ChatAttachment(id, "Voice note.m4a", "audio/mp4", size, "0".repeat(64),
            true, note.duration, note.waveform.take(32).map { it.coerceIn(0, 100) })
    }

    fun placeholder(id: String, uri: Uri, album: String?, index: Int, count: Int, privateMedia: Boolean, sticker: Boolean): ChatAttachment {
        val resolver = context.contentResolver
        val mime = (if (uri.scheme == "file") null else runCatching { resolver.getType(uri) }.getOrNull())?.lowercase(java.util.Locale.ROOT)
            ?.takeIf { it.length <= 100 && mimeType.matches(it) }
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val metadata = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null
            }
        }.getOrNull()
        return ChatAttachment(id, safeAttachmentName(metadata?.first ?: uri.lastPathSegment.takeIf { uri.scheme == "file" } ?: "Attachment"), mime,
            (metadata?.second ?: 1L).coerceIn(1, MAX_BYTES), "0".repeat(64), false, 0, emptyList(),
            album = album, albumIndex = index.takeIf { album != null }, albumCount = count.takeIf { album != null && count > 1 },
            privateMedia = privateMedia && (mime.startsWith("image/") || mime.startsWith("video/")),
            partBytes = if ((metadata?.second ?: 1) > LEGACY_CHAT_ATTACHMENT_MAX) LARGE_PART_BYTES else LEGACY_PART_BYTES,
            sticker = sticker && mime.startsWith("image/"))
    }

    suspend fun stage(peer: ChatPeer, key: ByteArray, id: String, uri: Uri, voice: Boolean,
        duration: Long, waveform: List<Int>, normalQuality: Boolean = false, privateMedia: Boolean = false, sticker: Boolean = false,
        keepPreparing: () -> Boolean = { true }): ChatAttachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        require(uri.scheme in setOf("content", "file"))
        val sourceName = if (voice) "Voice note.m4a" else if (uri.scheme == "file") uri.lastPathSegment ?: "Attachment"
            else resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Attachment"
        val sourceMime = if (voice) "audio/mp4" else (if (uri.scheme == "file") null else resolver.getType(uri))
            ?.lowercase(java.util.Locale.ROOT)?.takeIf { it.length <= 100 && mimeType.matches(it) }
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(sourceName.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val dir = folder(peer, peer.self, id)
        check(dir.mkdirs())
        var previewId: String? = null
        var prepared: File? = null
        try {
            if (normalQuality && !voice && !sticker) prepared = prepareNormalChatMedia(context, uri, sourceMime, keepPreparing)
            val replacement = prepared
            val payload = if (replacement != null) Uri.fromFile(replacement) else uri
            val mime = when (replacement?.extension) {
                "mp4" -> "video/mp4"
                "jpg" -> "image/jpeg"
                "webp" -> "image/webp"
                else -> sourceMime
            }
            val name = if (replacement != null) "${sourceName.substringBeforeLast('.')}.${replacement.extension}" else sourceName
            if (sticker && mime !in chatStickerMimes) throw IOException("Choose a PNG, WebP or GIF sticker.")
            val limit = when {
                sticker -> MAX_STICKER_BYTES.toLong()
                voice -> LEGACY_CHAT_ATTACHMENT_MAX
                !normalQuality && mime.startsWith("video/") -> CHAT_HD_VIDEO_MAX
                else -> MAX_BYTES
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            val knownSize = chatMediaSize(context, payload)
            val partBytes = if (voice || knownSize != null && knownSize <= LEGACY_CHAT_ATTACHMENT_MAX)
                LEGACY_PART_BYTES else LARGE_PART_BYTES
            resolver.openInputStream(payload)?.use { input ->
                val buffer = ByteArray(partBytes)
                var part = 0
                while (true) {
                    coroutineContext.ensureActive()
                    if (!keepPreparing()) throw IOException("Attachment preparation cancelled")
                    val count = input.readNBytes(buffer, 0, buffer.size)
                    if (count == 0) break
                    bytes += count
                    if (bytes > limit && sticker) throw IOException("Stickers must be 1 MB or smaller.")
                    if (bytes > limit) throw IOException("Attachment exceeds the ${if (voice) "24 MB" else if (limit == CHAT_HD_VIDEO_MAX) "1 GB HD video" else "2 GB"} limit.")
                    if (partBytes == LEGACY_PART_BYTES && bytes > LEGACY_CHAT_ATTACHMENT_MAX)
                        throw IOException("The attachment size changed. Select the file again.")
                    digest.update(buffer, 0, count)
                    val envelope = encryptPart(key, id, part, buffer.copyOf(count))
                    savePart(dir, part++, envelope)
                }
            } ?: throw IOException("Couldn’t open the attachment")
            if (bytes == 0L) throw IOException("The attachment is empty")
            val (bitmap, videoDuration) = if (sticker) null to 0L else mediaPreview(payload, mime, privateMedia)
            val preview = bitmap?.let { image ->
                try {
                    val encoded = encodePreview(image)
                    if (encoded == null) null else {
                        val previewToken = java.util.UUID.randomUUID().toString().replace("-", "")
                        previewId = previewToken
                        val previewDir = folder(peer, peer.self, previewToken)
                        check(previewDir.mkdirs())
                        for ((index, start) in (encoded.indices step LEGACY_PART_BYTES).withIndex()) {
                            val part = encoded.copyOfRange(start, minOf(encoded.size, start + LEGACY_PART_BYTES))
                            savePart(previewDir, index, encryptPart(key, previewToken, index, part))
                        }
                        AttachmentPreview(previewToken, encoded.size.toLong(),
                            MessageDigest.getInstance("SHA-256").digest(encoded).hex(), image.width, image.height)
                    }
                } finally { image.recycle() }
            }
            ChatAttachment(id, safeAttachmentName(name), mime, bytes, digest.digest().hex(), voice,
                if (voice) duration else videoDuration, waveform, preview = preview, privateMedia = privateMedia, partBytes = partBytes, sticker = sticker)
        } catch (failure: Throwable) {
            dir.deleteRecursively()
            previewId?.let { folder(peer, peer.self, it).deleteRecursively() }
            throw failure
        } finally { prepared?.delete() }
    }

    private fun mediaPreview(uri: Uri, mime: String, privateMedia: Boolean): Pair<Bitmap?, Long> = runCatching {
        when {
            mime.startsWith("video/") -> MediaMetadataRetriever().use {
                it.setDataSource(context, uri)
                val duration = it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                (if (privateMedia) null else firstVideoThumbnail(it, 960)) to duration
            }
            mime.startsWith("image/") && !privateMedia -> {
                val source = if (uri.scheme == "file") ImageDecoder.createSource(File(requireNotNull(uri.path)))
                    else ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val (width, height) = info.size.let { it.width to it.height }
                    val scale = minOf(1f, 960f / maxOf(width, height))
                    decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                } to 0L
            }
            else -> null to 0L
        }
    }.getOrDefault(null to 0L)

    private fun encodePreview(preview: Bitmap): ByteArray? {
        val target = ByteArrayOutputStream(24 * 1024)
        for (quality in listOf(86, 76, 66, 55)) {
            target.reset()
            if (preview.compress(Bitmap.CompressFormat.JPEG, quality, target) && target.size() <= MAX_PREVIEW_BYTES) {
                return target.toByteArray()
            }
        }
        return null
    }

    suspend fun upload(peer: ChatPeer, item: ChatAttachment, transfer: suspend (AttachmentRequest) -> String,
        onAvailable: suspend () -> Unit = {}, keepUploading: () -> Boolean): Boolean {
        item.preview?.let { preview ->
            try { upload(peer, preview.attachment(), transfer, keepUploading = keepUploading) }
            catch (_: IOException) { /* The original stays independently transferable. */ }
        }
        if (!keepUploading()) return false
        val dir = folder(peer, peer.self, item.id)
        val stored = transfer(AttachmentRequest("HEAD", item.id)).toIntOrNull()
            ?.takeIf { it in 0..item.parts } ?: throw IOException("Invalid attachment upload status")
        if (!item.sticker) report(item.id, minOf(item.size, stored.toLong() * item.partBytes))
        try {
            if (stored > 0 && keepUploading()) onAvailable()
            for (part in stored until item.parts) {
                if (!keepUploading()) return false
                val envelope = withContext(Dispatchers.IO) { File(dir, part.toString()).readText(Charsets.US_ASCII) }
                if (!keepUploading()) return false
                transfer(AttachmentRequest("PUT", item.id, part, item.parts, envelope, partBytes = item.partBytes, interactive = item.voice && item.size <= 512 * 1024L))
                if (!item.sticker) report(item.id, minOf(item.size, (part + 1L) * item.partBytes))
                if (stored == 0 && part == 0 && keepUploading()) onAvailable()
            }
            return keepUploading()
        } finally { report(item.id, null) }
    }

    fun contains(peer: ChatPeer, author: String, item: ChatAttachment): Boolean {
        if (item.hash == "0".repeat(64)) return false
        val dir = folder(peer, author, item.id)
        return (author == peer.self || File(dir, "verified").isFile) &&
            (0 until item.parts).all { File(dir, it.toString()).isFile }
    }

    fun exportMedia(peer: ChatPeer, author: String, item: ChatAttachment, key: ByteArray, output: OutputStream) {
        val dir = folder(peer, author, item.id)
        val decrypter = DirectDecrypter(key)
        for (part in 0 until item.parts) {
            val envelope = File(dir, part.toString()).readText(Charsets.US_ASCII)
            output.write(decryptAttachmentPart(decrypter, item, part, envelope))
        }
    }

    fun restoreMedia(peer: ChatPeer, author: String, item: ChatAttachment, key: ByteArray,
        source: InputStream, work: File): Pair<File, File> {
        val destination = folder(peer, author, item.id)
        val staged = File(File(work, author), item.id).apply { check(mkdirs()) }
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in 0 until item.parts) {
            val count = minOf(item.partBytes.toLong(), item.size - part.toLong() * item.partBytes).toInt()
            val bytes = source.readNBytes(count)
            check(bytes.size == count) { "Truncated media in backup" }
            digest.update(bytes)
            savePart(staged, part, encryptPart(key, item.id, part, bytes))
        }
        check(digest.digest().hex() == item.hash) { "Media did not match the backup" }
        File(staged, "verified").createNewFile()
        return staged to destination
    }

    private fun directorySize(directory: File) = if (directory.isDirectory) directory.walkTopDown()
        .filter(File::isFile).sumOf(File::length) else 0L

    fun size(peer: ChatPeer): Pair<Long, Long> = directorySize(File(root, peer.conversation)) to directorySize(cache)

    suspend fun clearCache() = cacheClear.withLock { downloads.withPermit { downloads.withPermit { voiceDownloads.withPermit { withContext(Dispatchers.IO) { cache.deleteRecursively() } } } } }

    fun cached(peer: ChatPeer, author: String, item: ChatAttachment): File =
        File(File(cache, folder(peer, author, item.id).relativeTo(root).path), item.storedName)

    fun cachedLibrarySticker(conversation: String, item: ChatAttachment): File? {
        if (!attachmentId.matches(conversation) || !item.sticker) return null
        val authors = File(cache, conversation).listFiles().orEmpty()
        return authors.asSequence().filter { digestId.matches(it.name) }
            .map { File(File(it, item.id), item.storedName) }
            .firstOrNull { file ->
                file.isFile && file.length() == item.size && runCatching {
                    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).hex() == item.hash
                }.getOrDefault(false)
            }
    }

    suspend fun discardOutgoing(peer: ChatPeer, id: String) = withContext(Dispatchers.IO) {
        folder(peer, peer.self, id).deleteRecursively()
    }

    suspend fun open(peer: ChatPeer, author: String, item: ChatAttachment, key: ByteArray,
        preview: Boolean = false, privateView: File? = null,
        transfer: suspend (AttachmentRequest) -> String): File = downloadLocks[(item.id.hashCode() and Int.MAX_VALUE) % downloadLocks.size].withLock {
        (if (preview) previewDownloads else if (item.voice) voiceDownloads else downloads).withPermit {
        withContext(Dispatchers.IO) {
            val dir = folder(peer, author, item.id).apply { mkdirs() }
            check(item.privateMedia == (privateView != null)) { "Private media is view-only." }
            val sharedCache = File(cache, dir.relativeTo(root).path)
            if (privateView != null) File(sharedCache, item.storedName).delete()
            val viewDir = (privateView ?: sharedCache).apply { mkdirs() }
            val final = File(viewDir, item.storedName)
            val verified = File(dir, "verified")
            val legacy = File(dir, item.storedName)
            if (!verified.isFile || !final.isFile) {
                fun checkpoint() {
                    if (!preview && !item.privateMedia && author != peer.self && "${peer.conversation}:${item.id}" in paused.value)
                        throw AttachmentDownloadPaused()
                }
                checkpoint()
                val retainedParts = if (author != peer.self) {
                    val saved = (0 until item.parts).firstOrNull { !File(dir, it.toString()).isFile } ?: item.parts
                    if (!item.sticker && !item.privateMedia) report(item.id, minOf(item.size, saved.toLong() * item.partBytes))
                    saved
                } else 0
                val partial = File(viewDir, "opening")
                val digest = MessageDigest.getInstance("SHA-256")
                val decrypter = DirectDecrypter(key)
                try {
                    legacy.takeIf(File::isFile)?.inputStream().use { old ->
                        FileOutputStream(partial).use { output ->
                            for (part in 0 until item.parts) {
                                coroutineContext.ensureActive()
                                checkpoint()
                                val stored = File(dir, part.toString())
                                val bytes = if (old != null) {
                                    old.readNBytes(item.partBytes).also {
                                        if (author != peer.self && !stored.isFile)
                                            savePart(dir, part, encryptPart(key, item.id, part, it))
                                    }
                                } else {
                                    val envelope = if (stored.isFile) stored.readText(Charsets.US_ASCII)
                                        else if (author != peer.self) transfer(AttachmentRequest("GET", item.id, part, partBytes = item.partBytes,
                                            interactive = item.voice && item.size <= 512 * 1024L))
                                        else throw IOException("Attachment staging file is missing")
                                    decryptAttachmentPart(decrypter, item, part, envelope).also {
                                        if (!stored.isFile) savePart(dir, part, envelope)
                                    }
                                }
                                digest.update(bytes)
                                output.write(bytes)
                                if (!item.sticker && !item.privateMedia && author != peer.self && part >= retainedParts)
                                    report(item.id, minOf(item.size, (part + 1L) * item.partBytes))
                            }
                        }
                    }
                    checkpoint()
                    if (partial.length() != item.size || digest.digest().hex() != item.hash) {
                        if (author != peer.self && !verified.isFile) {
                            for (part in 0 until item.parts) File(dir, part.toString()).delete()
                        }
                        throw IOException("Attachment integrity check failed")
                    }
                    if (author != peer.self && !verified.isFile) File(dir, "ack-pending").createNewFile()
                    verified.createNewFile()
                    if (!partial.renameTo(final)) throw IOException("Couldn’t open the attachment")
                    legacy.delete()
                    File(dir, "receiving").delete()
                } finally {
                    partial.delete()
                    if (!item.sticker && !item.privateMedia && author != peer.self) report(item.id, null)
                }
            }
            if (author != peer.self && File(dir, "ack-pending").isFile) acknowledge(item.id, dir, transfer)
            final
        }
        }
    }

    suspend fun acknowledgeDownloads(peer: ChatPeer, transfer: suspend (AttachmentRequest) -> String) =
        withContext(Dispatchers.IO) {
            val inbox = File(File(root, peer.conversation), peer.partner)
            inbox.listFiles()?.filter { attachmentId.matches(it.name) && File(it, "ack-pending").isFile &&
                File(it, "verified").isFile }?.take(12)?.forEach { acknowledge(it.name, it, transfer) }
        }

    private fun savePart(dir: File, part: Int, envelope: String) {
        val pending = File(dir, "$part.part")
        FileOutputStream(pending).use { stream ->
            stream.write(envelope.toByteArray(Charsets.US_ASCII))
            stream.fd.sync()
        }
        if (!pending.renameTo(File(dir, part.toString()))) throw IOException("Couldn’t store encrypted attachment")
    }

    private fun encryptPart(key: ByteArray, id: String, part: Int, bytes: ByteArray): String {
        val clear = JSONObject().put("id", id).put("part", part)
            .put("bytes", Base64.getEncoder().encodeToString(bytes))
        return encryptChatEnvelope(key, clear.toString())
    }

    private suspend fun acknowledge(id: String, dir: File, transfer: suspend (AttachmentRequest) -> String) {
        try {
            transfer(AttachmentRequest("DELETE", id))
            File(dir, "ack-pending").delete()
        } catch (error: ChatHttpError) {
            if (error.code == 410) File(dir, "ack-pending").delete()
        } catch (_: IOException) {
            // The durable marker is retried during conversation synchronization.
        }
    }
}

internal fun decryptAttachmentPart(decrypter: DirectDecrypter, item: ChatAttachment, part: Int, envelope: String): ByteArray {
    return try {
        val clear = JSONObject(decryptChatEnvelope(decrypter, envelope))
        require(clear.getString("id") == item.id && clear.getInt("part") == part)
        Base64.getDecoder().decode(clear.getString("bytes")).also {
            require(it.size.toLong() == minOf(item.partBytes.toLong(), item.size - part.toLong() * item.partBytes))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw IOException("Attachment integrity check failed", error)
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

