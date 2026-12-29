package io.github.lemur9.lemurtv.player

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommentDiskTest {
    @get:Rule val temp = TemporaryFolder()
    private val rows = listOf(Line(1024, "你好🌙", 0, color = 0xff00ff00.toInt()))

    @Test fun persistsAcrossReopenWithoutExtendingExpiry() {
        val disk = CommentDisk(temp.root)
        disk.write("a", rows, 1000)
        assertEquals(rows, CommentDisk(temp.root).read("a", COMMENT_TTL))
        assertNull(disk.read("a", COMMENT_TTL + 1001))
        assertFalse(temp.root.resolve("a").exists())
    }

    @Test fun evictsLeastRecentlyUsedAndClears() {
        val size = 12 + 14 + 12
        val disk = CommentDisk(temp.root, size * 2L)
        disk.write("a", rows, 1000)
        disk.write("b", rows, 2000)
        assertEquals(rows, disk.read("a", 3000))
        disk.write("c", rows, 4000)
        assertNull(disk.read("b", 5000))
        assertEquals(rows, disk.read("a", 5000))
        assertEquals(rows, disk.read("c", 5000))
        assertTrue(disk.clear())
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun ignoresEmptyAndDamagedEntries() {
        val disk = CommentDisk(temp.root)
        disk.write("empty", emptyList())
        assertFalse(temp.root.resolve("empty").exists())
        temp.root.resolve("bad").writeText("broken")
        assertNull(disk.read("bad"))
        assertFalse(temp.root.resolve("bad").exists())
    }
}
