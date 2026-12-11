package com.akasend.app.ui.screens

import androidx.core.net.toUri
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.akasend.app.protocol.FileState
import com.akasend.app.transfer.Direction
import com.akasend.app.transfer.HistoryEntry
import com.akasend.app.transfer.HistoryStatus
import com.akasend.app.transfer.Messages
import com.akasend.app.transfer.Role as TransferRole
import com.akasend.app.ui.FileActions
import com.akasend.app.ui.components.FileLine
import com.akasend.app.ui.components.StatusCard
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.ui.components.Tone

fun statusLabel(e: HistoryEntry) = when (e.status) {
    HistoryStatus.IN_PROGRESS -> "In progress"
    HistoryStatus.COMPLETED -> "Completed"
    HistoryStatus.PARTIAL -> "Partly completed"
    HistoryStatus.DECLINED -> "Declined"
    HistoryStatus.CANCELED -> "Canceled"
    HistoryStatus.FAILED -> "Failed"
    HistoryStatus.INTERRUPTED -> "Interrupted"
}

fun formatTime(ts: Long): String = DateUtils.getRelativeTimeSpanString(ts, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
fun HistoryScreen(entries: List<HistoryEntry>, onClear: () -> Unit, onRetry: (HistoryEntry) -> Unit, canRetry: (HistoryEntry) -> Boolean) {
    val context = LocalContext.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (entries.isEmpty()) {
            StatusCard(Tone.INFO, "History", "No transfers yet", "Sent and received transfers will appear here. History stays on this phone and is never backed up.")
            return@Column
        }
        entries.forEach { e ->
            val open = expanded == e.id
            SurfaceCard(Modifier.clickable(role = Role.Button, onClickLabel = if (open) "Hide files" else "Show files") { expanded = if (open) null else e.id }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }) {
                HistorySummaryLine(e)
                Text("${Messages.plural(e.files.size, "file")} · ${Messages.bytes(e.totalBytes)}" + (e.peerName?.let { " · ${if (e.direction == Direction.SENT) "to" else "from"} $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                e.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (open) {
                    val role = if (e.direction == Direction.SENT) TransferRole.SEND else TransferRole.RECEIVE
                    e.files.forEach { f ->
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        val state = runCatching { FileState.valueOf(f.state) }.getOrDefault(FileState.NOT_TRANSFERRED)
                        FileLine(f.savedName ?: f.name, Messages.fileState(state, role) + " · " + Messages.bytes(if (f.size >= 0) f.size else f.bytes))
                        if (f.savedUri != null && state == FileState.SAVED) {
                            f.destination?.let { Text("Saved to $it", style = MaterialTheme.typography.bodySmall) }
                            Row {
                                TextButton(onClick = { FileActions.open(context, f.savedUri.toUri(), f.mimeType) }) { Text("Open") }
                                TextButton(onClick = { FileActions.share(context, f.savedUri.toUri(), f.mimeType) }) { Text("Share") }
                            }
                        }
                    }
                    if (canRetry(e)) TextButton(onClick = { onRetry(e) }) { Text("Send again") }
                }
            }
        }
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Clear history") }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clear history?") },
            text = { Text("This removes the list of past transfers. Received files are not deleted.") },
            confirmButton = { TextButton(onClick = { confirm = false; onClear() }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep") } },
        )
    }
}
