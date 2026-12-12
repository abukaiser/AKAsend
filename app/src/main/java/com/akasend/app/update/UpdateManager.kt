package com.akasend.app.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.akasend.app.BuildConfig
import com.akasend.app.transfer.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * "Check for updates" and in-app update, like AKAalumni:
 *
 * 1. Reads latest.json from the latest release of the public AKAsend-releases repository.
 * 2. Downloads the APK of this app's channel (test or release) into the app's cache with progress.
 * 3. Checks size, SHA-256 (from latest.json), package name, version and signing key.
 * 4. Opens Android's installer. Android always shows its own "Update?" screen (apps can't update
 *    silently) and the first time asks the user to allow AKAsend to install apps.
 *
 * Needs REQUEST_INSTALL_PACKAGES (AndroidManifest.xml): remove this feature if the app is ever
 * published on Google Play, which handles updates itself.
 */
class UpdateManager(private val context: Context, private val settings: SettingsStore) {

    data class State(
        val checking: Boolean = false,
        /** Result of the last successful check. */
        val info: UpdateInfo? = null,
        /** 0…1 while downloading. */
        val progress: Float? = null,
        /** Downloaded and verified APK, ready to install. */
        val ready: File? = null,
        /** Message for the user after a failed check / download / install. */
        val error: String? = null,
        /** The "Update available" popup (automatic check on start). */
        val showPopup: Boolean = false,
        /** Shown once after a manual check found nothing newer. */
        val upToDate: Boolean = false,
    )

    enum class InstallResult { STARTED, NEEDS_PERMISSION, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var autoChecked = false
    /** "Later" lasts until the app process ends. */
    private var laterThisRun = false

    val channel: String = if (BuildConfig.DEBUG) "test" else "release"
    val currentVersion: String = baseVersion(BuildConfig.VERSION_NAME)
    private val dir get() = File(context.cacheDir, "updates")

    /** Quiet check once per app start (if allowed in Settings → Updates). Failures show nothing. */
    fun checkOnStart() {
        if (autoChecked || laterThisRun || !settings.state.value.autoUpdateCheck) return
        autoChecked = true
        checkJob = scope.launch {
            delay(START_DELAY_MS) // let the Home screen appear first
            val info = runCatching { fetch() }.getOrNull() ?: return@launch
            _state.update { s ->
                s.copy(info = info, showPopup = info.hasUpdate && !laterThisRun && s.progress == null && s.ready == null)
            }
        }
    }

    /** Manual check (Settings → Updates). */
    fun check() {
        if (_state.value.checking || _state.value.progress != null) return
        _state.update { it.copy(checking = true, error = null, upToDate = false) }
        checkJob = scope.launch {
            val result = runCatching { fetch() }
            _state.update { s ->
                result.fold(
                    onSuccess = { info ->
                        s.copy(checking = false, info = info, upToDate = !info.hasUpdate,
                            ready = s.ready.takeIf { info.hasUpdate && s.info?.latest == info.latest })
                    },
                    onFailure = { e -> s.copy(checking = false, error = messageFor(e)) },
                )
            }
        }
    }

    fun later() {
        laterThisRun = true
        _state.update { it.copy(showPopup = false) }
    }

    fun clearMessages() = _state.update { it.copy(error = null, upToDate = false) }

    /** Download and verify the new APK; on success the installer is opened by the UI ([install]). */
    fun download(onReady: (File) -> Unit = {}) {
        val info = _state.value.info ?: return
        val asset = info.apk ?: return
        if (downloadJob?.isActive == true) return
        _state.update { it.copy(progress = 0f, error = null, ready = null) }
        downloadJob = scope.launch {
            val result = runCatching { downloadAndVerify(info.latest, asset) }
            result.onSuccess { file ->
                _state.update { it.copy(progress = null, ready = file) }
                launch(Dispatchers.Main) { onReady(file) }
            }.onFailure { e ->
                _state.update { it.copy(progress = null, error = messageFor(e)) }
            }
        }
    }

