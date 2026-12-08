package com.codetic.saoreo

import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class MediaAutoDownload(val label: String) {
    Always("Wi-Fi and mobile data"), Unmetered("Wi-Fi only"), Never("Off")
}

@Composable
internal fun PairedNotificationsPage(pairing: TogetherPairing, back: () -> Unit) {
    val context = LocalContext.current
    val id = pairing.conversationId
    var muted by remember(id) { mutableStateOf(id?.let { PairedChatNotifications.muted(context, it) } == true) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
        TogetherDetailsHeader("Notifications", back)
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TogetherSettingRow("Mute messages", R.drawable.ic_profile_bell, emphasized = muted, trailing = {
            TogetherSettingToggle("Mute messages", muted, { enabled ->
                id?.let { PairedChatNotifications.mute(context, it, enabled) }
                if (enabled) PairedChatNotifications.clear(context)
                muted = enabled
            }, enabled = id != null)
        })
        TogetherSettingRow("Android notification settings", R.drawable.ic_ui_settings, action = {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        })
        }
    }
}

@Composable
internal fun PairedStoragePage(pairing: TogetherPairing, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sizes by remember { mutableStateOf(Triple(0L, 0L, 0L)) }
    var auto by remember { mutableStateOf(pairing.mediaDownload()) }
    var gallery by remember { mutableStateOf(pairing.saveReceivedMediaToGallery()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var instruction by remember { mutableStateOf<String?>(null) }
    var operation by remember { mutableStateOf<Boolean?>(null) }

    suspend fun updateSize() { sizes = pairing.storageSize() }
    LaunchedEffect(pairing.conversationId) { updateSize() }
    fun backup(uri: android.net.Uri?, restore: Boolean) {
        val key = password.toCharArray()
        password = ""
        if (uri == null) { key.fill('\u0000'); return }
        scope.launch {
            busy = true
            instruction = null
            try {
                pairing.chatBackup(uri, key, restore)
                instruction = if (restore) "Backup restored" else "Encrypted backup saved"
                updateSize()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                instruction = if (restore) "Couldn’t restore this backup. Check the file and password."
                    else "Couldn’t write a complete backup."
            } finally {
                key.fill('\u0000')
                busy = false
            }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { backup(it, false) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { backup(it, true) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding()
        .verticalScroll(rememberScrollState())) {
        TogetherDetailsHeader("Storage and backup", back)
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TogetherSettingRow("Conversation database", R.drawable.ic_together_storage, trailing = { Text(Formatter.formatFileSize(context, sizes.third), style = MaterialTheme.typography.bodySmall) })
        TogetherSettingRow("Encrypted media", R.drawable.ic_chat_lock, trailing = { Text(Formatter.formatFileSize(context, sizes.first), style = MaterialTheme.typography.bodySmall) })
        TogetherSettingRow("Media preview cache", R.drawable.ic_profile_image, trailing = { Text(Formatter.formatFileSize(context, sizes.second), style = MaterialTheme.typography.bodySmall) })
        TextButton({
            scope.launch {
                pairing.chat.clearMediaCache()
                updateSize()
                instruction = "Preview cache cleared"
            }
        }, enabled = !busy) { Text("Clear preview cache") }
        TogetherSettingSection("Auto-download media") {
            for (policy in MediaAutoDownload.entries) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                RadioButton(auto == policy, { auto = policy; pairing.mediaDownload(policy) })
                Text(policy.label)
            }
        }
        TogetherSettingRow("Save received media to Gallery", R.drawable.ic_profile_image, trailing = {
            TogetherSettingToggle("Save received media to Gallery", gallery, {
                gallery = it
                pairing.saveReceivedMediaToGallery(it)
            })
        })
        TogetherSettingSection("Encrypted backup") {
            Text("Includes this conversation, call history and locally downloaded attachments.")
            Button({ operation = false }, enabled = !busy && pairing.conversationId != null) { Text("Create backup") }
            OutlinedButton({ operation = true }, enabled = !busy && pairing.conversationId != null) { Text("Restore backup") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            instruction?.let { Text(it) }
        }
        }
    }
    operation?.let { restoring ->
        AlertDialog(onDismissRequest = { operation = null; password = "" },
            title = { Text(if (restoring) "Restore encrypted backup" else "Create encrypted backup") },
            text = {
                Column {
                    if (restoring) Text("The backup is merged into the current paired conversation. Use your own backup.")
                    OutlinedTextField(password, { password = it.take(128) }, label = { Text("Password, at least 12 characters") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = {
                TextButton({
                    operation = null
                    if (restoring) restore.launch(arrayOf("*/*")) else create.launch("SAOREO-Together.saoreobak")
                }, enabled = password.length >= 12) { Text("Continue") }
            }, dismissButton = { TextButton({ operation = null; password = "" }) { Text("Cancel") } })
    }
}
