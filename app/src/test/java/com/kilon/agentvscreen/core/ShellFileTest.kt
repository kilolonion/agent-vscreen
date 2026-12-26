package com.kilon.agentvscreen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** Records in a folder others can write to: root must not write through what they put there. */
class ShellFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aLinkInTheFilesPlaceIsReplacedAndItsTargetLeftAlone() {
        val target = tmp.newFile("target").apply { writeText("precious") }
        val before = Files.getPosixFilePermissions(target.toPath())
        val record = java.io.File(tmp.root, "record")
        Files.createSymbolicLink(record.toPath(), target.toPath())

        ShellFile.write(record, "1234\n", asRoot = false)

        assertEquals("precious", target.readText())
        assertEquals(before, Files.getPosixFilePermissions(target.toPath()))
        assertFalse(Files.isSymbolicLink(record.toPath()))
        assertEquals("1234\n", record.readText())
    }

    @Test fun everyHelperCanReadItAndNothingElseStays() {
        val record = java.io.File(tmp.root, "record").apply { writeText("a much longer text than the next one") }
        ShellFile.write(record, "x", asRoot = false)
        assertEquals("x", record.readText())
        assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(record.toPath())))
        assertEquals(listOf("record"), tmp.root.list()!!.toList())
        assertTrue(runCatching { ShellFile.write(java.io.File(tmp.root, "no/such/folder"), "x", asRoot = false) }.isFailure)
    }
}
