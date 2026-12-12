package com.akasend.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManifestTest {
    private val manifest = """
        {"version":"1.2.0","assets":[
          {"name":"AKAsend-1.2.0-test.apk","size":100,"url":"https://github.com/x/releases/download/v1.2.0/AKAsend-1.2.0-test.apk","sha256":"ab","channel":"test"},
          {"name":"AKAsend-1.2.0.apk","size":90,"url":"https://github.com/x/releases/download/v1.2.0/AKAsend-1.2.0.apk","channel":"release"},
          {"name":"latest.json","size":1,"url":"https://github.com/x/latest.json"}
        ],"extra":true}
    """.trimIndent()

    @Test fun comparesVersionsNumerically() {
        assertTrue(compareVersions("1.0.10", "1.0.9") > 0)
        assertTrue(compareVersions("1.1", "1.0.9") > 0)
        assertEquals(0, compareVersions("v1.1.0", "1.1.0-test"))
        assertTrue(compareVersions("1.0.0-test", "1.1.0") < 0)
    }

    @Test fun picksTheAssetOfItsOwnChannel() {
        val test = parseManifest(manifest, "1.1.0-test", "test")
        assertTrue(test.hasUpdate)
        assertEquals("AKAsend-1.2.0-test.apk", test.apk?.name)
        assertEquals("1.1.0", test.current)
        val release = parseManifest(manifest, "1.1.0", "release")
        assertEquals("AKAsend-1.2.0.apk", release.apk?.name)
    }

    @Test fun noUpdateWhenSameOrOlder() {
        assertFalse(parseManifest(manifest, "1.2.0-test", "test").hasUpdate)
        assertFalse(parseManifest(manifest, "1.3.0", "release").hasUpdate)
    }

    @Test fun noUpdateWithoutAnApkForThisChannel() {
        val onlyTest = """{"version":"2.0.0","assets":[{"name":"AKAsend-2.0.0-test.apk","size":5,"url":"https://a/b.apk"}]}"""
        val info = parseManifest(onlyTest, "1.1.0", "release")
        assertNull(info.apk)
        assertFalse(info.hasUpdate)
        assertTrue(parseManifest(onlyTest, "1.1.0-test", "test").hasUpdate) // channel guessed from the name
    }

    @Test fun refusesPlainHttpDownloads() {
        val http = """{"version":"2.0.0","assets":[{"name":"a-test.apk","size":5,"url":"http://a/b.apk","channel":"test"}]}"""
        assertFalse(parseManifest(http, "1.0.0", "test").hasUpdate)
    }

    @Test fun whatsNewSinceAVersion() {
        assertEquals(listOf("1.1.0"), notesSince("1.0.0", "1.1.0-test").map { it.version })
        assertEquals(listOf("1.1.1", "1.1.0"), notesSince("1.0.0", "1.1.1").map { it.version })
    }
}
