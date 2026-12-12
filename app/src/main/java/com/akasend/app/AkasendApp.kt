package com.akasend.app

import android.app.Application
import com.akasend.app.security.IdentityProvider
import com.akasend.app.storage.AndroidStorage
import com.akasend.app.storage.SelectedFile
import com.akasend.app.transfer.HistoryStore
import com.akasend.app.transfer.SettingsStore
import com.akasend.app.transfer.TransferController
import com.akasend.app.update.UpdateManager
import com.akasend.app.update.compareVersions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Process-wide objects. Transfer state lives here, outside any Activity. */
class AkasendApp : Application() {
    lateinit var settings: SettingsStore; private set
    lateinit var history: HistoryStore; private set
    lateinit var storage: AndroidStorage; private set
    lateinit var identities: IdentityProvider; private set
    lateinit var controller: TransferController; private set
    lateinit var updates: UpdateManager; private set

    /** Set to the previous version once after the app was updated (for the "AKAsend was updated" notice). */
    val updatedFrom = MutableStateFlow<String?>(null)

    /** Files chosen for sending (from the picker or the Share menu). */
    val selection = MutableStateFlow<List<SelectedFile>>(emptyList())

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        history = HistoryStore(filesDir)
        storage = AndroidStorage(this)
        identities = IdentityProvider(this)
        controller = TransferController(this, identities, storage, settings, history)
        // A fresh process never has an active transfer: anything left over was interrupted.
        history.markInterrupted()
        updates = UpdateManager(this, settings)
        val last = settings.lastRunVersion()
        val current = updates.currentVersion
        if (last != current) {
            settings.setLastRunVersion(current)
            updates.cleanDownloads()
            if (last != null && compareVersions(current, last) > 0) updatedFrom.value = last
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            storage.clearStaging()
            runCatching { identities.get() } // create/verify the TLS identity ahead of first use
        }
    }
}
