package com.akasend.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    @Test fun stripsPathTraversal() {
        assertEquals("passwd", FileNames.sanitize("../../etc/passwd"))
        assertEquals("evil.txt", FileNames.sanitize("..\\..\\windows\\evil.txt"))
        assertEquals("x", FileNames.sanitize("/abs/path/x"))
    }

    @Test fun neverReturnsDotNames() {
        listOf("", ".", "..", "...", "   ", "/", "\\", "..\\").forEach {
            val s = FileNames.sanitize(it)
            assertEquals("file", s)
        }
        assertFalse(FileNames.sanitize(".bashrc").startsWith("."))
    }

    @Test fun removesControlAndBidiCharacters() {
        assertEquals("abc.txt", FileNames.sanitize("a\u0000b\nc.txt"))
        assertEquals("invoicefdp.exe", FileNames.sanitize("invoice‮fdp.exe"))
    }

    @Test fun replacesReservedCharacters() {
        assertEquals("a_b_c_.txt", FileNames.sanitize("a<b>c?.txt"))
    }

    @Test fun keepsUnicodeAndUnknownExtensions() {
        assertEquals("фото 2024.weirdext", FileNames.sanitize("фото 2024.weirdext"))
        assertEquals("app-release.apk", FileNames.sanitize("app-release.apk"))
    }

    @Test fun boundsLengthKeepingExtension() {
        val s = FileNames.sanitize("😀".repeat(100) + ".mp4")
        assertTrue(s.toByteArray().size <= FileNames.MAX_BYTES)
        assertTrue(s.endsWith(".mp4"))
        assertTrue(s.removeSuffix(".mp4").replace("\uD83D\uDE00", "").isEmpty()) // no split surrogate pairs
    }

    @Test fun resolvesDuplicatesWithoutOverwriting() {
        val existing = mutableSetOf("photo.jpg", "photo (1).jpg", "noext")
        assertEquals("photo (2).jpg", FileNames.unique("photo.jpg") { it in existing })
        assertEquals("noext (1)", FileNames.unique("noext") { it in existing })
        assertEquals("new.jpg", FileNames.unique("new.jpg") { it in existing })
    }
}
