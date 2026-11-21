package com.gotcha.shell.runtime

import java.net.HttpURLConnection
import java.net.URI

/**
 * A Linux runtime bundle: the version to write into the marker, where to
 * fetch it, and the SHA-256 it must have. The checksum is what makes a
 * downloaded executable safe to run, so every field is validated here,
 * before any byte is fetched.
 */
class RuntimeBundle(version: String, url: String, sha256: String) {
    val version: String = version.trim()
    val url: String = url.trim()
    val sha256: String = sha256.trim().lowercase()

    init {
        check(this.version.isNotEmpty() && this.version.length <= MAX_VERSION) { "Bad runtime version" }
        check(this.version.none { it.isISOControl() }) { "Bad runtime version" }
        check(this.url.length <= MAX_URL) { "Runtime URL is too long" }
        Download.requireSecure(this.url)
        check(this.sha256.length == SHA256_HEX && this.sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Bad runtime checksum"
        }
    }

    private companion object {
        const val MAX_VERSION = 64
        const val MAX_URL = 4096
        const val SHA256_HEX = 64
    }
}

/**
 * Where the runtime bundle comes from.
 *
 * The distribution repository is private, so the APK cannot name a public
 * release URL. Instead it asks the Samosa backend for a short-lived signed
 * URL. The contract is deliberately the smallest thing that works and is
 * shared with docs/air-backend-requirement.md:
 *
 *   GET {baseUrl}/gotcha/shell/runtime/latest
 *   Accept: application/json
 *   200 application/json
 *   {"version":"5.1.107.91-1",
 *    "url":"https://.../gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz?sig=...",
 *    "sha256":"<64 lowercase hex characters>"}
 *
 * `url` is a complete HTTPS URL (not a relative path) so the companion never
 * builds a URL from server input. `sha256` is the pin: it must match the
 * bundle, and it is checked here as well as against the bytes, so a backend
 * answer cannot talk the app into running something else. A non-200 answer,
 * a missing field, a plaintext URL or a malformed checksum fails the install;
 * there is no "continue anyway" path.
 *
 * The companion sends no credential: it has no Samosa account (the Pro gate
 * lives in Gotcha, docs/plan.md "Pro access") and the runtime is GPL software
 * that is deliberately ungated (plan §6.6). No token is compiled in, so
 * nothing secret is on the phone. If the backend later needs one, it is
 * supplied through [backend]'s `authorization` parameter rather than being
 * baked in, and nothing else in this class changes.
 *
 * To serve the bundle from a public GitHub release instead, replace the
 * default source at the one call site with [pinned]: no download, parsing or
 * verification code changes.
 */
interface RuntimeSource {
    /** Resolves the bundle to install. Throws IOException or IllegalStateException. */
    fun resolve(): RuntimeBundle

    companion object {
        /**
         * Samosa API origin. Overridable at the call site so tests (and a
         * staging backend) can point somewhere else; docs/shell-download-plan.md
         * records that the deployed origin is not provable from source (OQ2).
         */
        const val DEFAULT_BASE_URL = "https://api.samosa-ai.com"

        /** Contract path, appended to a base URL with any trailing slash removed. */
        const val LATEST_PATH = "/gotcha/shell/runtime/latest"

        fun backend(baseUrl: String = DEFAULT_BASE_URL, authorization: () -> String? = { null }): RuntimeSource =
            BackendRuntimeSource(baseUrl, authorization)

        /**
         * A fixed URL and checksum, for tests and for the day the bundle is
         * served from a public release URL. The checksum is still verified.
         */
        fun pinned(version: String, url: String, sha256: String): RuntimeSource =
            PinnedRuntimeSource(RuntimeBundle(version, url, sha256))

        /**
         * Gotcha's answer takes precedence; [fallback] is used when Gotcha has
         * not supplied one yet.
         *
         * Gotcha holds the Samosa session, so it is the only app that can ask
         * the backend for a signed URL while the distribution repository is
         * private (docs/air-backend-requirement.md). It passes the answer over
         * Binder with [PushedRuntimeSource.offer]; this app cannot ask on its
         * own without holding a credential, which it never does. The fallback
         * is the direct backend call, which is what serves an install that
         * happens before Gotcha has ever connected, and what keeps the app
         * working if the pushed path is unavailable.
         *
         * A pushed bundle is validated by [RuntimeBundle] exactly like a
         * backend answer — HTTPS only, 64 hex characters — and its checksum is
         * then checked against the bytes by [ProotInstaller]. A caller that is
         * already allowed through [CallerCheck] still cannot make this app run
         * anything whose bytes do not match the checksum it supplied.
         */
    }
}

