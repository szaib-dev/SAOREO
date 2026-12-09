package com.codetic.saoreo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val legacyLimeBubble = Color(0xffc9ee65)
private val vibrantAccent = Color(0xffc9e98d)
private val vibrantBubble = Color(0xff30492f)
private val vibrantBackground = Color(0xff0c0f14)
private val vibrantIncoming = Color(0xff272a2f)
internal val chatCharcoal = Color(0xff111214)
private val lavenderBubble = Color(0xffd5bbff)
private val themeAccents = listOf("Lime" to vibrantBubble, "Sky" to Color(0xff94d9eb),
    "Lavender" to lavenderBubble, "Peach" to Color(0xfff9b88d), "Rose" to Color(0xfff0acc7))
private val wallpaperColors = listOf(chatCharcoal, Color(0xff202e22), Color(0xff202f42), Color(0xff36213a), Color(0xff483328))

internal enum class ChatMode { System, Light, Dark }
internal enum class BubbleStyle(val radius: Int) { Rounded(18), Compact(8), Pill(26) }
internal data class ChatThemeOption(val mode: ChatMode = ChatMode.Dark, val bubble: Int = lavenderBubble.toArgb(),
    val shape: BubbleStyle = BubbleStyle.Rounded) {
    val isVibrant get() = bubble == vibrantBubble.toArgb()
    val accent get() = if (isVibrant) vibrantAccent.toArgb() else bubble
}
internal data class ChatWallpaperOption(val preset: Int = 0, val tint: Int = 0, val brightness: Float = 1f,
    val blur: Float = 0f)

internal class PairedAppearance(private val context: Context) {
    private val settings = context.getSharedPreferences("paired-chat-appearance", Context.MODE_PRIVATE)
    private val themeState = MutableStateFlow(ChatThemeOption(
        ChatMode.entries.firstOrNull { it.name == settings.getString("mode", null) } ?: ChatMode.Dark,
        settings.getInt("bubble", ChatThemeOption().bubble).let { saved ->
            if (saved == legacyLimeBubble.toArgb() && !settings.getBoolean("vibrantPaletteUpdated", false))
                vibrantBubble.toArgb() else saved
        },
        BubbleStyle.entries.firstOrNull { it.name == settings.getString("shape", null) } ?: BubbleStyle.Rounded,
    ))
    val theme = themeState.asStateFlow()
    private val wallpaperState = MutableStateFlow(ChatWallpaperOption(settings.getInt("preset", 0),
        settings.getInt("tint", 0), settings.getFloat("brightness", 1f), settings.getFloat("blur", 0f)))
    val wallpaper = wallpaperState.asStateFlow()
    private val picture = File(context.filesDir, "chat-wallpaper.jpg")
    val stagedPicture = File(context.filesDir, "chat-wallpaper-draft.jpg")
    val pictureSource: File get() = picture

    fun applyTheme(option: ChatThemeOption) {
        settings.edit().putString("mode", option.mode.name).putInt("bubble", option.bubble)
            .putString("shape", option.shape.name).putBoolean("vibrantPaletteUpdated", true).apply()
        themeState.value = option
    }

    private val photoState = MutableStateFlow(0)
    val photoRevision = photoState.asStateFlow()
    private fun photoFile(conversation: String?, prefix: String): File? =
        conversation?.takeIf { it.matches(Regex("[a-f0-9]{32}")) }?.let { File(context.filesDir, "$prefix-$it.jpg") }
    private fun syncedPartnerPhoto(conversation: String?) = photoFile(conversation, "chat-partner")
    fun partnerPhoto(conversation: String?): File? =
        photoFile(conversation, "chat-partner-override")?.takeIf(File::isFile) ?: syncedPartnerPhoto(conversation)
    fun hasPartnerPhotoOverride(conversation: String?): Boolean =
        photoFile(conversation, "chat-partner-override")?.isFile == true

    fun partnerAlias(conversation: String?): String? = conversation?.let { settings.getString("partner-alias-$it", null) }
    fun setPartnerAlias(conversation: String, name: String) {
        val key = "partner-alias-$conversation"
        settings.edit().apply { if (name.isEmpty()) remove(key) else putString(key, name) }.apply()
    }

    suspend fun setPartnerPhotoOverride(conversation: String, photo: String) = withContext(Dispatchers.IO) {
        if (applyProfileChoice(photoFile(conversation, "chat-partner-override"), photo)) photoState.value += 1
    }

    fun myPhoto(conversation: String?): File? = conversation?.takeIf { it.matches(Regex("[a-f0-9]{32}")) }
        ?.let { File(context.filesDir, "chat-my-photo-$it.jpg") }

