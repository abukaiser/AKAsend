package com.akasend.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.akasend.app.transfer.Transport
import com.akasend.app.transport.BluetoothSupport
import com.akasend.app.transport.WifiNetworks
import com.akasend.app.ui.FileActions
import com.akasend.app.ui.components.StatusCard
import com.akasend.app.ui.components.Tone

/** Re-evaluated whenever the screen resumes (e.g. after returning from Android settings). */
@Composable
fun rememberResumeTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    return tick
}

fun wifiReady(context: Context): Boolean =
    WifiNetworks.find(context.getSystemService(ConnectivityManager::class.java)) != null

enum class BtStatus { UNSUPPORTED, NEEDS_PERMISSION, OFF, READY }

fun bluetoothStatus(context: Context): BtStatus = when {
    BluetoothSupport.adapter(context) == null -> BtStatus.UNSUPPORTED
    !BluetoothSupport.hasPermission(context) -> BtStatus.NEEDS_PERMISSION
    !BluetoothSupport.isEnabled(context) -> BtStatus.OFF
    else -> BtStatus.READY
}

/**
 * Shows exactly what blocks the chosen transport and the action that fixes it.
 * Returns true when the transport is ready. Wi-Fi and Bluetooth permissions are independent.
 */
@SuppressLint("MissingPermission") // ACTION_REQUEST_ENABLE is only launched after BLUETOOTH_CONNECT is granted.
@Composable
fun transportReadiness(transport: Transport, onChanged: () -> Unit): Boolean {
    val context = LocalContext.current
    rememberResumeTick()
    var refresh by remember { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++; onChanged() }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++; onChanged() }
    @Suppress("UNUSED_EXPRESSION") refresh
    return when (transport) {
        Transport.WIFI -> {
            if (wifiReady(context)) true else {
                StatusCard(Tone.WARNING, "Action needed", "Connect to Wi-Fi",
                    "Both phones must be on the same Wi-Fi network. Internet access isn't needed. You can also turn on the hotspot on one phone and connect the other phone to it.") {
                    Button(onClick = { FileActions.openWifiSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Open Wi-Fi settings") }
                }
                false
            }
        }
        Transport.BLUETOOTH -> when (bluetoothStatus(context)) {
            BtStatus.UNSUPPORTED -> {
                StatusCard(Tone.ERROR, "Unavailable", "This phone has no Bluetooth", "Use Wi-Fi instead."); false
            }
            BtStatus.NEEDS_PERMISSION -> {
                StatusCard(Tone.WARNING, "Permission needed", "Allow access to paired devices",
                    "AKAsend needs the Nearby devices permission to connect to phones you've paired. It doesn't scan for or track devices.") {
                    Button(onClick = { permission.launch(BluetoothSupport.requiredPermissions()) }, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
                    OutlinedButton(onClick = { FileActions.openAppSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Open app settings") }
                }
                false
            }
            BtStatus.OFF -> {
                StatusCard(Tone.WARNING, "Action needed", "Turn on Bluetooth", "Bluetooth must be on for this transfer method.") {
                    Button(onClick = { runCatching { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } }, modifier = Modifier.fillMaxWidth()) { Text("Turn on Bluetooth") }
                }
                false
            }
            BtStatus.READY -> true
        }
    }
}

/** Paired-device picker (sender side). Pairing itself happens in Android settings. */
@Composable
fun PairedDevicePicker(selected: String?, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    rememberResumeTick()
    val devices = BluetoothSupport.pairedDevices(context)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (devices.isEmpty()) {
            StatusCard(Tone.WARNING, "Action needed", "No paired devices",
                "Pair the two phones once in Android Bluetooth settings, then come back. On the other phone, open Bluetooth settings too so it can be found.") {
                Button(onClick = { FileActions.openBluetoothSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Open Bluetooth settings") }
            }
        } else {
            Column(Modifier.selectableGroup()) {
                devices.forEachIndexed { i, d ->
                    if (i > 0) HorizontalDivider()
                    DeviceRow(d.name, selected == d.address) { onSelect(d.address) }
                }
            }
            OutlinedButton(onClick = { FileActions.openBluetoothSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Pair a new device") }
        }
    }
}

@Composable
private fun DeviceRow(name: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(name, modifier = Modifier.padding(start = 12.dp))
    }
}

val NOTIFICATION_PERMISSION = if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
