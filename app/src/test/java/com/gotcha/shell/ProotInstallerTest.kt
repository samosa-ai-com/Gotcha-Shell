package com.gotcha.shell

import com.gotcha.shell.runtime.Download
import com.gotcha.shell.runtime.Proot
import com.gotcha.shell.runtime.ProotInstaller
import com.gotcha.shell.runtime.RuntimeBundle
import com.gotcha.shell.runtime.RuntimeSource
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class ProotInstallerTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var server: TestHttpServer
    private var body = ByteArray(0)

    /** Everything a real bundle carries: PRoot needs talloc and shmem at spawn. */
    private val allRequired = Proot.REQUIRED.toTypedArray()

    private fun bodySha(): String = Download.sha256(File(folder.newFolder(), "probe").apply { writeBytes(body) })

    @Before fun start() {
        server = TestHttpServer { request ->
            when (request.path) {
                "/bundle.tar.gz" -> TestHttpServer.Response(body = body)
                else -> TestHttpServer.Response(status = 404)
            }
        }
    }

    @After fun stop() = server.close()

    private fun url(path: String) = "${server.url}$path"

    /** A bundle like the published one: flat files plus a licences directory. */
    private fun bundle(vararg names: String): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(GZIPOutputStream(out)).use { tar ->
            names.forEach { name ->
                val bytes = "contents of $name".toByteArray()
                tar.putArchiveEntry(TarArchiveEntry("./$name").apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    /** An archive whose single entry is a symlink named [name]. */
    private fun symlink(name: String, target: String): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(GZIPOutputStream(out)).use { tar ->
            tar.putArchiveEntry(
                TarArchiveEntry(name, TarConstants.LF_SYMLINK).apply {
                    linkName = target
                    size = 0
                },
            )
            tar.closeArchiveEntry()
        }
        return out.toByteArray()
    }

    private fun installer(files: File, sha: String? = null): ProotInstaller {
        val archive = File(folder.newFolder(), "b.tar.gz").apply { writeBytes(body) }
        val digest = sha ?: Download.sha256(archive)
        return ProotInstaller(
            Proot(files),
            folder.newFolder(),
            RuntimeSource.pinned(VERSION, url("/bundle.tar.gz"), digest),
            // The test bundle is not the published one, so the test says what
            // it expects instead of the constant compiled into the APK.
            pinnedVersion = VERSION,
            pinnedSha256 = digest,
        )
    }

    @Test fun `installs and marks ready`() {
        body = bundle("proot", "loader", "libtalloc.so", "libandroid-shmem.so", "licenses/proot-GPL-2.0.txt")
        val files = folder.newFolder()
        val phases = mutableListOf<String>()
        installer(files).install { phase, _, _ -> if (phases.lastOrNull() != phase) phases.add(phase) }

        val proot = Proot(files)
        assertTrue(proot.isReady)
        assertEquals(VERSION, proot.version)
        assertTrue(proot.binary.canExecute())
        assertTrue(proot.loader.canExecute())
        assertTrue(File(proot.libDir, "libtalloc.so").isFile)
        assertTrue(File(proot.dir, "licenses/proot-GPL-2.0.txt").isFile)
        assertFalse(proot.staging.exists())
        assertEquals(listOf("verify-runtime", "install-runtime"), phases.filter { it != "download-runtime" })
        assertTrue("download-runtime" in phases)
    }

    @Test fun `refuses a bundle whose checksum does not match`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        val error = runCatching { installer(files, "0".repeat(64)).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("checksum mismatch"))
        assertFalse(Proot(files).isReady)
        assertFalse(Proot(files).staging.exists())
    }

    @Test fun `refuses a bundle without the loader`() {
        body = bundle("proot")
        val files = folder.newFolder()
        val error = runCatching { installer(files).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("no loader"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `refuses an entry that climbs out of the staging directory`() {
        body = bundle("proot", "loader", "../escaped")
        val files = folder.newFolder()
        val error = runCatching { installer(files).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Bad entry"))
        assertFalse(Proot(files).isReady)
        assertFalse(File(files.parentFile, "escaped").exists())
    }

    @Test fun `refuses an absolute entry`() {
        body = bundle("proot", "loader", "/data/local/tmp/escaped")
        val files = folder.newFolder()
        val error = runCatching { installer(files).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Bad entry"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `refuses a symlink`() {
        body = symlink("proot", "/system/bin/sh")
        val files = folder.newFolder()
        val error = runCatching { installer(files).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Bad entry"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `reports a server error instead of installing`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        val installer = ProotInstaller(
            Proot(files),
            folder.newFolder(),
            RuntimeSource.pinned(VERSION, url("/missing"), bodySha()),
            pinnedVersion = VERSION,
            pinnedSha256 = bodySha(),
        )
        val error = runCatching { installer.install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("HTTP 404"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `a second install does nothing`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        installer(files).install { _, _, _ -> }
        val stamp = Proot(files).binary.lastModified()
        installer(files, "0".repeat(64)).install { _, _, _ -> } // a wrong pin is never reached
        assertEquals(stamp, Proot(files).binary.lastModified())
    }

    @Test fun `refuses a plaintext backend answer`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        val source = object : RuntimeSource {
            override fun resolve() = RuntimeBundle(VERSION, "http://example.com/bundle.tar.gz", "0".repeat(64))
        }
        val error = runCatching { ProotInstaller(Proot(files), folder.newFolder(), source).install { _, _, _ -> } }
            .exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertFalse(Proot(files).isReady)
    }

    // The compiled-in pin is the authority for what runs. A backend or a
    // pushed URL may say anything; these are the cases that must be refused
    // before a single byte is fetched.

    @Test fun `refuses a bundle whose checksum is not the compiled pin`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        val installer = ProotInstaller(
            Proot(files),
            folder.newFolder(),
            RuntimeSource.pinned(VERSION, url("/bundle.tar.gz"), bodySha()),
            pinnedVersion = VERSION,
            pinnedSha256 = "b".repeat(64),
        )
        val error = runCatching { installer.install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("not the one this build installs"))
        // ShellService turns IllegalStateException into an error message; any
        // other type escapes the Binder thread uncaught.
        assertTrue("got ${error::class.simpleName}", error is IllegalStateException)
        assertFalse(Proot(files).isReady)
    }

    @Test fun `refuses a bundle whose version is not the compiled pin`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        val installer = ProotInstaller(
            Proot(files),
            folder.newFolder(),
            RuntimeSource.pinned("9.9.9-9", url("/bundle.tar.gz"), bodySha()),
            pinnedVersion = VERSION,
            pinnedSha256 = bodySha(),
        )
        val error = runCatching { installer.install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("not 5.1.107.91-1"))
        assertTrue("got ${error::class.simpleName}", error is IllegalStateException)
        assertFalse(Proot(files).isReady)
    }

    @Test fun `replaces a runtime installed under an older pin`() {
        body = bundle(*allRequired)
        val files = folder.newFolder()
        // As if an earlier build installed a different version.
        File(files, "proot-version").writeText("0.0.0-old")
        File(files, "proot").apply { parentFile?.mkdirs() }.writeText("old")
        installer(files).install { _, _, _ -> }
        assertEquals(VERSION, Proot(files).version)
    }

    @Test fun `refuses a bundle missing a library PRoot needs at spawn`() {
        // A truncated bundle would otherwise install "ready" and fail later.
        body = bundle("proot", "loader")
        val files = folder.newFolder()
        val error = runCatching { installer(files).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("libtalloc.so"))
        assertFalse(Proot(files).isReady)
    }

    private companion object {
        const val VERSION = "5.1.107.91-1"
    }
}