    suspend fun encodeProfilePhoto(uri: Uri, zoom: Float = 1f): String = withContext(Dispatchers.IO) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val dimensions = info.size
            val scale = minOf(1f, 192f / maxOf(dimensions.width, dimensions.height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((dimensions.width * scale).toInt().coerceAtLeast(1),
                (dimensions.height * scale).toInt().coerceAtLeast(1))
        }
        val edge = (minOf(bitmap.width, bitmap.height) / zoom.coerceIn(1f, 2f)).toInt().coerceAtLeast(1)
        val crop = android.graphics.Bitmap.createBitmap(bitmap, (bitmap.width - edge) / 2, (bitmap.height - edge) / 2, edge, edge)
        try {
            val output = java.io.ByteArrayOutputStream()
            for (quality in listOf(82, 68, 52, 36, 22, 10)) {
                output.reset()
                check(crop.compress(Bitmap.CompressFormat.JPEG, quality, output))
                if (output.size() <= 6000) return@withContext java.util.Base64.getEncoder().encodeToString(output.toByteArray())
            }
            throw java.io.IOException("Couldn’t fit this image as a profile photo.")
        } finally {
            if (crop !== bitmap) crop.recycle()
            bitmap.recycle()
        }
    }

    suspend fun applyProfileChoices(choices: PairedPhotoChoices) = withContext(Dispatchers.IO) {
        val partnerChanged = applyProfileChoice(syncedPartnerPhoto(choices.conversation), choices.partnerPhoto)
        val ownChanged = applyProfileChoice(myPhoto(choices.conversation), choices.myPhoto)
        if (partnerChanged || ownChanged) photoState.value += 1
    }

    private fun applyProfileChoice(file: File?, choice: String?): Boolean {
        if (file == null || choice == null) return false
        if (choice.isEmpty()) return file.delete()
        val bytes = runCatching { java.util.Base64.getDecoder().decode(choice) }.getOrNull() ?: return false
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType != "image/jpeg" || bounds.outWidth !in 1..192 || bounds.outHeight !in 1..192) return false
        if (file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) return false
        val output = android.util.AtomicFile(file)
        val stream = output.startWrite()
        try {
            stream.write(bytes)
            output.finishWrite(stream)
        } catch (failure: Throwable) {
            output.failWrite(stream)
            throw failure
        }
        return true
    }

    suspend fun stageWallpaper(uri: Uri) = withContext(Dispatchers.IO) {
        writeImage(uri, stagedPicture, 1600)
    }

    private fun writeImage(uri: Uri, destination: File, maximum: Int) {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val size = info.size
            val scale = minOf(1f, maximum.toFloat() / maxOf(size.width, size.height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((size.width * scale).toInt().coerceAtLeast(1), (size.height * scale).toInt().coerceAtLeast(1))
        }
        try {
            FileOutputStream(destination).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)); it.fd.sync() }
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun applyWallpaper(option: ChatWallpaperOption, staged: Boolean) = withContext(Dispatchers.IO) {
        if (option.preset == -1 && staged) check(stagedPicture.renameTo(picture)) { "Couldn’t save the wallpaper." }
        settings.edit().putInt("preset", option.preset).putInt("tint", option.tint)
            .putFloat("brightness", option.brightness).putFloat("blur", option.blur).apply()
        wallpaperState.value = option
        if (option.preset != -1) picture.delete()
    }
}

internal val LocalPairedTheme = compositionLocalOf { ChatThemeOption() }
internal val LocalPairedDark = compositionLocalOf { true }

@Composable
internal fun PairedConversationTheme(theme: ChatThemeOption, content: @Composable () -> Unit) {
    val dark = when (theme.mode) {
        ChatMode.System -> isSystemInDarkTheme()
        ChatMode.Dark -> true
        ChatMode.Light -> false
    }
    val background = if (dark) vibrantBackground else Color(0xfff8f9f3)
    val foreground = if (dark) Color(0xfff5f5f2) else Color(0xff191d13)
    val muted = if (dark) Color(0xffc2c3cb) else Color(0xff484c42)
    val surfaceVariant = if (dark) vibrantIncoming else Color(0xffe6e9de)
    val rawAccent = Color(theme.accent)
    val luminance = surfaceVariant.luminance()
    val contrastColor = if (dark) Color.White else Color.Black
    val accent = (0..10).asSequence().map { lerp(rawAccent, contrastColor, it / 10f) }
        .firstOrNull { color ->
            val actual = color.luminance()
            (maxOf(actual, luminance) + .05f) / (minOf(actual, luminance) + .05f) >= 4.5f
        } ?: contrastColor
    val onAccent = if (accent.luminance() > .179f) Color.Black else Color.White
    val accentContainer = accent.copy(alpha = .15f).compositeOver(background)
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent, onPrimary = onAccent,
        primaryContainer = accentContainer, onPrimaryContainer = foreground,
        secondary = accent, onSecondary = onAccent,
        secondaryContainer = accentContainer, onSecondaryContainer = foreground,
        surface = background, background = background, onSurface = foreground, onBackground = foreground,
        surfaceVariant = surfaceVariant, onSurfaceVariant = muted,
        surfaceContainer = foreground.copy(alpha = .045f).compositeOver(background),
        surfaceContainerHigh = foreground.copy(alpha = .075f).compositeOver(background),
        surfaceContainerHighest = surfaceVariant,
    )
    CompositionLocalProvider(LocalPairedTheme provides theme, LocalPairedDark provides dark) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, content = content)
    }
}

