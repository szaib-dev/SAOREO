package com.codetic.saoreo

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val pair by pairing.state.collectAsState()
    val originalName = if (personal) profiles?.myName?.takeIf { it.isNotBlank() } ?: pairing.localProfileName()
        else pairing.appearance.partnerAlias(conversation) ?: profiles?.partnerName ?: pair.partner.orEmpty()
    var editedName by remember(personal, conversation) { mutableStateOf<String?>(null) }
    val name = editedName ?: originalName
    var photo by remember { mutableStateOf<Uri?>(null) }
    var removePhoto by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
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
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val choose = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            val image = photo ?: currentPhoto?.takeUnless { removePhoto }
            Box(Modifier.size(90.dp)) {
                Surface(onClick = choose, enabled = !busy, modifier = Modifier.fillMaxSize(), shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer) {
                    if (image != null) AsyncImage(image, "Profile photo", Modifier.fillMaxSize().graphicsLayer {
                        scaleX = if (photo != null) zoom else 1f
                        scaleY = scaleX
                    }, contentScale = ContentScale.Crop)
                    else Box(contentAlignment = Alignment.Center) {
                        Text(name.trim().split(Regex("\\s+")).take(2).mapNotNull { it.firstOrNull() }
                            .joinToString("").uppercase().ifEmpty { "?" }, style = MaterialTheme.typography.headlineSmall)
                    }
                }
                SmallFloatingActionButton(choose, Modifier.align(Alignment.BottomEnd).size(32.dp),
                    shape = CircleShape, containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary) {
                    Icon(Icons.Outlined.Edit, "Change profile photo", Modifier.size(16.dp))
                }
            }
            if (photo != null) Slider(zoom, { zoom = it }, valueRange = 1f..2f, enabled = !busy)
            OutlinedTextField(name, { editedName = it.take(64).filterNot(Char::isISOControl) },
                label = { Text(if (personal) "Display name" else "Nickname on this device") },
                singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            if (canRemove || photo != null || !personal && pairing.appearance.partnerAlias(conversation) != null) Row {
                if (canRemove || photo != null) TextButton({ photo = null; removePhoto = true }, enabled = !busy) {
                    Text(if (personal) "Remove photo" else "Reset photo")
                }
                if (!personal && pairing.appearance.partnerAlias(conversation) != null)
                    TextButton({ editedName = "" }, enabled = !busy) { Text("Reset name") }
            }
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        Button(enabled = conversation != null && !busy && (!personal || name.isNotBlank()), onClick = {
            busy = true
            failure = null
            scope.launch {
                try {
                    if (photo != null || removePhoto) {
                        if (personal) pairing.chooseMyPhoto(photo, zoom) else pairing.choosePartnerPhoto(photo, zoom)
                    }
                    if (editedName != null && name.trim() != originalName) {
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
