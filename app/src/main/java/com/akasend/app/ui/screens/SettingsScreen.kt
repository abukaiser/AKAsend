package com.akasend.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.akasend.app.BuildConfig
import com.akasend.app.R
import com.akasend.app.storage.AndroidStorage
import com.akasend.app.storage.Destination
import com.akasend.app.transfer.AppSettings
import com.akasend.app.transfer.ThemeMode
import com.akasend.app.ui.Route
import com.akasend.app.ui.components.SectionTitle
import com.akasend.app.ui.components.SurfaceCard
import com.akasend.app.update.AppInfo
import com.akasend.app.update.UpdateManager
import androidx.compose.foundation.shape.RoundedCornerShape

/** "AKAsend 1.1.0" (+ "· TEST BUILD" for debug builds). */
val appVersionLabel: String get() = "AKAsend ${BuildConfig.VERSION_NAME}" + if (BuildConfig.DEBUG) " · TEST BUILD" else ""

/**
 * Settings (from the ⋮ menu): a list of categories, each opening its own page, like AKAalumni's
 * App settings. The pages are below and in UpdatesSection.kt / AboutScreens.kt.
 */
@Composable
fun SettingsScreen(updateAvailable: String?, onOpen: (Route) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SurfaceCard(Modifier.clickable { onOpen(Route.ABOUT) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painterResource(R.drawable.developer_photo), contentDescription = null,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("About AKAsend & the developer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Version ${BuildConfig.VERSION_NAME} • Developed by: ${AppInfo.DEVELOPER_NAME}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        SettingsGroup {
            ListRow(rememberVectorPainter(Icons.Filled.Phone), "Device name", "The name the other phone sees") { onOpen(Route.SETTINGS_DEVICE) }
            ListRow(painterResource(R.drawable.ic_download), "Received files", "Where received files are saved") { onOpen(Route.SETTINGS_FILES) }
            ListRow(painterResource(R.drawable.ic_palette), "Appearance", "System, light or dark theme") { onOpen(Route.SETTINGS_APPEARANCE) }
            ListRow(painterResource(R.drawable.ic_history), "History & privacy", "Clear transfer history, what stays on this phone") { onOpen(Route.SETTINGS_HISTORY) }
            ListRow(
                rememberVectorPainter(Icons.Filled.Refresh), "Updates",
                updateAvailable?.let { "Version $it is available" } ?: "Check for updates, version history",
                highlight = updateAvailable != null,
            ) { onOpen(Route.SETTINGS_UPDATES) }
            ListRow(rememberVectorPainter(Icons.Filled.Info), "Help & about", "Report a problem, about the app and developer") { onOpen(Route.SETTINGS_HELP) }
        }
        Footer()
    }
}

@Composable
fun Footer() {
    Text(
        appVersionLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** A card holding [ListRow]s separated by thin lines. */
@Composable
fun SettingsGroup(content: @Composable () -> Unit) {
    SurfaceCard { Column(Modifier.padding(vertical = 0.dp)) { content() } }
}

@Composable
fun ListRow(
    icon: Painter,
    title: String,
    subtitle: String?,
    highlight: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)?,
) {
    val tint = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ListRow(icon: ImageVector, title: String, subtitle: String?, onClick: (() -> Unit)?) =
    ListRow(rememberVectorPainter(icon), title, subtitle, onClick = onClick)

// ---------------------------------------------------------------- section pages

@Composable
fun DeviceNameSection(settings: AppSettings, onName: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var name by rememberSaveable(settings.deviceName) { mutableStateOf(settings.deviceName) }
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
}

@Composable
fun ReceivedFilesSection(settings: AppSettings, storage: AndroidStorage, onDestination: (Destination) -> Unit) {
    val context = LocalContext.current
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            onDestination(Destination.Folder(uri))
        }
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
}

@Composable
fun AppearanceSection(settings: AppSettings, onTheme: (ThemeMode) -> Unit) {
    SurfaceCard {
        SectionTitle("Theme")
        Column(Modifier.selectableGroup()) {
            ChoiceRow(settings.theme == ThemeMode.SYSTEM, "System default", "Follows the phone's light or dark setting") { onTheme(ThemeMode.SYSTEM) }
            ChoiceRow(settings.theme == ThemeMode.LIGHT, "Light", null) { onTheme(ThemeMode.LIGHT) }
            ChoiceRow(settings.theme == ThemeMode.DARK, "Dark", null) { onTheme(ThemeMode.DARK) }
        }
    }
}

@Composable
fun HistoryPrivacySection(onClearHistory: () -> Unit) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SurfaceCard {
            SectionTitle("History")
            Text("Transfer history is stored only on this phone and excluded from backups.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Clear history") }
        }
        SurfaceCard {
            SectionTitle("Privacy")
            Text(
                "Files go directly from phone to phone over Wi-Fi or Bluetooth, encrypted with TLS 1.3. There are no accounts, " +
                    "analytics, ads or cloud storage. The only internet use is checking GitHub for a new version of AKAsend " +
                    "(Settings → Updates), which you can turn off.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
fun HelpSection(onOpen: (Route) -> Unit) {
    val context = LocalContext.current
    var noMailApp by rememberSaveable { mutableStateOf(false) }
    fun reportProblem() {
        val subject = Uri.encode("AKAsend ${BuildConfig.VERSION_NAME} – problem report")
        val body = Uri.encode(
            "Describe the problem:\n\n\n---\nApp version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" +
                (if (BuildConfig.DEBUG) " test build" else "") + "\nDevice: ${UpdateManager.deviceDescription}\n",
        )
        try {
            context.startActivity(Intent(Intent.ACTION_SENDTO, "mailto:${AppInfo.DEVELOPER_EMAIL}?subject=$subject&body=$body".toUri()))
        } catch (_: ActivityNotFoundException) {
            noMailApp = true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsGroup {
            ListRow(Icons.Filled.Email, "Report a problem", "E-mail the developer (${AppInfo.DEVELOPER_EMAIL})") { reportProblem() }
            ListRow(Icons.Filled.Info, "About AKAsend", "Version ${BuildConfig.VERSION_NAME}") { onOpen(Route.ABOUT) }
            ListRow(Icons.Filled.Person, "About the developer", AppInfo.DEVELOPER_NAME) { onOpen(Route.ABOUT_DEVELOPER) }
        }
        if (noMailApp) Text("No e-mail app found. Write to ${AppInfo.DEVELOPER_EMAIL}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Footer()
    }
}

@Composable
fun SettingSwitch(checked: Boolean, title: String, subtitle: String?, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = null)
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
