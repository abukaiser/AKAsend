package com.akasend.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.akasend.app.BuildConfig
import com.akasend.app.storage.AndroidStorage
import com.akasend.app.storage.Destination
import com.akasend.app.transfer.AppSettings
import com.akasend.app.transfer.ThemeMode
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.SurfaceCard

@Composable
fun SettingsScreen(
    settings: AppSettings,
    storage: AndroidStorage,
    onName: (String) -> Unit,
    onDestination: (Destination) -> Unit,
    onTheme: (ThemeMode) -> Unit,
    onClearHistory: () -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var name by rememberSaveable(settings.deviceName) { mutableStateOf(settings.deviceName) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            onDestination(Destination.Folder(uri))
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SurfaceCard {
            SectionTitle("Device name")
            Text("Shown to the other phone during a transfer.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text("Device name") },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onName(name); focus.clearFocus() }),
            )
            TextButton(onClick = { onName(name); focus.clearFocus() }, enabled = name.isNotBlank() && name != settings.deviceName) { Text("Save name") }
        }

        SurfaceCard {
            SectionTitle("Save received files to")
            Column(Modifier.selectableGroup()) {
                val folder = settings.destination as? Destination.Folder
                ChoiceRow(settings.destination is Destination.AppStorage, "AKAsend storage", "Private to this app. Use Open or Share to use the files elsewhere.") {
                    onDestination(Destination.AppStorage)
                }
                ChoiceRow(folder != null, folder?.let { "Folder: " + storage.folderLabel(it.treeUri) } ?: "A folder you choose",
                    if (folder != null && !storage.hasFolderAccess(folder.treeUri)) "Access to this folder was removed. Choose it again." else "Files appear in this folder, e.g. Downloads.") {
                    pickFolder.launch(null)
                }
            }
            OutlinedButton(onClick = { pickFolder.launch(null) }, modifier = Modifier.fillMaxWidth()) { Text("Choose folder…") }
        }

        SurfaceCard {
            SectionTitle("Theme")
            Column(Modifier.selectableGroup()) {
                ChoiceRow(settings.theme == ThemeMode.SYSTEM, "System default", null) { onTheme(ThemeMode.SYSTEM) }
                ChoiceRow(settings.theme == ThemeMode.LIGHT, "Light", null) { onTheme(ThemeMode.LIGHT) }
                ChoiceRow(settings.theme == ThemeMode.DARK, "Dark", null) { onTheme(ThemeMode.DARK) }
            }
        }

        SurfaceCard {
            SectionTitle("History")
            Text("Transfer history is stored only on this phone and excluded from backups.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Clear history") }
        }

        SurfaceCard {
            SectionTitle("About")
            Text("AKAsend ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG) " · TEST BUILD" else "")
            Text("Transfers are encrypted with TLS 1.3. The receiver is verified by the code you scan, and every file is checked with SHA-256 before it is saved.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("Received files are not deleted.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; onClearHistory() }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun ChoiceRow(selected: Boolean, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
