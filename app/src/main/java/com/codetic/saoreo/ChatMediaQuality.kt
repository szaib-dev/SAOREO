package com.codetic.saoreo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

internal const val LEGACY_CHAT_ATTACHMENT_MAX = 24L * 1024 * 1024
internal const val CHAT_ATTACHMENT_MAX = 2_000_000_000L
internal const val CHAT_HD_VIDEO_MAX = 1_000_000_000L
private const val PHOTO_ORIGINAL_LIMIT = 2_000_000L
internal const val CHAT_VIDEO_FORMATS = "mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,avi,mpeg,mpegts,ogg,flv,asf"

internal fun chatMediaSize(context: Context, uri: Uri): Long? {
    if (uri.scheme == "file") return uri.path?.let(::File)?.length()
    val resolver = context.contentResolver
    val size = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { size -> size >= 0 } else null
        }
    }.getOrNull()
    return size ?: runCatching {
        resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { length -> length >= 0 } }
    }.getOrNull()
}

internal fun chatVideoDimensions(width: Int, height: Int): Pair<Int, Int> {
    val across = if (width >= height) 1920 else 1080
    val down = if (width >= height) 1080 else 1920
    val scale = minOf(1.0, across.toDouble() / width, down.toDouble() / height)
    if (scale == 1.0) return width to height
    return ((width * scale).roundToInt() / 2 * 2).coerceAtLeast(2) to
        ((height * scale).roundToInt() / 2 * 2).coerceAtLeast(2)
}

