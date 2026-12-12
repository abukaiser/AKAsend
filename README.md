# AKAsend

AKAsend sends files directly between two Android phones, either over **the same Wi-Fi network** (no internet needed) or over **Bluetooth Classic** (works with Wi-Fi and mobile data turned off). Transfers are peer-to-peer and offline: there are no accounts, analytics, ads, cloud storage or relay servers. The only internet use is the optional update check against GitHub (⋮ → Settings → Updates).

* The sender picks files (or shares them to AKAsend from any app), chooses Wi-Fi or Bluetooth, and scans the receiver's one-time QR code.
* The receiver sees the sender's name, the file names, the file count and the known total size, then taps **Accept** or **Decline**.
* Every file is streamed in bounded chunks, hashed with SHA-256 on both sides, verified, and only then saved. The sender reports a file as sent only after the receiver confirms that it was verified and saved.

> **Debug builds are test builds.** They're installed as **AKAsend Test** (`com.akasend.app.debug`) and signed with a shared test key, which is committed in `app/debug.keystore`. Release builds (`com.akasend.app`) are signed with your own key through GitHub Actions secrets. The two builds can be installed side by side.

---

## Install the test APK on both phones

1. Open the repository's **Actions** tab → **Android CI** → the latest successful run.
2. Under **Artifacts**, download **AKAsend-debug**. It's a zip that contains `AKAsend-debug.apk` and `AKAsend-debug.apk.sha256`. Downloading artifacts requires being signed in to GitHub.
3. Unzip it. Optionally, check the APK with `sha256sum -c AKAsend-debug.apk.sha256`.
4. Copy `AKAsend-debug.apk` to each phone, using USB, a cable to a computer, or a download on the phone. Open the file and allow **Install unknown apps** for the app you used to open it when Android asks.
5. Install the **same APK on both phones**. The phones need Android 10 or newer.

With `adb`, you can install it on both connected phones in one go: `adb devices` and then `adb -s <serial> install -r AKAsend-debug.apk` for each phone.

## Send your first file

### Over Wi-Fi (fastest)
1. Connect both phones to the same Wi-Fi network. Internet access isn't needed. If there's no shared Wi-Fi, turn on the **hotspot** on one phone and connect the other phone to it.
2. **Receiving phone:** AKAsend → **Receive** → **Same Wi-Fi** → **Show my receive code**.
3. **Sending phone:** AKAsend → **Send** → **Choose files** → **Same Wi-Fi** → **Scan receiver's code**. Allow camera access when asked.
4. The receiving phone shows the request. Check the names and sizes, then tap **Accept**.
5. When the transfer finishes, the receiving phone shows **Open** and **Share** for each file.

### Over Bluetooth (no Wi-Fi or mobile data)
1. Pair the phones once in **Android Settings → Connected devices → Pair new device**.
2. **Receiving phone:** AKAsend → **Receive** → **Bluetooth** → allow *Nearby devices* if asked → **Show my receive code**.
3. **Sending phone:** AKAsend → **Send** → choose files → **Bluetooth** → select the paired phone → **Scan receiver's code**.
4. Accept on the receiving phone.

Both phones show the same 8-character **receiver code** (for example `7F3A 91C2`). The sender shows it after it verifies the receiver. You can compare the two codes as an extra visual check.

---

## Security model

