package com.gotcha.shell

import com.gotcha.shell.runtime.Proot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProotTest {
    @get:Rule val folder = TemporaryFolder()

    private fun installed(filesDir: File) {
        File(filesDir, "proot").mkdirs()
        File(filesDir, "proot/proot").apply { writeText("x") }.setExecutable(true, true)
        File(filesDir, "proot/loader").writeText("x")
        File(filesDir, "proot-version").writeText("5.1.107.91-1\n")
    }

    @Test fun `absent until the marker is written`() {
        val proot = Proot(folder.root)
        assertFalse(proot.isReady)
        installed(folder.root)
        assertTrue(proot.isReady)
        assertEquals("5.1.107.91-1", proot.version)
    }

    @Test fun `a marker without an executable is not ready`() {
        File(folder.root, "proot-version").writeText("5.1.107.91-1")
        assertFalse(Proot(folder.root).isReady)
    }

    @Test fun `delete removes the runtime and the marker`() {
        installed(folder.root)
        val proot = Proot(folder.root)
        proot.delete()
        assertFalse(proot.isReady)
        assertFalse(File(folder.root, "proot").exists())
        assertFalse(File(folder.root, "proot-version").exists())
    }

    @Test fun `deleting the installed copy leaves a staged one alone`() {
        installed(folder.root)
        File(folder.root, "proot-staging").mkdirs()
        File(folder.root, "proot-staging/proot").writeText("x")
        val proot = Proot(folder.root)
        proot.deleteInstalled()
        assertFalse(proot.isReady)
        assertFalse(proot.dir.exists())
        assertTrue(File(folder.root, "proot-staging/proot").isFile)
    }

    @Test fun `a bundled debug copy wins and needs no marker`() {
        val native = folder.newFolder("native")
        File(native, "libproot.so").apply { writeText("x") }.setExecutable(true, true)
        File(native, "libprootloader.so").writeText("x")
        val proot = Proot(folder.newFolder("files"), native)
        assertTrue(proot.isReady)
        assertEquals("bundled-debug", proot.version)
        assertEquals(File(native, "libproot.so"), proot.binary)
        assertEquals(File(native, "libprootloader.so"), proot.loader)
        assertEquals(native, proot.libDir)
    }

    @Test fun `no bundled copy means the downloaded paths`() {
        val files = folder.newFolder("files2")
        val proot = Proot(files, folder.newFolder("empty"))
        assertEquals(File(files, "proot/proot"), proot.binary)
        assertEquals(File(files, "proot/loader"), proot.loader)
        assertFalse(proot.isReady)
    }
}