    /**
     * Opens Android's installer for the verified APK. Call from an Activity context.
     * Returns NEEDS_PERMISSION (after opening the "Install unknown apps" setting) if the user
     * hasn't allowed AKAsend to install apps yet; they come back and tap Install again.
     */
    fun install(activityContext: Context): InstallResult {
        val file = _state.value.ready?.takeIf { it.isFile } ?: return InstallResult.FAILED
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(error = "Allow AKAsend to install updates (turn on “Allow from this source”), then come back and tap Install.") }
            openInstallPermission(activityContext)
            return InstallResult.NEEDS_PERMISSION
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            activityContext.startActivity(intent)
            InstallResult.STARTED
        } catch (_: ActivityNotFoundException) {
            _state.update { it.copy(error = "Could not open Android's installer.") }
            InstallResult.FAILED
        } catch (_: IllegalArgumentException) {
            _state.update { it.copy(error = "Could not open the downloaded file. Download it again.") }
            InstallResult.FAILED
        }
    }

    /** Android setting "Install unknown apps" for AKAsend. */
    fun openInstallPermission(activityContext: Context) {
        runCatching {
            activityContext.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()),
            )
        }
    }

    /** Remove downloaded update files (called once the app runs a new version). */
    fun cleanDownloads() {
        scope.launch { dir.listFiles()?.forEach { it.delete() } }
    }

    // ---- internals ----

    private class UserMessage(message: String) : IOException(message)

    private fun messageFor(e: Throwable): String = when (e) {
        is UserMessage -> e.message.orEmpty()
        is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException ->
            "Couldn't reach GitHub. Check your internet connection and try again."
        else -> "Couldn't check or download the update. Check your internet connection and try again."
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true // github.com → release-assets.githubusercontent.com (both HTTPS)
        c.setRequestProperty("User-Agent", "AKAsend/$currentVersion (Android)")
        val code = c.responseCode
        when {
            code == 404 -> throw UserMessage("No version has been published yet.")
            code == 403 || code == 429 -> throw UserMessage("GitHub is limiting downloads on this network right now. Try again later or on Wi-Fi.")
            code !in 200..299 -> throw UserMessage("GitHub answered $code. Try again later.")
        }
        return c
    }

    private fun fetch(): UpdateInfo {
        val c = open(AppInfo.LATEST_MANIFEST_URL)
        try {
            val bytes = c.inputStream.use { input ->
                val buf = ByteArray(MAX_MANIFEST_BYTES + 1)
                var n = 0
                while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                if (n > MAX_MANIFEST_BYTES) throw UserMessage("The update information is too large.")
                buf.copyOf(n)
            }
            return runCatching { parseManifest(bytes.decodeToString(), currentVersion, channel) }
                .getOrElse { throw UserMessage("The update information on GitHub could not be read.") }
        } finally {
            c.disconnect()
        }
    }

    private suspend fun downloadAndVerify(version: String, asset: UpdateManifest.Asset): File {
        if (asset.size > MAX_APK_BYTES) throw UserMessage("The update file is unexpectedly large.")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "AKAsend-update-$version.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val c = open(asset.url)
        try {
            var written = 0L
            var lastShown = -1
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val r = input.read(buf)
                        if (r < 0) break
                        written += r
                        if (written > asset.size) throw UserMessage("The download was larger than expected. Please try again.")
                        out.write(buf, 0, r)
                        digest.update(buf, 0, r)
                        val pct = (written * 100 / asset.size).toInt()
                        if (pct != lastShown) { lastShown = pct; _state.update { it.copy(progress = pct / 100f) } }
                    }
                }
            }
            if (written != asset.size) throw UserMessage("The download was incomplete. Please try again.")
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (asset.sha256 != null && !sha.equals(asset.sha256, ignoreCase = true)) {
                throw UserMessage("The download is damaged (checksum does not match). Please try again.")
            }
            verifyPackage(file)
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        } finally {
            c.disconnect()
        }
    }

    /** Same app, newer version, same signing key – otherwise Android would refuse it anyway. */
    private fun verifyPackage(file: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val apk = pm.getPackageArchiveInfo(file.path, flags) ?: throw UserMessage("The downloaded file is not a valid app.")
        if (apk.packageName != context.packageName) throw UserMessage("The download is not for this AKAsend app.")
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (apk.longVersionCode <= installed.longVersionCode) throw UserMessage("The download is not newer than the installed version.")
        val newSigners = signers(apk)
        val oldSigners = signers(installed)
        if (newSigners != null && oldSigners != null && newSigners != oldSigners) {
            throw UserMessage("The download is signed with a different key, so Android can't install it over this app.")
        }
    }

    private fun signers(p: PackageInfo): Set<String>? {
        val info = p.signingInfo ?: return null
        val sigs = if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        if (sigs.isNullOrEmpty()) return null
        val sha = MessageDigest.getInstance("SHA-256")
        // With key rotation the history holds old and new certificates; the newest is last.
        val list = if (info.hasMultipleSigners()) sigs.toList() else listOf(sigs.last())
        return list.map { s -> sha.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    companion object {
        private const val START_DELAY_MS = 1500L
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MAX_APK_BYTES = 300L * 1024 * 1024

        /** Android build of this phone, for problem reports. */
        val deviceDescription: String get() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    }
}
