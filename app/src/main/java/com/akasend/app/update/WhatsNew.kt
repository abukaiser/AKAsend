package com.akasend.app.update

/** What changed in each version, newest first. Shown after an update and in Settings → Updates. */
data class VersionNotes(val version: String, val items: List<String>)

val WHATS_NEW = listOf(
    VersionNotes(
        "1.1.4",
        listOf("Refreshed app icon: the AKAsend logo is larger and centred on a milk-white background, and the themed (monochrome) icon matches it."),
    ),
    VersionNotes(
        "1.1.3",
        listOf("New AKAsend logo on the app icon, the Home screen and About AKAsend."),
    ),
    VersionNotes(
        "1.1.2",
        listOf("The QR code on the Receive screen is now shown full size, so it is easy to scan."),
    ),
    VersionNotes(
        "1.1.1",
        listOf("Settings → Updates no longer has the “All versions on GitHub” link."),
    ),
    VersionNotes(
        "1.1.0",
        listOf(
            "New ⋮ menu at the top right: Settings, Check for updates, About AKAsend and About the developer.",
            "Settings are now grouped: Device name, Received files, Appearance, History & privacy, Updates, Help & about.",
            "In-app updates: AKAsend finds a new version, downloads it with a progress bar, checks it and opens Android's installer.",
            "Report a problem to the developer by e-mail from Settings → Help & about.",
        ),
    ),
    VersionNotes(
        "1.0.0",
        listOf(
            "Send files directly between two phones over Wi-Fi or Bluetooth, encrypted and checked with SHA-256.",
        ),
    ),
)

/** Notes for versions newer than [from] up to and including [current]. */
fun notesSince(from: String, current: String): List<VersionNotes> =
    WHATS_NEW.filter { compareVersions(it.version, current) <= 0 && compareVersions(it.version, from) > 0 }