/** Returns a temporary replacement only when Normal changes the attachment. */
internal suspend fun prepareNormalChatMedia(context: Context, uri: Uri, mime: String, keepPreparing: () -> Boolean): File? {
    if (!mime.startsWith("image/") && !mime.startsWith("video/")) return null
    val size = chatMediaSize(context, uri)
    if (mime.startsWith("image/")) {
        if (size != null) return compressChatPhoto(context, uri, mime, size, keepPreparing)
        // Some document providers omit size. Measure those files before considering a conversion.
        return withLocalChatMedia(context, uri, keepPreparing) { file ->
            compressChatPhoto(context, Uri.fromFile(file), mime, file.length(), keepPreparing)
        }
    }
    val details = MediaMetadataRetriever().use { reader ->
        reader.setDataSource(context, uri)
        fun mediaInt(key: Int) = reader.extractMetadata(key)?.toIntOrNull()
        val width = mediaInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.takeIf { it > 0 }
        val height = mediaInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.takeIf { it > 0 }
        val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ?.takeIf { it > 0 }
        if (width == null || height == null || duration == null) throw IOException("Couldn’t read the video quality.")
        val rotated = mediaInt(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in setOf(90, 270)
        ChatVideoDetails(if (rotated) height else width, if (rotated) width else height, duration,
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull())
    }
    val (targetWidth, targetHeight) = chatVideoDimensions(details.width, details.height)
    val resize = targetWidth != details.width || targetHeight != details.height
    val (fps, audio) = MediaExtractor().let { extractor ->
        try {
            extractor.setDataSource(context, uri, null)
            val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video = tracks.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            val audio = tracks.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val fps = if (video?.containsKey(MediaFormat.KEY_FRAME_RATE) == true)
                runCatching { video.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30) else 30
            fps.coerceIn(15, 120) to audio
        } catch (_: IOException) {
            30 to null
        } finally { extractor.release() }
    }
    val audioMime = audio?.getString(MediaFormat.KEY_MIME)
    val audioBitrate = if (audio?.containsKey(MediaFormat.KEY_BIT_RATE) == true)
        runCatching { audio.getInteger(MediaFormat.KEY_BIT_RATE) }.getOrDefault(192_000) else 192_000
    val videoBudget = (targetWidth.toLong() * targetHeight * fps * .135).toLong().coerceIn(380_000, 12_000_000)
    val projectedSize = size ?: details.bitrate?.let { it * details.duration / 8000 }
    val audioReserve = if (audioMime == "audio/mp4a-latm") audioBitrate.toLong() else 256_000L
    if (!resize && (projectedSize ?: 0) <= CHAT_ATTACHMENT_MAX &&
        (details.bitrate ?: 0) <= (videoBudget + audioReserve) * 5 / 4) return null
    val sizeBudget = CHAT_ATTACHMENT_MAX * 7600 / details.duration - audioReserve
    if (sizeBudget < 220_000) throw IOException("This video is too long for the 2 GB attachment limit.")
    val bitrate = minOf(videoBudget, sizeBudget)
    val (output, _) = chatDraftFile(context, ".mp4")
    var keep = false
    try {
        withLocalChatMedia(context, uri, keepPreparing) { input ->
            val filter = if (resize || targetWidth % 2 != 0 || targetHeight % 2 != 0) {
                listOf("-vf", "scale=${(targetWidth / 2 * 2).coerceAtLeast(2)}:${(targetHeight / 2 * 2).coerceAtLeast(2)}")
            } else emptyList()
            val args = listOf("-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                "-protocol_whitelist", "file", "-format_whitelist", CHAT_VIDEO_FORMATS,
                "-threads", "2", "-i", input.path, "-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn") +
                filter + listOf("-vsync", "0", "-c:v", "libx264", "-preset", "veryfast", "-threads", "2", "-pix_fmt", "yuv420p",
                    "-crf", "19", "-maxrate", bitrate.toString(), "-bufsize", (2 * bitrate).toString()) +
                (if (audioMime == "audio/mp4a-latm") listOf("-c:a", "copy") else listOf("-c:a", "aac", "-b:a", "256k")) +
                listOf("-movflags", "+faststart", output.path)
            if (!FfmpegRuntime.runLocal(context, args, keepPreparing)) throw IOException("Couldn’t compress this video.")
            verifyDownloadedMedia(output, "video/mp4", requireAudio = audio != null)
        }
        if (!resize && size != null && size <= CHAT_ATTACHMENT_MAX && output.length() >= size) return null
        if (output.length() > CHAT_ATTACHMENT_MAX) throw IOException("The video exceeds the 2 GB attachment limit.")
        keep = true
        return output
    } finally { if (!keep) output.delete() }
}

private data class ChatVideoDetails(val width: Int, val height: Int, val duration: Long, val bitrate: Long?)

private suspend fun compressChatPhoto(context: Context, uri: Uri, mime: String, size: Long, keepPreparing: () -> Boolean): File? {
    if (size <= PHOTO_ORIGINAL_LIMIT || mime in setOf("image/gif", "image/svg+xml")) return null
    val source = if (uri.scheme == "file") ImageDecoder.createSource(File(requireNotNull(uri.path)))
        else ImageDecoder.createSource(context.contentResolver, uri)
    val bitmap = try {
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            if (info.isAnimated || info.size.width.toLong() * info.size.height > 24_000_000) throw IOException("Keep original image.")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: IOException) { return null }
    catch (_: IllegalArgumentException) { return null }
    if (android.os.Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) {
        bitmap.recycle()
        return null
    }
    val jpeg = mime == "image/jpeg"
    var chosen: File? = null
    try {
        for (quality in listOf(94, 90, 86)) {
            currentCoroutineContext().ensureActive()
            if (!keepPreparing()) throw IOException("Media preparation cancelled.")
            val (output, _) = chatDraftFile(context, if (jpeg) ".jpg" else ".webp")
            try {
                val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.WEBP_LOSSY
                val encoded = output.outputStream().use { bitmap.compress(format, quality, it) }
                if (encoded && output.length() in 1 until size * 95 / 100) {
                    chosen?.delete()
                    chosen = output
                    if (output.length() <= size * 80 / 100) break
                }
            } finally { if (chosen != output) output.delete() }
        }
        return chosen
    } catch (failure: Exception) {
        chosen?.delete()
        throw failure
    } finally { bitmap.recycle() }
}

internal suspend fun <T> withLocalChatMedia(context: Context, uri: Uri, keepPreparing: () -> Boolean = { true },
    process: suspend (File) -> T): T {
    if (uri.scheme == "file") return process(File(requireNotNull(uri.path)))
    val (source, _) = chatDraftFile(context, ".source")
    try {
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("Couldn’t open the attachment.")
        stream.use { input -> source.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!keepPreparing()) throw IOException("Media preparation cancelled.")
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        } }
        return process(source)
    } finally { source.delete() }
}