@Composable
internal fun ChatWallpaper(option: ChatWallpaperOption, picture: File, modifier: Modifier = Modifier) {
    val base = if (option.preset == 0) MaterialTheme.colorScheme.background
        else wallpaperColors.getOrElse(option.preset.coerceIn(1, wallpaperColors.lastIndex)) { chatCharcoal }
    Box(modifier.background(base)) {
        if (option.preset == -1) {
            AsyncImage(model = picture, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(option.blur.dp))
        } else if (option.preset >= 10) {
            val patternColor = wallpaperColors[(option.preset - 10).coerceIn(1, wallpaperColors.lastIndex)]
            Canvas(Modifier.fillMaxSize().background(patternColor).blur(option.blur.dp)) {
                val step = 34.dp.toPx()
                val radius = if (option.preset % 2 == 0) 1.8.dp.toPx() else 8.dp.toPx()
                for (y in 0..(size.height / step).toInt()) {
                    for (x in 0..(size.width / step).toInt()) {
                        drawCircle(Color.White.copy(alpha = 0.055f), radius, Offset(x * step + y % 2 * step / 2, y * step))
                    }
                }
            }
        }
        if (option.tint != 0) Box(Modifier.fillMaxSize().background(Color(option.tint).copy(alpha = 0.26f)))
        val overlay = if (option.brightness <= 1f) Color.Black.copy(alpha = 1f - option.brightness)
            else Color.White.copy(alpha = (option.brightness - 1f) * 0.45f)
        Box(Modifier.fillMaxSize().background(overlay))
    }
}

@Composable
private fun ChatStylePreview(wallpaper: ChatWallpaperOption, source: File, modifier: Modifier = Modifier) {
    val theme = LocalPairedTheme.current
    val bubble = Color(theme.bubble)
    Box(modifier.clip(RoundedCornerShape(18.dp))) {
        ChatWallpaper(wallpaper, source, Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(theme.shape.radius.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Text("Ready to watch?", Modifier.padding(12.dp))
            }
            Surface(Modifier.align(Alignment.End), shape = RoundedCornerShape(theme.shape.radius.dp), color = bubble,
                contentColor = if (bubble.luminance() > 0.4f) Color(0xff11160b) else Color.White) {
                Text("I’m ready.", Modifier.padding(12.dp))
            }
        }
    }
}

@Composable
internal fun ChatThemePage(appearance: PairedAppearance, back: () -> Unit) {
    val theme by appearance.theme.collectAsState()
    val wallpaper by appearance.wallpaper.collectAsState()
    var custom by remember { mutableStateOf(false) }
    var hex by remember { mutableStateOf("") }
    var chatOptions by rememberSaveable { mutableStateOf(false) }
    PairedConversationTheme(theme) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding().verticalScroll(rememberScrollState())) {
            TogetherDetailsHeader("Theme", back)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ChatStylePreview(wallpaper, appearance.pictureSource, Modifier.fillMaxWidth())
                Surface(shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Call controls", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Surface(Modifier.size(36.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_mic_off), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Surface(Modifier.size(36.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                TogetherSettingSection("Appearance") {
                    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (mode in ChatMode.entries) FilterChip(theme.mode == mode, {
                            appearance.applyTheme(theme.copy(mode = mode))
                        }, { Text(mode.name) }, modifier = Modifier.weight(1f))
                    }
                }
                TogetherSettingSection("Accent color") {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((label, bubble) in themeAccents) {
                            val selected = theme.bubble == bubble.toArgb()
                            val swatch = if (label == "Lime") vibrantAccent else bubble
                            Column(Modifier.widthIn(min = 46.dp).selectable(selected, role = Role.RadioButton) {
                                appearance.applyTheme(theme.copy(bubble = bubble.toArgb()))
                            }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Surface(Modifier.size(32.dp), shape = CircleShape, color = swatch,
                                    border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null) {
                                    if (selected) Box(contentAlignment = Alignment.Center) {
                                        Text("✓", color = Color.Black, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                TogetherSettingRow("Chat details", R.drawable.ic_chat, action = { chatOptions = !chatOptions }, trailing = {
                    Text(if (chatOptions) "Hide" else "Show", color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium)
                })
                if (chatOptions) TogetherSettingSection("Bubble style") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (shape in BubbleStyle.entries) FilterChip(theme.shape == shape, {
                            appearance.applyTheme(theme.copy(shape = shape))
                        }, { Text(shape.name) })
                    }
                    TextButton({
                        hex = "%06X".format(theme.bubble and 0xffffff)
                        custom = true
                    }) { Text("Custom color") }
                }
                TextButton({ appearance.applyTheme(ChatThemeOption()) }) { Text("Reset to default") }
            }
        }
        if (custom) {
            val value = hex.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)
            AlertDialog(onDismissRequest = { custom = false }, title = { Text("Custom color") },
                text = { OutlinedTextField(hex, { hex = it.take(7) }, label = { Text("Hex color") }, singleLine = true) },
                confirmButton = { TextButton({
                    value?.let { appearance.applyTheme(theme.copy(bubble = 0xff000000.toInt() or it)) }
                    custom = false
                }, enabled = value != null) { Text("Apply") } },
                dismissButton = { TextButton({ custom = false }) { Text("Cancel") } })
        }
    }
}

