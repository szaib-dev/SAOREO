package com.codetic.saoreo

import android.content.Context
import android.icu.lang.UCharacter
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray

internal class ChatPickerPreferences(context: Context, private val conversation: String) {
    private val preferences = context.getSharedPreferences("paired-chat-picker", Context.MODE_PRIVATE)

    var emojiTab: Boolean
        get() = preferences.getBoolean("$conversation:emoji-tab", false)
        set(value) { preferences.edit().putBoolean("$conversation:emoji-tab", value).apply() }

    fun recent(kind: String): List<String> {
        val stored = JSONArray(preferences.getString("$conversation:$kind", "[]") ?: "[]")
        return List(stored.length()) { stored.getString(it) }
    }

    fun used(kind: String, value: String): List<String> {
        val next = (listOf(value) + recent(kind).filterNot { it == value }).take(24)
        preferences.edit().putString("$conversation:$kind", JSONArray(next).toString()).apply()
        return next
    }
}

internal val chatEmojiGroups = linkedMapOf(
    "Faces" to "😀 😃 😄 😁 😆 😅 😂 🤣 🥹 😊 🙂 🙃 🫠 😉 😌 😍 🥰 😘 😚 😋 😛 😜 🤪 🥺 ☺️ 😇 🤭 🫢 🫣 🤫 🤔 🫡 😎 🤓 🥸 😏 🙄 😬 😴 🥱 🫩 😮 😯 😲 😳 🫨 😔 😕 🫤 😢 😭 😤 😠 🤯 😱 🥵 🥶 🤗 🥳 😶‍🌫️ 🫥 😵‍💫 🤩 🤐 😑 😒 😩 😮‍💨 😈 💀".split(" "),
    "People" to "👋 🤚 🖐️ ✋ 🖖 👌 🤌 🤏 ✌️ 🤞 🫰 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 🫶 👐 🤲 🤝 🙏 ✍️ 💪 👀 🫂 🫵 🫸 🫷 💅 🤳 🧏 🤷 🤦 🙋 💃 🕺".split(" "),
    "Hearts" to "❤️ 🩷 🧡 💛 💚 🩵 💙 💜 🤎 🖤 🩶 🤍 💔 ❤️‍🔥 ❤️‍🩹 ❣️ 💕 💞 💓 💗 💖 💘 💝 💟 💌 💋 ✨ 💫 💯 🔥".split(" "),
    "Nature" to "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐥 🐧 🦉 🦋 🐝 🐢 🐙 🦄 🐈 🐈‍⬛ 🦦 🦜 🕊️ 🪿 🌻 🌹 🌷 🌸 🪷 🍀 🌿 🌵 🌴 🌈 🌤️ 🌊 🌙 ⭐ ☀️".split(" "),
    "Food" to "🍎 🍓 🍉 🍒 🍋 🥭 🫐 🥑 🌶️ 🥐 🥨 🍔 🍟 🍕 🌮 🍜 🍛 🍣 🍿 🍪 🍰 🍫 🍩 🍦 🧋 ☕ 🍵 🧃 🥤 🥂 🍽️".split(" "),
    "Activities" to "🎉 🎊 🎈 🎁 🎂 🎀 🪩 🎵 🎧 🎤 📸 🎨 🎮 🏆 ⚽ 🏏 🏀 🎯 🧩 🎲 🚗 ✈️ 🚀 🏝️ 🏡 🛍️ 📚 🧸 🪄 💡 💎 ✅ ❌ ⚡ 💬".split(" "),
)

private val pickerEmojiFont = FontFamily(Font(R.font.chat_emoji))

