package com.codetic.saoreo

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.ImageView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

internal const val MAX_STICKER_BYTES = 1024 * 1024
private const val MAX_PACK_ENTRIES = 80
private const val MAX_STICKERS = 240
private const val MAX_STICKER_DIMENSION = 1024
private const val SINGLE_STICKERS = "Imported"
internal val chatStickerMimes = setOf("image/webp", "image/png", "image/gif", "image/jpeg")

internal fun PairedMessage.stickerLocalSource(): File? =
    stickerSource?.let(Uri::parse)?.takeIf { it.scheme == "file" }?.path?.let(::File)

internal fun durableStickerSource(context: Context, message: PairedMessage, file: File): File {
    val item = requireNotNull(message.attachment)
    val folder = File(context.filesDir, "chat-sticker-sources").apply { mkdirs() }
    val destination = android.util.AtomicFile(File(folder, item.hash + "-" + item.storedName))
    synchronized(stickerSources) {
        if (!destination.baseFile.isFile) {
            val output = destination.startWrite()
            try {
                file.inputStream().use { it.copyTo(output) }
                destination.finishWrite(output)
            } catch (failure: Throwable) {
                destination.failWrite(output)
                throw failure
            }
        }
    }
    return destination.baseFile
}

private val stickerSources = Any()

internal fun chatStickers(context: Context): List<File> =
    File(context.filesDir, "chat-stickers").listFiles().orEmpty()
        .filter { it.isDirectory }.flatMap { it.listFiles().orEmpty().filter { file ->
            file.isFile && file.nameWithoutExtension.replace("-", "").matches(Regex("[a-f0-9]{32}"))
        } }
        .sortedWith(compareBy<File> { it.parentFile?.name }.thenByDescending { it.lastModified() })

internal data class SavedStickerLibrary(val files: List<File> = emptyList(), val removed: Set<String> = emptySet()) {
    fun pickerItems(shared: List<PairedMessage>): List<PairedMessage> {
        val unique = shared.associateBy { it.id }.toMutableMap()
        for (file in files) {
            val id = file.savedStickerId
            val existing = unique[id]
            val uri = Uri.fromFile(file).toString()
            unique[id] = existing?.copy(stickerSource = uri)
                ?: PairedMessage(id, file.parentFile?.name ?: SINGLE_STICKERS, true, file.lastModified(), 4,
                    stickerSource = uri)
        }
        return unique.values.filterNot { it.id in removed }.sortedByDescending { it.time }
    }
}

internal val File.savedStickerId get() = nameWithoutExtension.replace("-", "")

/** Membership is device-wide. Removed files stay available to chat messages that reference them. */
internal class SavedChatStickers(private val context: Context) {
    private val preferences = context.getSharedPreferences("saved-chat-stickers", Context.MODE_PRIVATE)
    private val mutable = kotlinx.coroutines.flow.MutableStateFlow(SavedStickerLibrary())
    val state: kotlinx.coroutines.flow.StateFlow<SavedStickerLibrary> = mutable

    fun refresh(): SavedStickerLibrary {
        val removed = preferences.getStringSet("removed", emptySet()).orEmpty().toSet()
        return SavedStickerLibrary(chatStickers(context).filterNot { it.savedStickerId in removed }, removed)
            .also { mutable.value = it }
    }

    fun remove(ids: Set<String>) {
        val removed = preferences.getStringSet("removed", emptySet()).orEmpty() + ids
        check(preferences.edit().putStringSet("removed", removed).commit())
        refresh()
    }

    fun keep(message: PairedMessage, source: File) {
        val snapshot = mutable.value
        if (message.id in snapshot.removed || snapshot.files.any { it.savedStickerId == message.id }) return
        val pack = message.body.filter { it.isLetterOrDigit() || it in " -_" }.trim().take(50)
            .ifBlank { SINGLE_STICKERS }
        val folder = File(File(context.filesDir, "chat-stickers"), pack).apply { mkdirs() }
        val extension = when (message.attachment?.mime) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/jpeg" -> "jpg"
            else -> return
        }
        val destination = android.util.AtomicFile(File(folder, message.id + "." + extension))
        val output = destination.startWrite()
        try {
            source.inputStream().use { it.copyTo(output) }
            destination.finishWrite(output)
        } catch (failure: Throwable) {
            destination.failWrite(output)
            throw failure
        }
        refresh()
    }
}