| Property | How it's achieved |
|---|---|
| **The sender talks to the intended receiver** | The QR code contains the SHA-256 fingerprint of the receiver's TLS certificate. The sender's `PinnedTrustManager` checks it **inside the TLS 1.3 handshake**, before any file metadata or content is sent. A different certificate aborts the handshake. There's no fallback and no trust-on-first-use. TLS's CertificateVerify proves that the receiver holds the private key. |
| **Only someone who saw the QR code can send** | Each receive session issues a fresh 192-bit invitation token from `SecureRandom`. It expires after 3 minutes, after which a new code is shown. The sender presents the token inside the verified TLS session. The receiver checks it and consumes it atomically, so the token is single-use. Expired, reused and unknown tokens are rejected. Each failure is delayed by 1 s, and after 5 failures receive mode closes. |
| **The receiving user approves every batch** | File names, count and the known total size are shown before any payload is accepted. Any data frame that arrives before **Accept** is a protocol violation and closes the connection; nothing is written. Declining, cancelling or a 90-second timeout closes the session. |
| **Confidentiality and integrity in transit** | TLS 1.3 only, on both transports. Bluetooth additionally uses *secure* (authenticated and encrypted) RFCOMM. |
| **Files are intact** | Each file is hashed with SHA-256 while it streams, using 64-bit byte counts. The receiver checks the exact byte count (and the declared size, if one was given) and the digest, sent over TLS, before it finalizes the file. Corrupted or incomplete files are deleted. |
| **Safe storage** | Incoming bytes go to private, no-backup staging storage. File names are sanitized: path components, control characters and bidi-override characters are stripped, hidden or `..` names are impossible, and length is bounded. Existing files are never overwritten (`name (1).ext`). Free space is checked before accepting and every 8 MB while receiving files of unknown size. |
| **Untrusted input** | The wire protocol is versioned. Frame sizes, strings, file count (≤ 1000), file size (≤ 1 TiB) and batch size (≤ 4 TiB) are all validated before anything is allocated. Sender-supplied names and MIME types are treated as untrusted. The saved MIME type is derived from the sanitized extension. |
| **No silent execution** | APKs and other executables are saved as ordinary files. AKAsend never opens or installs anything by itself, and it doesn't request `REQUEST_INSTALL_PACKAGES`. Open and Share happen only when you tap them, through the system chooser. |
| **No secrets in logs or history** | Tokens, QR payloads, keys and IP addresses are never logged or stored. History holds only names, sizes, status, transport and time. App data is excluded from cloud backup and device transfer. |

**In short:** scanning the code verifies that you're talking to the intended receiver. The invitation proves that the sender had access to the QR code. The receiver still approves each batch.

### TLS implementation, and why it works on Android 10

* **Provider:** the Android platform's own TLS stack, **Conscrypt**, which is backed by BoringSSL. It's used through the standard `javax.net.ssl` APIs: `SSLSocket` for Wi-Fi and `SSLEngine` for Bluetooth (`transport/SslEngineStreams.kt`). There are no third-party crypto libraries.
* **Version:** TLS 1.3 only (`Tls.kt`). If TLS 1.3 isn't available, the connection is refused; it never downgrades. Conscrypt has enabled TLS 1.3 by default since **Android 10 (API 29)**, which is AKAsend's minimum SDK.
* **SSLEngine over RFCOMM:** `SslEngineStreams` drives the handshake. It handles post-handshake messages (TLS 1.3 tickets and KeyUpdate), sends `close_notify` on close with a bounded wait, treats EOF without `close_notify` as an error, and aborts by closing the socket, which unblocks reads and writes. The same class is tested on the JVM over real sockets.
* **Receiver identity:** an EC P-256 key generated in **Android Keystore**. It can't be exported, and it's hardware-backed where the device supports it. Keystore generates the self-signed certificate. On first use, an in-memory TLS 1.3 handshake (`TlsSelfTest`) confirms that Conscrypt can sign with the Keystore key. If a device fails that self-test, AKAsend falls back to a software EC key. That key's PKCS#8 bytes are encrypted with an AES-256-GCM key that lives in Android Keystore and are stored in no-backup storage. Because every QR code carries the current fingerprint, an identity change never breaks pairing.

### Permissions

