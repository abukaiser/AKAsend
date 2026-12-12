package com.akasend.app.update

/** App and developer details shown in Settings → Help & about. Change them here. */
object AppInfo {
    const val DEVELOPER_NAME = "Abu Kaiser"
    const val DEVELOPER_EMAIL = "abukaiser@gmail.com"

    /**
     * Public repository that holds only the published APKs (no code). "Check for updates" reads
     * its latest release; the "Publish APK release" workflow publishes every version there.
     */
    const val RELEASES_REPO = "abukaiser/AKAsend-releases"
    const val RELEASES_URL = "https://github.com/$RELEASES_REPO/releases"

    /**
     * Attached to every release by the workflow and fetched as an ordinary release download.
     * Unlike api.github.com it has no 60-requests-per-hour limit (phones on mobile data share addresses).
     */
    const val LATEST_MANIFEST_URL = "$RELEASES_URL/latest/download/latest.json"
}