internal suspend fun importChatStickers(context: Context, uri: Uri, removed: Set<String> = emptySet()): Int = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val displayName = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
    val remaining = (MAX_STICKERS - chatStickers(context).count { it.savedStickerId !in removed }).coerceAtLeast(0)
    if (remaining == 0) throw IOException("Sticker library is full.")
    val source = resolver.openInputStream(uri) ?: throw IOException("Couldn’t open this sticker.")
    BufferedInputStream(source).use { input ->
        input.mark(4)
        val archive = input.read() == 0x50 && input.read() == 0x4b
        input.reset()
        val packName = displayName?.substringBeforeLast('.')?.filter { it.isLetterOrDigit() || it in " -_" }
            ?.trim()?.take(50)?.takeIf(String::isNotEmpty) ?: "Sticker pack"
        val folder = File(File(context.filesDir, "chat-stickers"), if (archive) packName else SINGLE_STICKERS)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Couldn’t save stickers.")
        if (!archive) {
            if (saveSticker(input, folder)) 1 else throw IOException("Choose a PNG, WebP, GIF or JPEG sticker up to 1 MB and 1024 px.")
        } else {
            var saved = 0
            ZipInputStream(input).use { zip ->
                for (index in 0 until MAX_PACK_ENTRIES) {
                    if (saved == remaining) break
                    val entry = zip.nextEntry ?: break
                    // Closing an oversized entry would decompress the rest of the entry.
                    val bytes = zip.readNBytes(MAX_STICKER_BYTES + 1)
                    if (bytes.size > MAX_STICKER_BYTES) break
                    if (!entry.isDirectory && entry.name.substringAfterLast('.').lowercase() in setOf("webp", "png", "gif", "jpg", "jpeg") &&
                        saveSticker(bytes.inputStream(), folder)) saved++
                }
            }
            if (saved == 0) throw IOException("No supported stickers found in this pack.")
            saved
        }
    }
}

private fun saveSticker(input: InputStream, folder: File): Boolean {
    val bytes = input.readNBytes(MAX_STICKER_BYTES + 1)
    if (bytes.isEmpty() || bytes.size > MAX_STICKER_BYTES) return false
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..MAX_STICKER_DIMENSION || bounds.outHeight !in 1..MAX_STICKER_DIMENSION) return false
    val extension = when (bounds.outMimeType) {
        "image/webp" -> "webp"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/jpeg" -> "jpg"
        else -> return false
    }
    val file = File(folder, "${UUID.randomUUID()}.$extension")
    try {
        file.writeBytes(bytes)
    } catch (error: IOException) {
        file.delete()
        throw error
    }
    return true
}

@Composable
internal fun ChatStickerImage(file: File?, modifier: Modifier = Modifier, unavailable: Boolean = false,
    onSize: ((androidx.compose.ui.geometry.Size) -> Unit)? = null) {
    val image by produceState<android.graphics.drawable.Drawable?>(null, file) {
        value = null
        value = file?.let { source -> withContext(Dispatchers.IO) {
            runCatching {
                require(source.length() in 1..MAX_STICKER_BYTES.toLong())
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(source)) { decoder, info, _ ->
                    require(info.size.width in 1..MAX_STICKER_DIMENSION && info.size.height in 1..MAX_STICKER_DIMENSION)
                    decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 256).coerceAtLeast(1))
                }
            }.getOrNull()
        } }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (image == null) {
            Icon(painterResource(R.drawable.ic_chat_sticker),
                if (unavailable) "Sticker unavailable" else "Loading sticker", Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f))
        }
        AndroidView(
            factory = { ImageView(it).apply {
                background = null
                scaleType = ImageView.ScaleType.FIT_CENTER
            } },
            modifier = Modifier.matchParentSize(),
            onReset = null,
            onRelease = { (it.drawable as? Animatable)?.stop() },
            update = { view ->
                if (view.drawable !== image) {
                    (view.drawable as? Animatable)?.stop()
                    view.setImageDrawable(image)
                    (image as? Animatable)?.start()
                    image?.let { onSize?.invoke(androidx.compose.ui.geometry.Size(
                        it.intrinsicWidth.toFloat(), it.intrinsicHeight.toFloat())) }
                }
            },
        )
    }
}

@Composable
internal fun rememberStickerFile(pairing: TogetherPairing, sticker: PairedMessage, retry: Int = 0): Pair<File?, Boolean> {
    var file by remember(sticker.id, sticker.outgoing, sticker.stickerSource) {
        mutableStateOf(sticker.stickerLocalSource()?.takeIf(File::isFile) ?: pairing.cachedAttachment(sticker))
    }
    var unavailable by remember(sticker.id, sticker.outgoing) { mutableStateOf(false) }
    val hash = sticker.attachment?.hash
    LaunchedEffect(pairing.conversationId, sticker.id, hash, sticker.stickerSource, sticker.status < 0, retry) {
        if (file?.isFile == true) return@LaunchedEffect
        if (hash == null || hash.all { it == '0' }) {
            unavailable = sticker.status == -1
            return@LaunchedEffect
        }
        unavailable = false
        try {
            file = pairing.cachedAttachment(sticker) ?: pairing.openAttachment(sticker)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            unavailable = true
        }
    }
    return file to unavailable
}
