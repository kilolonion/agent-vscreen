package com.kilon.agentvscreen.host

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class RollingLogTailTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun readsNewestAcrossRotationInOriginalDateAndUtf8Order() {
        val rotated = temp.newFile("older")
        val current = temp.newFile("current")
        rotated.writeText("12-07 one\r\n12-07 二\r\n")
        current.writeText("12-08 三\n12-08 四")
        assertEquals(listOf("12-08 四", "12-08 三", "12-07 二"), RollingLogTail.newest(listOf(current, rotated), 3))
        assertEquals(listOf("12-08 四"), RollingLogTail.newest(listOf(current, rotated), 1))
    }

    @Test
    fun skipsAbsentFilesAndKeepsIntentionalEmptyLines() {
        val log = temp.newFile("log")
        log.writeText("first\n\nlast\n")
        assertEquals(listOf("last", "", "first"), RollingLogTail.newest(listOf(log, temp.root.resolve("no.txt")), 30))
        assertEquals(emptyList<String>(), RollingLogTail.newest(listOf(log), 0))
    }

    @Test
    fun byteBudgetIsSharedAndOmitsTruncatedOldestLine() {
        val current = temp.newFile("small")
        val older = temp.newFile("sparse")
        current.writeText("top\n")
        RandomAccessFile(older, "rw").use {
            it.seek(2L * 1024 * 1024)
            it.write("partial line\n中\n".toByteArray())
        }
        // The whole current file has consumed four bytes. The remaining six bytes include newline and part of an
        // old line; they do not include its beginning, nor should they decode the 2 MiB untouched prefix.
        assertEquals(listOf("top", "中"), RollingLogTail.newest(listOf(current, older), 30, byteLimit = 10))
        assertEquals(listOf("top"), RollingLogTail.newest(listOf(current, older), 30, byteLimit = 4))
    }

    @Test
    fun stitchesSplitMultibyteLineAcrossBlocksWithoutTruncating() {
        val text = "長".repeat(5000)
        val f = temp.newFile()
        f.writeText("older\n$text\n")
        assertEquals(listOf(text, "older"), RollingLogTail.newest(listOf(f), 2))
    }
}