@Composable
internal fun ChatWallpaperPage(appearance: PairedAppearance, back: () -> Unit) {
    val active by appearance.wallpaper.collectAsState()
    var draft by remember { mutableStateOf(active) }
    var staged by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                appearance.stageWallpaper(uri)
                staged = true
                draft = draft.copy(preset = -1)
                error = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = "Couldn’t read this image." }
            finally { busy = false }
        }
    }
    val source = if (staged) appearance.stagedPicture else appearance.pictureSource
    androidx.activity.compose.BackHandler(preview) { preview = false }
    if (preview) {
        Box(Modifier.fillMaxSize()) {
            ChatStylePreview(draft, source, Modifier.fillMaxSize())
            Button({ preview = false }, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(18.dp)) {
                Text("Close preview")
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding().verticalScroll(rememberScrollState())) {
        TogetherDetailsHeader("Chat wallpaper", back)
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        ChatStylePreview(draft, source, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ picker.launch(arrayOf("image/*")) }, enabled = !busy) { Text("Choose from gallery") }
            TextButton({ preview = true }) { Text("Preview") }
        }
        TogetherSettingSection("Presets") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Default" to 0, "Dots" to 12, "Pattern" to 13).forEach { (label, id) ->
                FilterChip(draft.preset == id, { draft = draft.copy(preset = id) }, { Text(label) })
            }
        }
        }
        TogetherSettingSection("Solid colors") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            wallpaperColors.forEachIndexed { index, color ->
                ColorChoice(color, "Wallpaper color ${index + 1}", draft.preset == index) { draft = draft.copy(preset = index) }
            }
        }
        }
        TogetherSettingSection("Tint") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton({ draft = draft.copy(tint = 0) }) { Text("None") }
            for ((_, color) in themeAccents.drop(1)) ColorChoice(color, "Wallpaper tint", draft.tint == color.toArgb()) {
                draft = draft.copy(tint = color.toArgb())
            }
        }
        }
        TogetherSettingSection("Brightness and blur") {
        Text("Brightness", style = MaterialTheme.typography.bodySmall)
        Slider(draft.brightness, { draft = draft.copy(brightness = it) }, valueRange = 0.25f..1.35f)
        Text("Blur", style = MaterialTheme.typography.bodySmall)
        Slider(draft.blur, { draft = draft.copy(blur = it) }, valueRange = 0f..28f)
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({
                scope.launch {
                    busy = true
                    try { appearance.applyWallpaper(draft, staged); back() }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { error = "Couldn’t save the wallpaper." }
                    finally { busy = false }
                }
            }, enabled = !busy) { Text("Apply") }
            TextButton({ draft = ChatWallpaperOption() }, enabled = !busy) { Text("Reset") }
        }
        }
    }
}

@Composable
private fun ColorChoice(color: Color, label: String, selected: Boolean, choose: () -> Unit) {
    Surface(onClick = choose, modifier = Modifier.size(38.dp).semantics { contentDescription = label }, shape = CircleShape, color = color,
        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null) {
        Box(contentAlignment = Alignment.Center) {
            if (selected) Text("✓", color = if (color.luminance() > 0.4f) Color.Black else Color.White,
                modifier = Modifier.padding(4.dp))
        }
    }
}
