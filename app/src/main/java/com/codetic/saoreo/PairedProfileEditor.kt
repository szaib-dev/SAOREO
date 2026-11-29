package com.codetic.saoreo

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PairedProfileEditor(pairing: TogetherPairing, personal: Boolean, close: () -> Unit) {
    val profiles by pairing.chat.photos.collectAsState()
    val revision by pairing.appearance.photoRevision.collectAsState()
    val conversation = pairing.conversationId
    val originalName = if (personal) profiles?.myName else pairing.appearance.partnerAlias(conversation)
    var name by remember(personal, conversation) { mutableStateOf(originalName.orEmpty()) }
    var photo by remember { mutableStateOf<Uri?>(null) }
    var removePhoto by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            photo = uri
            zoom = 1f
            removePhoto = false
        }
    }
    val currentPhoto = remember(revision, conversation, personal) {
        if (personal) pairing.appearance.myPhoto(conversation) else pairing.appearance.partnerPhoto(conversation)
    }?.takeIf { it.isFile }
    val canRemove = if (personal) currentPhoto != null else pairing.appearance.hasPartnerPhotoOverride(conversation)
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = {
        Text(if (personal) "My profile" else "Partner appearance")
    }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(64).filterNot(Char::isISOControl) },
                label = { Text(if (personal) "Display name" else "Nickname on this device") },
                singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            (photo ?: currentPhoto?.takeUnless { removePhoto })?.let { image ->
                Box(Modifier.align(Alignment.CenterHorizontally).size(92.dp).clip(CircleShape)) {
                    AsyncImage(image, "Profile crop preview",
                        Modifier.fillMaxSize().graphicsLayer {
                            scaleX = if (photo != null) zoom else 1f
                            scaleY = scaleX
                        }, contentScale = ContentScale.Crop)
                }
            }
            if (photo != null) Slider(zoom, { zoom = it }, valueRange = 1f..2f, enabled = !busy)
            Row {
                TextButton({ picker.launch(arrayOf("image/*")) }, enabled = !busy) { Text("Choose photo") }
                if (canRemove || photo != null) TextButton({ photo = null; removePhoto = true }, enabled = !busy) {
                    Text(if (personal) "Remove photo" else "Reset photo")
                }
            }
            if (originalName != null || name.isNotBlank()) TextButton({ name = "" }, enabled = !busy) { Text("Reset name") }
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = conversation != null && !busy, onClick = {
            busy = true
            failure = null
            scope.launch {
                try {
                    if (photo != null || removePhoto) {
                        if (personal) pairing.chooseMyPhoto(photo, zoom) else pairing.choosePartnerPhoto(photo, zoom)
                    }
                    if (name.trim() != originalName.orEmpty()) {
                        if (personal) pairing.saveMyName(name.trim()) else pairing.renamePartnerLocally(name.trim())
                    }
                    close()
                } catch (cancel: CancellationException) { throw cancel }
                catch (error: Exception) { failure = error.message ?: "Couldn’t save the profile." }
                finally { busy = false }
            }
        }) { Text("Save") }
    }, dismissButton = { TextButton(close, enabled = !busy) { Text("Cancel") } })
}
