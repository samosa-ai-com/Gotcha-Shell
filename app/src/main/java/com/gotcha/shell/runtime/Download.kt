package com.gotcha.shell.runtime

import com.gotcha.shell.BuildConfig
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/**
 * Fetching a file over HTTPS and hashing it. Everything this app downloads
 * is checked against a SHA-256 that arrived inside the signed APK (the rootfs
 * pin) or in a TLS reply that is itself checked against the caller's
 * expectation (the Linux runtime, see [RuntimeSource]), so a plaintext or
 * substituted download is refused rather than used.
 */
object Download {

    /** Receives progress; total is -1 when unknown. */
    fun interface Progress {
        fun report(phase: String, done: Long, total: Long)
    }

    /**
     * Fetches [url] into [out], replacing it, reporting progress as [phase].
     * Throws IllegalStateException on any response other than 200, on a
     * redirect that leaves TLS, and when the body exceeds [maxBytes].
     */
    fun fetch(url: String, out: File, phase: String, progress: Progress, maxBytes: Long = Long.MAX_VALUE) {
        requireSecure(url)
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.requestMethod = "GET"
        // A server that trickles a few bytes just under the read timeout never
        // trips it, so the whole transfer is bounded as well. This is a
        // watchdog, not a duration limit: a normal bundle finishes far sooner.
        val watchdog = Watchdog(DEADLINE_MS) { connection.disconnect() }
        try {
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "Download failed: HTTP $code" }
            // A redirect can end anywhere; a final http:// hop would undo the
            // check above and put the bytes on the wire in the clear.
            requireSecure(connection.url.toString())
            val total = connection.contentLengthLong
            check(total <= maxBytes) { "Download is larger than $maxBytes bytes" }
            out.parentFile?.mkdirs()
            Counting(connection.inputStream, maxBytes) { progress.report(phase, it, total) }.use { input ->
                out.outputStream().use { input.copyTo(it, BUFFER) }
            }
        } finally {
            watchdog.cancel()
            connection.disconnect()
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            var n = input.read(buf)
            while (n >= 0) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Refuses a URL that would carry the bundle in the clear. Plain HTTP is
     * tolerated only for the loopback interface, and only in a debug build:
     * the unit tests serve a local bundle that way, and nothing reachable from
     * a phone resolves there. A release build accepts HTTPS only.
     */
    fun requireSecure(url: String) {
        val parsed = runCatching { URI(url) }
            .getOrElse { throw IllegalStateException("Bad download URL: $url", it) }
        val scheme = parsed.scheme?.lowercase()
        val loopbackDebug = BuildConfig.DEBUG && parsed.host?.lowercase() in LOOPBACK_HOSTS
        check(scheme == "https" || (scheme == "http" && loopbackDebug)) {
            "Refusing to download over ${parsed.scheme}: $url"
        }
    }

    /** Reports bytes read so far, at most every [STEP] bytes. */
    class Counting(
        input: InputStream,
        private val maxBytes: Long,
        private val onCount: (Long) -> Unit,
    ) : FilterInputStream(input) {
        private var count = 0L
        private var reported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) add(it.toLong()) }

        private fun add(n: Long) {
            count += n
            check(count <= maxBytes) { "Download is larger than $maxBytes bytes" }
            if (count - reported >= STEP) {
                reported = count
                onCount(count)
            }
        }
    }

    /**
     * Runs [onDeadline] once if [cancel] has not been called within [ms].
     * Used to bound a whole transfer, which a per-read timeout cannot do.
     */
    class Watchdog(ms: Long, onDeadline: () -> Unit) {
        @Volatile
        private var fired = false
        private val thread = Thread({
            try {
                Thread.sleep(ms)
                if (!fired) onDeadline()
            } catch (_: InterruptedException) {
                // Cancelled; the transfer finished first.
            }
        }, "download-deadline").apply { isDaemon = true }

        init {
            thread.start()
        }

        fun cancel() {
            fired = true
            thread.interrupt()
        }
    }

    private const val TIMEOUT_MS = 30_000

    /** Upper bound on one whole transfer; a bundle this size takes seconds. */
    private const val DEADLINE_MS = 5 * 60_000L
    private const val BUFFER = 64 * 1024
    private const val STEP = 64L * 1024

    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1", "[::1]")
}
