package com.akasend.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.akasend.app.AkasendApp
import com.akasend.app.R
import com.akasend.app.protocol.FileState
import com.akasend.app.security.QrPayload
import com.akasend.app.storage.SourceFiles
import com.akasend.app.transfer.Direction
import com.akasend.app.transfer.HistoryEntry
import com.akasend.app.transfer.Phase
import com.akasend.app.transfer.Role
import com.akasend.app.transfer.SendRequest
import com.akasend.app.transfer.TransferService
import com.akasend.app.transfer.Transport
import com.akasend.app.ui.screens.HistoryScreen
import com.akasend.app.ui.screens.HomeScreen
import com.akasend.app.ui.screens.NOTIFICATION_PERMISSION
import com.akasend.app.ui.screens.ReceiveScreen
import com.akasend.app.ui.screens.ScannerScreen
import com.akasend.app.ui.screens.SendScreen
import com.akasend.app.ui.screens.AboutDeveloperScreen
import com.akasend.app.ui.screens.AboutScreen
import com.akasend.app.ui.screens.AppearanceSection
import com.akasend.app.ui.screens.DeviceNameSection
import com.akasend.app.ui.screens.HelpSection
import com.akasend.app.ui.screens.HistoryPrivacySection
import com.akasend.app.ui.screens.ReceivedFilesSection
import com.akasend.app.ui.screens.SettingsScreen
import com.akasend.app.ui.screens.UpdateAvailableDialog
import com.akasend.app.ui.screens.UpdatedNoticeDialog
import com.akasend.app.ui.screens.UpdatesSection
import com.akasend.app.ui.screens.VersionHistoryScreen
import com.akasend.app.update.notesSince
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Route(val title: String) {
    HOME("AKAsend"), SEND("Send"), RECEIVE("Receive"), HISTORY("History"), SETTINGS("Settings"),
    SETTINGS_DEVICE("Device name"), SETTINGS_FILES("Received files"), SETTINGS_APPEARANCE("Appearance"),
    SETTINGS_HISTORY("History & privacy"), SETTINGS_UPDATES("Updates"), SETTINGS_HELP("Help & about"),
    VERSION_HISTORY("Version history"), ABOUT("About AKAsend"), ABOUT_DEVELOPER("About the developer"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(app: AkasendApp, route: Route, onRoute: (Route) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by app.controller.state.collectAsStateWithLifecycle()
    val history by app.history.entries.collectAsStateWithLifecycle()
    val selection by app.selection.collectAsStateWithLifecycle()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val update by app.updates.state.collectAsStateWithLifecycle()
    val updatedFrom by app.updatedFrom.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { app.updates.checkOnStart() }

    var sendTransport by rememberSaveable { mutableStateOf(app.controller.lastSend?.transport ?: Transport.WIFI) }
    var receiveTransport by rememberSaveable { mutableStateOf(Transport.WIFI) }
    var btAddress by rememberSaveable { mutableStateOf(app.controller.lastSend?.bluetoothAddress) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var scanError by rememberSaveable { mutableStateOf<String?>(null) }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askNotificationsOnce() {
        val p = NOTIFICATION_PERMISSION ?: return
        if (ContextCompat.checkSelfPermission(context, p) != PackageManager.PERMISSION_GRANTED) notifPermission.launch(p)
    }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { scanError = null; scanning = true } else {
            scanError = "Camera access is needed to scan the receiver's code. Allow Camera for AKAsend in Settings → Apps."
        }
    }

    // Keep the user on the screen of an active session.
    LaunchedEffect(state.role, state.phase is Phase.Idle) {
        when (state.role) {
            Role.SEND -> if (route != Route.SEND) onRoute(Route.SEND)
            Role.RECEIVE -> if (route != Route.RECEIVE) onRoute(Route.RECEIVE)
            null -> Unit
        }
    }

    fun startScan() {
        scanError = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    fun onScanned(raw: String) {
        scanning = false
        val payload = QrPayload.parse(raw.trim())
        scanError = when {
            payload == null && QrPayload.isOtherVersion(raw) -> "This code comes from a different AKAsend version. Install the same version on both phones."
            payload == null -> "That isn't an AKAsend receive code. On the receiving phone open AKAsend → Receive and scan the code it shows."
            payload.transport.name != sendTransport.name -> {
                val other = if (sendTransport == Transport.WIFI) "Bluetooth" else "Wi-Fi"
                "This code is for $other. Choose $other above, or on the receiving phone choose ${sendTransport.label}."
            }
            else -> null
        }
        if (payload == null || scanError != null) return
        askNotificationsOnce()
        scope.launch {
            val resolver = context.contentResolver
            val checked = withContext(Dispatchers.IO) {
                app.selection.value.map { if (it.available && SourceFiles.isReadable(resolver, it.uri)) it else it.copy(available = false) }
            }
            app.selection.value = checked
            val usable = checked.filter { it.available }
            if (usable.isEmpty()) {
                scanError = "The selected files can no longer be read. Choose them again."
                return@launch
            }
            if (app.controller.startSend(SendRequest(sendTransport, usable, btAddress), payload)) TransferService.start(context)
        }
    }

    fun retrySend() {
        val last = app.controller.lastSend ?: return
        val outcome = (state.phase as? Phase.Finished)?.outcome
        val delivered = outcome?.files?.filter { it.state == FileState.SAVED }?.map { it.index }?.toSet().orEmpty()
        app.selection.value = last.files.filterIndexed { i, _ -> i !in delivered }
        sendTransport = last.transport
        btAddress = last.bluetoothAddress
        app.controller.dismiss()
        onRoute(Route.SEND)
    }

    fun canRetry(e: HistoryEntry): Boolean {
        val last = app.controller.lastSend ?: return false
        return e.direction == Direction.SENT && e.files.map { it.name } == last.files.map { it.name } && !state.isActive
    }

    if (scanning) {
        BackHandler { scanning = false }
        ScannerScreen(
            hint = "Point the camera at the code on the receiving phone (${sendTransport.label}).",
            onResult = ::onScanned,
            onClose = { scanning = false },
        )
        return
    }

    BackHandler(enabled = route != Route.HOME) { onBack() }

    // "Update available" (automatic check) – never on top of a transfer.
    if (update.showPopup && !state.isActive) UpdateAvailableDialog(update, app.updates)
    updatedFrom?.let { from ->
        UpdatedNoticeDialog(from, notesSince(from, app.updates.currentVersion)) { app.updatedFrom.value = null }
    }
    val updateAvailable = update.info?.takeIf { it.hasUpdate }?.latest

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(route.title) },
                navigationIcon = {
                    if (route != Route.HOME) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (route == Route.HOME) {
                        IconButton(onClick = { onRoute(Route.HISTORY) }) { Icon(painterResource(R.drawable.ic_history), contentDescription = "History") }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                BadgedBox(badge = { if (updateAvailable != null) Badge() }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                                }
                            }
                            MainMenu(
                                expanded = menuOpen, updateAvailable = updateAvailable, onDismiss = { menuOpen = false },
                                onChoose = { r ->
                                    menuOpen = false
                                    if (r == Route.SETTINGS_UPDATES && !update.checking && update.progress == null && update.ready == null) app.updates.check()
                                    onRoute(r)
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            when (route) {
                Route.HOME -> HomeScreen(
                    active = state, recent = history,
                    onSend = { onRoute(Route.SEND) }, onReceive = { onRoute(Route.RECEIVE) },
                    onOpenActive = { onRoute(if (state.role == Role.SEND) Route.SEND else Route.RECEIVE) },
                    onHistory = { onRoute(Route.HISTORY) },
                )
                Route.SEND -> SendScreen(
                    app, state, selection, sendTransport, { sendTransport = it; scanError = null }, btAddress, { btAddress = it },
                    scanError, ::startScan, ::retrySend,
                )
                Route.RECEIVE -> ReceiveScreen(app, state, receiveTransport, { receiveTransport = it }) { t ->
                    askNotificationsOnce()
                    if (app.controller.startReceive(t)) TransferService.start(context)
                }
                Route.HISTORY -> HistoryScreen(history, onClear = app.history::clear, onRetry = { retrySend() }, canRetry = ::canRetry)
                Route.SETTINGS -> SettingsScreen(updateAvailable, onRoute)
                Route.SETTINGS_DEVICE -> DeviceNameSection(settings, app.settings::setDeviceName)
                Route.SETTINGS_FILES -> ReceivedFilesSection(settings, app.storage, app.settings::setDestination)
                Route.SETTINGS_APPEARANCE -> AppearanceSection(settings, app.settings::setTheme)
                Route.SETTINGS_HISTORY -> HistoryPrivacySection(app.history::clear)
                Route.SETTINGS_UPDATES -> UpdatesSection(update, settings.autoUpdateCheck, app.settings::setAutoUpdateCheck, app.updates, onRoute)
                Route.SETTINGS_HELP -> HelpSection(onRoute)
                Route.VERSION_HISTORY -> VersionHistoryScreen()
                Route.ABOUT -> AboutScreen(onRoute)
                Route.ABOUT_DEVELOPER -> AboutDeveloperScreen()
            }
        }
    }
}

/** The ⋮ (three dots) menu at the top right of Home, like AKAalumni's header menu. */
@Composable
private fun MainMenu(expanded: Boolean, updateAvailable: String?, onDismiss: () -> Unit, onChoose: (Route) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        @Composable
        fun item(icon: ImageVector, label: String, route: Route, highlight: Boolean = false) = DropdownMenuItem(
            text = { Text(label, color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
            leadingIcon = { Icon(icon, contentDescription = null, tint = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = { onChoose(route) },
        )
        item(Icons.Filled.Settings, "Settings", Route.SETTINGS)
        item(Icons.Filled.Refresh, updateAvailable?.let { "Update to $it" } ?: "Check for updates", Route.SETTINGS_UPDATES, highlight = updateAvailable != null)
        HorizontalDivider()
        item(Icons.Filled.Email, "Report a problem", Route.SETTINGS_HELP)
        item(Icons.Filled.Info, "About AKAsend", Route.ABOUT)
        item(Icons.Filled.Person, "About the developer", Route.ABOUT_DEVELOPER)
    }
}
