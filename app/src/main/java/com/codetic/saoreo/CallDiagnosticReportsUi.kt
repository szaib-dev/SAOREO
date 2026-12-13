package com.codetic.saoreo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedCallReportsSheet(close: () -> Unit) {
    val context = LocalContext.current
    val archive = remember(context) { CallDiagnosticReports.get(context) }
    val reports by archive.reports.collectAsState()
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = reports.firstOrNull { it.id == selectedId }
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.92f).padding(horizontal = 16.dp)) {
            Text("Saved call reports", style = MaterialTheme.typography.titleLarge)
            Text("Latest 6 calls save automatically on this phone, including dropped calls. Your partner can keep their current app.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            if (selected == null) {
                if (reports.isEmpty()) Text("No reports yet. Make a call, then return here to share its report.", Modifier.padding(vertical = 16.dp))
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(reports, key = { it.id }) { report ->
                        OutlinedCard(Modifier.fillMaxWidth().clickable { selectedId = report.id }) {
                            Column(Modifier.padding(14.dp)) {
                                Text(if (report.startedAt == 0L) "Previous call" else DateFormat.getDateTimeInstance().format(Date(report.startedAt)))
                                Text(if (report.endedAt != null) "Saved after call" else "Saved checkpoint · available after interruption",
                                    style = MaterialTheme.typography.bodySmall)
                                Text("Open report", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            } else {
                Row {
                    TextButton({ selectedId = null }) { Text("All reports") }
                    TextButton({
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("SAOREO call report", selected.text))
                    }) { Text("Copy report") }
                    TextButton(enabled = !sharing, onClick = {
                        sharing = true; error = null
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) {
                                    val directory = File(context.cacheDir, "call-report-exports").apply { mkdirs() }
                                    // Exports are disposable copies; persistent originals remain private.
                                    directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
                                    File(directory, "SAOREO-call-${selected.id}.txt").apply { writeText(selected.text, Charsets.UTF_8) }
                                }
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".transcripts", file)
                                val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, "SAOREO call diagnostics")
                                    .apply {
                                        clipData = ClipData.newRawUri("Call report", uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                context.startActivity(Intent.createChooser(intent, "Share call report"))
                            } catch (_: Exception) { error = "Couldn’t share the file. Copy report is also available." }
                            finally { sharing = false }
                        }
                    }) { Text("Share TXT") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val blocks = remember(selected.text) { selected.text.lineSequence().chunked(20).map { it.joinToString("\n") }.toList() }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp)) {
                    items(blocks) { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp)) }
                }
            }
            TextButton(close, Modifier.fillMaxWidth()) { Text("Close") }
        }
    }
}
