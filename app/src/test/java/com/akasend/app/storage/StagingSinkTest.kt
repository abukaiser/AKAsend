package com.akasend.app.storage

import com.akasend.app.protocol.OfferedFile
import com.akasend.app.protocol.StorageFullException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StagingSinkTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sink(space: () -> Long, copies: Boolean = false): Pair<StagingSink, File> {
        val dest = tmp.newFolder("dest")
        val s = StagingSink(tmp.newFolder("staging"), space, DirectoryCommitter(dest, "t") { it.path }, copies, { "x/y" }, reserveBytes = 1000)
        return s to dest
    }

    @Test fun spaceCheckUsesKnownTotalPlusReserve() {
        val (s, _) = sink({ 10_000 })
        assertTrue(s.hasSpaceFor(listOf(OfferedFile("a", 4000, ""), OfferedFile("b", 5000, ""))))
        assertFalse(s.hasSpaceFor(listOf(OfferedFile("a", 4000, ""), OfferedFile("b", 5001, ""))))
        assertTrue(s.hasSpaceFor(listOf(OfferedFile("a", -1, ""))))
    }

    @Test fun exportCopiesNeedOnlyLargestFileInStaging() {
        val (s, _) = sink({ 10_000 }, copies = true)
        assertTrue(s.hasSpaceFor(listOf(OfferedFile("a", 8000, ""), OfferedFile("b", 8000, ""))))
    }

    @Test fun unknownSizeStopsWhenSpaceRunsLow() {
        var free = 100L * 1024 * 1024
        val (s, _) = sink({ free })
        val f = s.begin(0, OfferedFile("big", -1, ""))
        val chunk = ByteArray(1024 * 1024)
        try {
            repeat(200) { f.write(chunk, 0, chunk.size); free -= chunk.size }
            fail("expected StorageFullException")
        } catch (_: StorageFullException) {
        }
        f.discard()
        assertTrue(tmp.root.resolve("staging").listFiles()!!.isEmpty())
    }

    @Test fun commitNeverOverwrites() {
        val (s, dest) = sink({ Long.MAX_VALUE / 2 })
        File(dest, "same.txt").writeText("original")
        val f = s.begin(0, OfferedFile("same.txt", 3, ""))
        f.write("new".toByteArray(), 0, 3)
        val loc = f.commit()
        assertEquals("same (1).txt", loc.displayName)
        assertEquals("original", File(dest, "same.txt").readText())
        assertEquals("new", File(dest, "same (1).txt").readText())
    }

    @Test fun traversalNamesStayInsideDestination() {
        val (s, dest) = sink({ Long.MAX_VALUE / 2 })
        val f = s.begin(0, OfferedFile("../../../outside.txt", 1, ""))
        f.write(byteArrayOf(1), 0, 1)
        val loc = f.commit()
        assertEquals("outside.txt", loc.displayName)
        assertTrue(File(dest, "outside.txt").exists())
        assertFalse(File(tmp.root, "outside.txt").exists())
    }
}