| Permission | Why | When it's requested |
|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Local TCP sockets on the Wi-Fi network; finding the Wi-Fi interface. Transfers never use the internet. The only internet request is the update check (`latest.json` and the APK from github.com), which can be turned off. | Install time |
| `REQUEST_INSTALL_PACKAGES` | In-app update: opening Android's installer for a downloaded, verified AKAsend APK. Android asks you once to allow *Install unknown apps* for AKAsend. Remove it with the update feature if the app is ever published on Google Play. | When you tap **Install** the first time |
| `BLUETOOTH_CONNECT` (Android 12+) / `BLUETOOTH` (≤ 11) | Listing paired phones and opening RFCOMM sockets | When you choose Bluetooth |
| `CAMERA` | Scanning the QR code | When you tap **Scan receiver's code** |
| `POST_NOTIFICATIONS` | Progress, the Cancel action, and alerts for incoming requests | When you start a transfer |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK` | Keeping a transfer running with the screen locked | Install time |

AKAsend doesn't request any storage, location, `BLUETOOTH_SCAN` or `BLUETOOTH_ADVERTISE` permissions. File access uses the Storage Access Framework (the system file picker, the folder picker and content URIs). Wi-Fi and Bluetooth permissions are independent of each other: the Wi-Fi flow works with Bluetooth off and its permission denied.

---

## Toolchain (exact versions)

| Component | Version | Why |
|---|---|---|
| JDK (to run Gradle) | **21** (Temurin in CI) | LTS release, supported by AGP 8.13 and Gradle 8.14. Bytecode targets Java 17. |
| Gradle (wrapper) | **8.14.3** | Supported by AGP 8.13 |
| Android Gradle Plugin | **8.13.2** | Latest stable 8.x. Supports compile SDK 36 and the classic Kotlin plugin setup without the AGP 9 migration. |
| Kotlin | **2.2.0** (+ Compose compiler plugin and serialization plugin 2.2.0) | Stable, compatible with AGP 8.13 |
| compileSdk / targetSdk | **36** (Android 16) | Current stable platform. See the note on Android 17 below. |
| minSdk | **29** (Android 10) | As required. Conscrypt has TLS 1.3 on by default from this level. |
| Compose BOM | 2025.07.00 (Material 3) | Stable and compatible with compileSdk 36 and Kotlin 2.2 |
| AndroidX | core-ktx 1.16.0, activity-compose 1.10.1, lifecycle 2.9.2 | |
| CameraX | 1.4.2 | Camera preview and frame analysis |
| ZXing core | 3.5.3 | Generating and decoding QR codes **on the device and offline**. No model download and no Play services. |
| kotlinx-coroutines / serialization | 1.10.2 / 1.9.0 | |

**Note on Android 17 (API 37):** apps that *target* API 37 must hold a new runtime permission for local-network access. AKAsend targets API 36, so this rule doesn't apply yet, and AKAsend works unchanged on Android 17 devices. When you raise `targetSdk` to 37, declare and request that permission in the Wi-Fi flow.

## Architecture

```
app/src/main/java/com/akasend/app
├── protocol/      Wire format (FrameCodec), limits, Sender/ReceiverSession state machines  ← pure Kotlin, unit tested
├── security/      Pinned trust manager, TLS config, invitations, QR payload, Keystore identity, TLS self-test
├── transport/     SecureChannel; Wi-Fi (TCP+SSLSocket), Bluetooth (RFCOMM+SSLEngine), SslEngineStreams
├── storage/       File-name sanitizer, private staging + verified commit, app storage / SAF folder export, source files
├── transfer/      TransferController (StateFlow, lives in Application), foreground service, history, settings, messages
├── update/        Check for updates (latest.json), download + verify + install, what's new, app/developer info
└── ui/            Jetpack Compose + Material 3 screens (Home with ⋮ menu, Send, Receive, transfer/results, History,
                   Settings categories, Updates, Help & about, About, About the developer, Scanner)
```

* The same `SenderSession` and `ReceiverSession` run over both transports. They only see a `SecureChannel` (an authenticated byte stream).
* Transfer states are explicit: `Starting`, `Ready`, `Connecting`, `Verifying`, `Incoming` (awaiting acceptance), `AwaitingAcceptance`, `Transferring`, `Saving`, and `Finished`, where `Finished` is one of completed, partial, declined, canceled or failed.
* `TransferController` is owned by the `Application`, so rotation and switching apps don't affect a running transfer. `TransferService` (foreground service, type `dataSync`) is started from the user's Send or Receive action. It shows progress with **Cancel**, holds a partial wake lock and a Wi-Fi lock only while a transfer is active, and stops when the transfer ends. If Android ends it, for example because the Android 15 data-sync time limit was reached, the transfer is canceled cleanly.
* If the OS kills the process mid-transfer, the next launch marks that history entry as **Interrupted** and deletes staged partial files. Interrupted transfers don't resume automatically (by design in v1). Use **Try again** or **Send again**.
* **Saving:** by default, files go to *AKAsend storage*, which is app-private. A file moves there from staging with an atomic rename, and you use **Open** or **Share** to work with it. In **⋮ → Settings → Received files** you can pick a folder instead, such as Downloads, with the system folder picker. Files are then exported through SAF after verification. If the export fails, the partial document is deleted, the file is saved to AKAsend storage, and the result says so.
* **Share menu:** `ACTION_SEND` and `ACTION_SEND_MULTIPLE` with any MIME type. Only `content://` URIs are accepted. Metadata is read right away. Before sending, each file is checked again to confirm it can still be read, and files whose URI grant has expired are flagged for you to remove.

See [`docs/PROTOCOL.md`](docs/PROTOCOL.md) for the wire protocol.

## Build locally

You need JDK 17 or newer (21 recommended) and an Android SDK with platform 36. Point `ANDROID_HOME` at the SDK, or create `local.properties` containing `sdk.dir=...`.