@Composable
internal fun ChatExpressionPicker(
    emojiTab: Boolean,
    setEmojiTab: (Boolean) -> Unit,
    stickers: List<PairedMessage>,
    recentStickers: List<String>,
    recentEmoji: List<String>,
    importing: Boolean,
    importError: String?,
    onImport: () -> Unit,
    onSticker: (PairedMessage) -> Unit,
    onDelete: (Set<String>) -> Unit,
    onEmoji: (String) -> Unit,
    pairing: TogetherPairing,
) {
    var category by rememberSaveable { mutableStateOf("Faces") }
    var pack by rememberSaveable { mutableStateOf<String?>(null) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun toggle(sticker: PairedMessage) {
        managing = true
        selectedIds = if (sticker.id in selectedIds) selectedIds - sticker.id else selectedIds + sticker.id
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text("Delete selected stickers?") },
            text = { Text("Remove " + selectedIds.size + " from your sticker library.") },
            confirmButton = { TextButton({
                onDelete(selectedIds)
                confirmDelete = false
                selectedIds = emptySet()
                managing = false
            }) { Text("Delete") } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
    }
    val colors = MaterialTheme.colorScheme
    val packs = remember(stickers) { stickers.map { it.body }.distinct().sorted() }
    val currentPack = pack?.takeIf { it in packs }
    val stickerKey: (PairedMessage) -> String = { it.id }
    val recent = remember(stickers, recentStickers) {
        val byId = stickers.associateBy { it.id }
        recentStickers.mapNotNull(byId::get)
    }
    val targetHeight = (LocalConfiguration.current.screenHeightDp * .41f).toInt().coerceIn(130, 310).dp
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = colors.surfaceContainerHigh, tonalElevation = 2.dp) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f).background(colors.surfaceContainerLowest, CircleShape)
                    .padding(3.dp).selectableGroup()) {
                    for ((label, emoji) in listOf("Stickers" to false, "Emoji" to true)) {
                        val active = emoji == emojiTab
                        Box(Modifier.weight(1f).height(42.dp).background(
                            if (active) colors.secondaryContainer else colors.surfaceContainerLowest, CircleShape)
                            .selectable(active, role = Role.Tab) { setEmojiTab(emoji) },
                            contentAlignment = Alignment.Center) {
                            Text(label, style = MaterialTheme.typography.labelLarge,
                                color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
                        }
                    }
                }
                if (!emojiTab && stickers.isNotEmpty()) IconToggleButton(managing, {
                    managing = it
                    if (!it) selectedIds = emptySet()
                }) {
                    Icon(Icons.Outlined.Delete, if (managing) "Finish managing stickers" else "Manage stickers")
                }
                if (!emojiTab) FilledTonalIconButton(onImport, enabled = !importing) {
                    Icon(Icons.Outlined.Add, "Import stickers")
                }
            }
            if (!emojiTab && managing) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(selectedIds.size.toString() + " selected", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                TextButton({ confirmDelete = true }, enabled = selectedIds.isNotEmpty()) { Text("Delete") }
            }
            if (!emojiTab && importError != null) Text(importError, Modifier.padding(vertical = 7.dp),
                color = colors.error, style = MaterialTheme.typography.bodySmall)
            if (emojiTab || packs.size > 1) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (emojiTab) chatEmojiGroups.keys.forEach { name ->
                        FilterChip(category == name, { category = name }, label = { Text(name) })
                    } else {
                        FilterChip(currentPack == null, { pack = null }, label = { Text("All packs") })
                        packs.forEach { name ->
                            FilterChip(currentPack == name, { pack = name }, label = { Text(name) })
                        }
                    }
                }
            }
            if (!emojiTab && stickers.isEmpty()) {
                Column(Modifier.fillMaxWidth().heightIn(min = 98.dp, max = targetHeight).padding(8.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (importing) "Adding stickers…" else "Your shared sticker library",
                        style = MaterialTheme.typography.titleSmall)
                    if (!importing) TextButton(onImport) { Text("Add an image or ZIP pack") }
                }
            } else key(emojiTab, category, currentPack) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(if (emojiTab) 48.dp else 70.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = targetHeight),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (emojiTab) {
                        if (recentEmoji.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) { PickerSection("Recently used") }
                            items(recentEmoji, key = { "recent:$it" }) { PickerEmoji(it, onEmoji) }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) { PickerSection(category) }
                        items(chatEmojiGroups.getValue(category), key = { "group:$it" }) { PickerEmoji(it, onEmoji) }
                    } else {
                        if (currentPack == null && recent.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) { PickerSection("Recently used") }
                            items(recent, key = { "recent:" + stickerKey(it) }) { PickerSticker(pairing, it, managing, it.id in selectedIds, onSticker, ::toggle) }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) { PickerSection(currentPack ?: "Shared stickers") }
                        items(stickers.filter { currentPack == null || it.body == currentPack },
                            key = { "library:" + stickerKey(it) }) { PickerSticker(pairing, it, managing, it.id in selectedIds, onSticker, ::toggle) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerSection(label: String) {
    Text(label, Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun PickerEmoji(emoji: String, onEmoji: (String) -> Unit) {
    val description = remember(emoji) {
        UCharacter.getName(emoji.codePointAt(0))?.lowercase()?.replaceFirstChar(Char::uppercaseChar) ?: emoji
    }
    Surface(onClick = { onEmoji(emoji) }, modifier = Modifier.height(46.dp)
        .semantics { contentDescription = description }, shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(contentAlignment = Alignment.Center) {
            Text(emoji, fontSize = 26.sp, fontFamily = pickerEmojiFont)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PickerSticker(
    pairing: TogetherPairing, sticker: PairedMessage, managing: Boolean, marked: Boolean,
    onSticker: (PairedMessage) -> Unit, onSelect: (PairedMessage) -> Unit,
) {
    var retry by remember { mutableIntStateOf(0) }
    val (file, unavailable) = rememberStickerFile(pairing, sticker, retry)
    val syncFailed = sticker.outgoing && sticker.status == -1
    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(13.dp)).semantics {
        if (managing) selected = marked
    }.combinedClickable(
        role = Role.Button,
        onClickLabel = if (managing) "Toggle sticker selection" else "Send sticker",
        onLongClickLabel = "Select sticker",
        onLongClick = { onSelect(sticker) },
        onClick = {
            when {
                managing -> onSelect(sticker)
                file != null -> onSticker(sticker)
                syncFailed -> pairing.retryMessage(sticker.id)
                else -> retry++
            }
        },
    )) {
        ChatStickerImage(file, Modifier.fillMaxSize().padding(6.dp), unavailable)
        if (managing) Checkbox(marked, null, Modifier.align(Alignment.TopEnd).size(26.dp))
        else if (syncFailed) Icon(painterResource(R.drawable.ic_chat_retry), null,
            Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp), tint = MaterialTheme.colorScheme.error)
    }
}
