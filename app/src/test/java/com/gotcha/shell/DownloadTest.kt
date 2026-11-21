package com.gotcha.shell

import com.gotcha.shell.runtime.Download
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var server: TestHttpServer

    @Before fun start() {
        server = TestHttpServer {
            TestHttpServer.Response(body = ByteArray(4096) { 'x'.code.toByte() })
        }
    }

    @After fun stop() = server.close()

    @Test fun `sha256 matches the known vector`() {
        val file = File(folder.root, "abc").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Download.sha256(file))
    }

    @Test fun `refuses a plaintext url before connecting`() {
        val out = File(folder.root, "out")
        val error = runCatching {
            Download.fetch("http://example.com/b", out, "download", Download.Progress { _, _, _ -> })
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("Refusing to download over http"))
        assertTrue(!out.exists())
    }

    @Test fun `refuses a body larger than the limit`() {
        val out = File(folder.root, "big")
        val error = runCatching {
            Download.fetch("${server.url}/big", out, "download", { _, _, _ -> }, maxBytes = 1024)
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("larger than 1024"))
    }

    @Test fun `writes the whole body`() {
        val out = File(folder.root, "small")
        Download.fetch("${server.url}/big", out, "download", Download.Progress { _, _, _ -> })
        assertEquals(4096L, out.length())
    }
}