```bash
./gradlew lintDebug testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## CI

`.github/workflows/android.yml` runs `./gradlew lintDebug testDebugUnitTest assembleDebug` on pull requests, on pushes to `main` and `claude/**`, and when started manually. It runs with `contents: read` only and uploads the **AKAsend-debug** artifact, which contains the APK and its SHA-256 checksum.

## ⋮ menu and Settings

The ⋮ (three dots) button at the top right of Home opens **Settings**, **Check for updates**, **Report a problem**, **About AKAsend** and **About the developer** (modelled on AKAalumni). Settings is a list of categories, each with its own page:

| Category | Contents |
|---|---|
| Device name | The name the other phone sees |
| Received files | AKAsend storage or a folder you choose |
| Appearance | System, light or dark theme |
| History & privacy | Clear history; what stays on the phone |
| Updates | Check for updates, in-app update, *Check automatically*, version history, all versions on GitHub |
| Help & about | Report a problem (e-mail with version and device), About AKAsend, About the developer |

App and developer details are in `update/AppInfo.kt`; release notes in `update/WhatsNew.kt`.

## In-app updates

Like AKAalumni, AKAsend updates itself from the public repository **[abukaiser/AKAsend-releases](https://github.com/abukaiser/AKAsend-releases)** (APKs only, no code):

1. When the app opens (if *Check automatically* is on) or when you tap **Check for updates**, it downloads `releases/latest/download/latest.json` (an ordinary download, not the rate-limited GitHub API).
2. If a newer version has an APK for the app's own channel (`test` for *AKAsend Test*, `release` for signed *AKAsend*), it offers **Update now** / **Later** (popup on start) or **Update to version X** (Settings → Updates).
3. The APK is downloaded into the app's cache with a progress bar and checked: exact size, **SHA-256** from `latest.json`, same package name, higher versionCode and the **same signing key** as the installed app.
4. Android's installer opens; Android always asks *Update?* itself, and the first time asks you to allow AKAsend to install apps. After the update, AKAsend shows *AKAsend was updated* with what's new and deletes the downloaded file.

**Publishing a version:** raise `appVersionName` in `app/build.gradle.kts` (versionCode follows automatically: 1.1.0 → 10100), add notes to `update/WhatsNew.kt`, merge, then run **Actions → Publish APK release → Run workflow**. It runs lint and tests, builds the test APK (and the signed release APK if the signing secrets exist), verifies the signatures, writes `latest.json` with sizes and SHA-256, and publishes release `v<version>` in AKAsend-releases. It needs the repository secret **`RELEASES_TOKEN`**: a fine-grained GitHub token with *Contents: Read and write* on `abukaiser/AKAsend-releases` (the same token the other AKA apps use, once AKAsend-releases is added to its repository access). If AKAsend-releases is still empty, the workflow adds a README first. AKAsend-releases must stay **public**: phones download from it without a login.

## Publishing the test build

**Actions → Publish test build → Run workflow** builds and verifies the debug APK, then publishes it as a GitHub **pre-release** named `v<version>-test`, with the APK and its SHA-256 attached. Running it again for the same version replaces the files. Only the publish job has write access.

## Signed release builds

`.github/workflows/release.yml` runs when you push a tag such as `v1.0.0` (the tag must match `appVersionName` in `app/build.gradle.kts`), or when you start it manually from the Actions tab with a tag as input.

1. Create your release key **once**, keep it safe, and back it up. Every future update must be signed with this same key.
   ```bash
   keytool -genkeypair -v -keystore akasend-release.jks -alias akasend \
     -keyalg RSA -keysize 4096 -validity 10000 -storetype PKCS12
   base64 -w0 akasend-release.jks > akasend-release.jks.b64     # macOS: base64 -i akasend-release.jks
   ```
2. In the repository, open **Settings → Secrets and variables → Actions** and add these repository secrets:
   `AKASEND_KEYSTORE_BASE64` (the contents of the `.b64` file), `AKASEND_KEYSTORE_PASSWORD`, `AKASEND_KEY_ALIAS` (`akasend`) and `AKASEND_KEY_PASSWORD`. With a PKCS12 keystore, the key password is the same as the keystore password.
3. Push a tag: `git tag v1.0.0 && git push origin v1.0.0`.

The build job, which has read-only permissions, decodes the keystore into the runner's temp directory with `umask 077` and deletes it on exit. It runs lint and the unit tests, builds the minified release APK, verifies it with `apksigner` (and fails if the APK is signed with the test key), and computes its SHA-256. A separate publish job, the only job with `contents: write`, creates the GitHub Release with `AKAsend-vX.Y.Z.apk` and `.sha256` attached. No signing material is ever committed, printed or uploaded.

---

## Tests

`./gradlew testDebugUnitTest` runs the JVM unit tests. They include real TLS 1.3 handshakes over loopback sockets for both the `SSLSocket` (Wi-Fi) path and the `SSLEngine` (Bluetooth) path:

* **Peer verification:** a mismatched fingerprint is rejected on both paths before any data is sent; only TLS 1.3 is negotiated; the TLS self-test detects a key that doesn't match its certificate.
* **Invitations:** at least 128 bits of entropy; single use; reuse, expiry, replacement and revocation are rejected; lockout after 5 failures; concurrent consumption succeeds exactly once.
* **QR parsing:** strict format; host names, bad ports, wrong lengths, non-canonical base64 and other versions are rejected; secrets are redacted from `toString`.
* **Frames:** unknown types; oversize lengths are rejected before allocating; truncation, trailing bytes, invalid UTF-8, bad counts, sizes and statuses; round trips.
* **Sessions, end to end over TLS:** multiple files including a 5 MB random file, a file of unknown size, an empty file, an APK and duplicate names, all byte-exact by SHA-256; decline; approval timeout; insufficient space; invalid, reused and expired invitations and rate limiting; a payload before acceptance (nothing written); an offer before HELLO; garbage bytes; a corrupted digest; a wrong byte count; more data than declared; a dropped connection mid-file (staging cleaned up); cancellation by either side mid-transfer; a source that grows while sending; an unreadable source (skipped); and a check that "sent" is never reported before the receiver confirms.
* **Storage:** space checks, running out of space with unknown sizes, never overwriting, staying inside the destination directory, and file-name sanitization.
* **State:** speed and ETA only once there's enough data, outcome wording, history interruption after process death, and no secrets in history.

### Two-phone checklist

These checks need real devices and weren't run in CI. For each successful transfer, compare checksums: compute the original file's SHA-256 on the sender, then use **Share → Save to Files** on the receiver (or `adb shell sha256sum`) and compare.

| # | Scenario | Expected |
|---|---|---|
| 1 | Wi-Fi network **without internet**: send 3 files (a photo, a PDF, `file.xyz`) | All three show *Saved and verified*; checksums match |
| 2 | Wi-Fi: a large video (≥ 1 GB); lock both screens during the transfer | Notification progress continues; transfer completes |
| 3 | Bluetooth with **Wi-Fi and mobile data off**: send 2 small files | Completes; checksums match |
| 4 | Receiver taps **Decline** | The sender shows *Declined*; nothing saved |
| 5 | Cancel on the sender mid-transfer, then repeat with Cancel on the receiver | Both phones show *Canceled*; no partial file appears |
| 6 | Deny camera, then Nearby devices, then notifications | Clear message with *Open app settings*; Wi-Fi still works with Bluetooth denied |
| 7 | Turn Wi-Fi off on the receiver mid-transfer, or walk out of Bluetooth range | *Connection lost*; **Try again** offered on the sender |
| 8 | Scan an old (used or expired) code | *Code already used* or *Code expired* |
| 9 | Share 2 files from Gallery or Files to AKAsend | Send screen opens with both files |
| 10 | Settings → choose a Downloads folder, then receive | Files appear in Downloads; Open and Share work |
| 11 | Send an `.apk` | Saved as a file with the "app files" notice; not installed |
| 12 | Rotate either phone during a transfer | Transfer continues |

## Limitations (v1)

* Wi-Fi uses IPv4 on the local network. Guest, hotel and corporate networks often block phone-to-phone traffic (*AP/client isolation*); if that happens, use a phone hotspot or Bluetooth.
* Bluetooth only connects to **already paired** phones. AKAsend doesn't scan for devices or make the phone discoverable. Bluetooth Classic is much slower than Wi-Fi.
* One sender and one batch per receive session. Receive mode closes after 10 minutes.
* Interrupted transfers don't resume automatically; failed files can be sent again.
* No Wi-Fi Direct and no automatic discovery. The QR code is the connection method.

## Branding

The launcher icon and the Home-screen logo are generated from `branding/akasend_logo_source.jpg` by `branding/make_icons.py`. The script removes the white background, fits the logo inside the adaptive-icon safe zone, and writes the foreground and themed (monochrome) layers for every density. To change the logo, replace the source image and run `python3 branding/make_icons.py branding/akasend_logo_source.jpg app/src/main/res`.
