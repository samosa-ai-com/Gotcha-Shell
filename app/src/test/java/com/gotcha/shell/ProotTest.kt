package com.gotcha.shell

import com.gotcha.shell.runtime.Proot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ProotTest {
    @get:Rule val folder = TemporaryFolder()

    private fun nativeDir(): File {
        val native = folder.newFolder("native")
        File(native, "libproot.so").apply { writeText("x") }.setExecutable(true, true)
        File(native, "libprootloader.so").writeText("x")
        return native
    }

    @Test fun `ready when the bundled binary is executable`() {
        val native = nativeDir()
        val proot = Proot(folder.newFolder("files"), native)
        assertTrue(proot.isReady)
        assertEquals("5.1.107.91", proot.version)
        assertEquals(File(native, "libproot.so"), proot.binary)
        assertEquals(File(native, "libprootloader.so"), proot.loader)
        assertEquals(native, proot.libDir)
    }

    @Test fun `not ready when the bundled binary is not executable`() {
        val native = folder.newFolder("native")
        File(native, "libproot.so").writeText("x")
        assertFalse(Proot(folder.newFolder("files"), native).isReady)
    }

    @Test fun `not ready when the bundled binary is missing`() {
        assertFalse(Proot(folder.newFolder("files"), folder.newFolder("empty")).isReady)
    }

    @Test fun `removeDownloadedCopy removes the old download and nothing else`() {
        val files = folder.newFolder("files")
        File(files, "proot").mkdirs()
        File(files, "proot/proot").writeText("x")
        File(files, "proot-staging").mkdirs()
        File(files, "proot-staging/proot").writeText("x")
        File(files, "proot-version").writeText("5.1.107.91-1")
        // What an old download must never touch: the rootfs and other files.
        File(files, "rootfs").mkdirs()
        File(files, "rootfs/bin-sh").writeText("x")
        File(files, "other.txt").writeText("x")

        Proot(files, nativeDir()).removeDownloadedCopy()

        assertFalse(File(files, "proot").exists())
        assertFalse(File(files, "proot-staging").exists())
        assertFalse(File(files, "proot-version").exists())
        assertTrue(File(files, "rootfs/bin-sh").isFile)
        assertTrue(File(files, "other.txt").isFile)
    }

    @Test fun `removeDownloadedCopy does not follow a symlink into the rootfs`() {
        val files = folder.newFolder("files")
        val rootfs = File(files, "rootfs").apply { mkdirs() }
        File(rootfs, "sentinel").writeText("x")
        val prootDir = File(files, "proot").apply { mkdirs() }
        Files.createSymbolicLink(File(prootDir, "evil").toPath(), rootfs.toPath())

        Proot(files, nativeDir()).removeDownloadedCopy()

        assertFalse(File(files, "proot").exists())
        assertTrue(File(rootfs, "sentinel").isFile)
    }

    @Test fun `removeDownloadedCopy tolerates an absent download`() {
        val files = folder.newFolder("files")
        Proot(files, nativeDir()).removeDownloadedCopy()
        assertTrue(files.isDirectory)
    }
}