/**
 * A [RuntimeSource] that prefers a bundle handed over by Gotcha.
 *
 * The pushed answer is kept in memory only and expires: a signed URL outlives
 * itself quickly, and a stale one would turn every later install into a
 * mystery failure instead of falling back to a fresh lookup.
 */
class PushedRuntimeSource(
    private val fallback: RuntimeSource,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) : RuntimeSource {

    private var pushed: RuntimeBundle? = null
    private var expiresAt = 0L

    /** Records the answer Gotcha supplied. Throws if it is not a valid bundle. */
    @Synchronized
    fun offer(version: String, url: String, sha256: String) {
        pushed = RuntimeBundle(version, url, sha256)
        expiresAt = clock() + ttlMs
    }

    /** Forgets a pushed answer, for example after a URL it named stopped working. */
    @Synchronized
    fun clear() {
        pushed = null
        expiresAt = 0L
    }

    /** Whether a usable, unexpired pushed answer is being held. */
    val hasPushed: Boolean
        @Synchronized get() = pushed != null && clock() < expiresAt

    override fun resolve(): RuntimeBundle {
        // The pushed answer is read under the lock; the fallback's network call
        // is made without it. Holding the monitor across a connect/read
        // timeout would block Gotcha's offerRuntime() for up to 30 seconds.
        val current = currentPushed()
        return current ?: fallback.resolve()
    }

    @Synchronized
    private fun currentPushed(): RuntimeBundle? =
        pushed?.takeIf { clock() < expiresAt }

    private companion object {
        /**
         * Short enough that a dead signed URL is not retried for long, long
         * enough to cover the first call after Gotcha pushes it. A miss only
         * costs one backend lookup.
         */
        const val DEFAULT_TTL_MS = 10 * 60 * 1000L
    }
}

/** Asks the Samosa backend which bundle is current. See [RuntimeSource]. */
class BackendRuntimeSource(
    baseUrl: String,
    private val authorization: () -> String? = { null },
) : RuntimeSource {

    private val endpoint = baseUrl.trimEnd('/') + RuntimeSource.LATEST_PATH

    override fun resolve(): RuntimeBundle {
        Download.requireSecure(endpoint)
        val connection = URI(endpoint).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.requestMethod = "GET"
        // No redirect following: a 3xx could send a credential (if one is ever
        // supplied) to another origin, and the contract has one endpoint.
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/json")
        authorization()?.takeIf { it.isNotBlank() }?.let {
            connection.setRequestProperty("Authorization", it)
        }
        try {
            val code = connection.responseCode
            // 401 is the expected answer here, not a fault: the runtime route is
            // tier-gated and this request is anonymous. Say what to do instead
            // of surfacing a bare status, because Gotcha is the intended issuer.
            check(code == HttpURLConnection.HTTP_OK) {
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED) {
                    "The runtime must be provided by Gotcha for this account"
                } else {
                    "Runtime lookup failed: HTTP $code"
                }
            }
            // A redirect that ends on plain HTTP would expose the answer (and,
            // if one is ever supplied, the credential) in the clear.
            Download.requireSecure(connection.url.toString())
            return parse(connection.inputStream.use(::readBody))
        } finally {
            connection.disconnect()
        }
    }

    /** Reads the answer, refusing one that is not plausibly this endpoint's. */
    private fun readBody(input: java.io.InputStream): String {
        // readNBytes is Android API 33+, and this app supports 30.
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            bytes.write(buffer, 0, n)
            check(bytes.size() <= MAX_BODY) { "The runtime lookup answer is too large" }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private fun parse(body: String): RuntimeBundle {
        val fields = JsonStrings.parseObject(body)
        return RuntimeBundle(
            version = fields["version"] ?: error("The runtime lookup answer has no version"),
            url = fields["url"] ?: error("The runtime lookup answer has no url"),
            sha256 = fields["sha256"] ?: error("The runtime lookup answer has no sha256"),
        )
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
        const val MAX_BODY = 8 * 1024
        const val BUFFER = 1024
    }
}

/** A bundle at a fixed URL, with a fixed checksum. See [RuntimeSource.pinned]. */
private class PinnedRuntimeSource(private val bundle: RuntimeBundle) : RuntimeSource {
    override fun resolve(): RuntimeBundle = bundle
}
