package com.gotcha.shell

import com.gotcha.shell.runtime.Download
import com.gotcha.shell.runtime.JsonStrings
import com.gotcha.shell.runtime.RuntimeBundle
import com.gotcha.shell.runtime.RuntimeSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket

class RuntimeSourceTest {

    private lateinit var server: TestHttpServer
    private var answer = ""
    private var status = 200
    private var lastPath = ""
    private var lastAuthorization: String? = null

    @Before fun start() {
        server = TestHttpServer { request ->
            lastPath = request.path
            lastAuthorization = request.headers["authorization"]
            TestHttpServer.Response(
                status = status,
                body = answer.toByteArray(),
                contentType = "application/json",
            )
        }
    }

    @After fun stop() = server.close()

    private fun baseUrl(path: String = "") = "${server.url}$path"

    private fun json(
        version: String = "5.1.107.91-1",
        url: String = "https://example.com/b.tar.gz",
        sha: String = SHA,
    ) = """{"version":"$version","url":"$url","sha256":"$sha"}"""

    @Test fun `asks the contract path and returns the bundle`() {
        answer = json()
        val bundle = RuntimeSource.backend(baseUrl()).resolve()
        assertEquals("/gotcha/shell/runtime/latest", lastPath)
        assertEquals("5.1.107.91-1", bundle.version)
        assertEquals("https://example.com/b.tar.gz", bundle.url)
        assertEquals(SHA, bundle.sha256)
    }

    @Test fun `a trailing slash on the base url does not double the path`() {
        answer = json()
        RuntimeSource.backend(baseUrl("/")).resolve()
        assertEquals("/gotcha/shell/runtime/latest", lastPath)
    }

    @Test fun `sends no credential by default`() {
        answer = json()
        RuntimeSource.backend(baseUrl()).resolve()
        assertEquals(null, lastAuthorization)
    }

    @Test fun `sends a credential only when one is supplied`() {
        answer = json()
        RuntimeSource.backend(baseUrl()) { "Bearer test" }.resolve()
        assertEquals("Bearer test", lastAuthorization)
    }

    @Test fun `refuses a non-200 answer`() {
        status = 503
        answer = json()
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("HTTP 503"))
    }

    @Test fun `refuses a redirect instead of following it`() {
        status = 302
        answer = json()
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("HTTP 302"))
    }

    @Test fun `explains a 401 as needing Gotcha, not as a bare status`() {
        // The expected answer now that the runtime route is tier-gated and this
        // request is anonymous. The message must say what to do.
        status = 401
        answer = json()
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("provided by Gotcha"))
        assertTrue(error is IllegalStateException)
    }

    @Test fun `refuses an answer without a field`() {
        answer = """{"version":"5.1.107.91-1","url":"https://example.com/b.tar.gz"}"""
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("no sha256"))
    }

    @Test fun `refuses a plaintext bundle url`() {
        answer = json(url = "http://example.com/b.tar.gz")
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Refusing to download over http"))
    }

    @Test fun `refuses a checksum that is not 64 hex characters`() {
        answer = json(sha = "abc")
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Bad runtime checksum"))
    }

    @Test fun `refuses malformed json`() {
        answer = """{"version":"5.1.107.91-1","""
        val error = runCatching { RuntimeSource.backend(baseUrl()).resolve() }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test fun `a closed loopback port fails instead of hanging`() {
        val port = ServerSocket(0).use { it.localPort }
        val error = runCatching { RuntimeSource.backend("http://127.0.0.1:$port").resolve() }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
    }

    @Test fun `json reader accepts escaped strings`() {
        assertEquals(
            mapOf("a" to "x/y", "b" to "q\"q"),
            JsonStrings.parseObject("""{"a":"x\/y","b":"q\"q"}"""),
        )
    }

    @Test fun `json reader refuses a duplicate field`() {
        val error = runCatching { JsonStrings.parseObject("""{"url":"a","url":"b"}""") }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("Duplicate"))
    }

    @Test fun `json reader refuses a numeric value`() {
        val error = runCatching { JsonStrings.parseObject("""{"size":12}""") }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("not a string"))
    }

    @Test fun `the bundle refuses a non-https url`() {
        val error = runCatching { RuntimeBundle("v", "http://example.com/b", SHA) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test fun `the bundle normalises an uppercase checksum`() {
        assertEquals(SHA, RuntimeBundle(" v ", "https://example.com/b", SHA.uppercase()).sha256)
    }

    @Test fun `plain http is refused for anything but loopback`() {
        assertTrue(runCatching { Download.requireSecure("http://example.com/x") }.isFailure)
        assertTrue(runCatching { Download.requireSecure("ftp://example.com/x") }.isFailure)
        Download.requireSecure("http://127.0.0.1:1234/x")
        Download.requireSecure("http://localhost:1234/x")
        Download.requireSecure("https://example.com/x")
    }

    @Test fun `the contract names are the ones in the backend requirement`() {
        // docs/air-backend-requirement.md describes these two constants; they
        // live here so the code and the document cannot drift apart.
        assertEquals("https://api.samosa-ai.com", RuntimeSource.DEFAULT_BASE_URL)
        assertEquals("/gotcha/shell/runtime/latest", RuntimeSource.LATEST_PATH)
    }

    private companion object {
        const val SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }
}
