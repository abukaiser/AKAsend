package com.akasend.app.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * latest.json, attached to every release in AKAsend-releases by the "Publish APK release" workflow:
 *
 * {"version":"1.1.0","assets":[{"name":"AKAsend-1.1.0-test.apk","size":123,"url":"https://…",
 *   "sha256":"…","channel":"test"}, …]}
 *
 * channel "test" = debug build (com.akasend.app.debug, shared test key), "release" = signed build
 * (com.akasend.app). Each installed app only takes the APK of its own channel, because Android
 * only installs an update with the same package name and signing key.
 */
@Serializable
data class UpdateManifest(val version: String, val assets: List<Asset> = emptyList()) {
    @Serializable
    data class Asset(
        val name: String,
        val size: Long,
        val url: String,
        val sha256: String? = null,
        val channel: String? = null,
    )
}

data class UpdateInfo(
    val latest: String,
    val current: String,
    val hasUpdate: Boolean,
    val pageUrl: String,
    val apk: UpdateManifest.Asset?,
)

private val json = Json { ignoreUnknownKeys = true }

/** "1.1.0-test" → "1.1.0". */
fun baseVersion(v: String): String = v.trim().removePrefix("v").removePrefix("V").substringBefore('-')

/** Negative if a < b, 0 if equal, positive if a > b ("1.0.10" > "1.0.9"). Suffixes like "-test" are ignored. */
fun compareVersions(a: String, b: String): Int {
    val pa = baseVersion(a).split('.').map { it.toIntOrNull() ?: 0 }
    val pb = baseVersion(b).split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val d = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
        if (d != 0) return d
    }
    return 0
}

fun channelOf(asset: UpdateManifest.Asset): String =
    asset.channel ?: if (asset.name.contains("-test", ignoreCase = true)) "test" else "release"

/**
 * Turns latest.json into what the app shows. [channel] is "test" for debug builds, "release" otherwise.
 * There is only an update when a newer version has an APK for this app's channel.
 */
fun parseManifest(text: String, currentVersion: String, channel: String): UpdateInfo {
    val m = json.decodeFromString(UpdateManifest.serializer(), text)
    require(m.version.isNotBlank()) { "latest.json has no version" }
    val latest = baseVersion(m.version)
    val apk = m.assets.firstOrNull {
        it.name.endsWith(".apk", ignoreCase = true) && channelOf(it) == channel &&
            it.url.startsWith("https://") && it.size > 0
    }
    return UpdateInfo(
        latest = latest,
        current = baseVersion(currentVersion),
        hasUpdate = apk != null && compareVersions(latest, currentVersion) > 0,
        pageUrl = "${AppInfo.RELEASES_URL}/tag/v$latest",
        apk = apk,
    )
}
