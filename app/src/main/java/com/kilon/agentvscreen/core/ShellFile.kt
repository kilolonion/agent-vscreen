package com.kilon.agentvscreen.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/**
 * Writes the helpers' records in `/data/local/tmp`. That folder is the shell's: whatever runs as the shell can put a link
 * where a file is expected, and a root helper that wrote or changed owners by name would do it to the link's target. So the
 * text goes into a new file of its own, which then takes the old one's place, link or not.
 */
internal object ShellFile {
    /** A reader never sees half of [text]. Everyone may read it: the helpers of two Android users look at each other's. */
    fun write(file: File, text: String, asRoot: Boolean = android.os.Process.myUid() == 0) {
        val to = file.absoluteFile.toPath()
        val tmp = Files.createTempFile(to.parent, file.name, ".tmp")
        try {
            Files.write(tmp, text.toByteArray(), NOFOLLOW_LINKS, StandardOpenOption.WRITE)
            Files.getFileAttributeView(tmp, PosixFileAttributeView::class.java, NOFOLLOW_LINKS).setPermissions(PosixFilePermissions.fromString("rw-r--r--"))
            // Written by root it must stay the shell's, or a later Shizuku helper could not replace it.
            if (asRoot) android.system.Os.lchown(tmp.toString(), 2000, 2000)
            Files.move(tmp, to, StandardCopyOption.ATOMIC_MOVE)
        } finally { Files.deleteIfExists(tmp) }
    }
}
