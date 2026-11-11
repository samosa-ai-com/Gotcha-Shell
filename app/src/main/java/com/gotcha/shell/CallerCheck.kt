package com.gotcha.shell

import android.content.pm.PackageManager
import java.security.MessageDigest

/**
 * Decides whether a Binder caller may use the service: the calling UID must
 * belong to an allowed package whose signing certificate SHA-256 is pinned.
 *
 * The signature permission on the service already keeps other apps out; this
 * second check means a mistake in the manifest, or a permission declared first
 * by an impostor app, still cannot open the shell.
 */
class CallerCheck(
    private val packageManager: PackageManager,
    private val allowedPackages: Set<String> = BuildConfig.ALLOWED_CALLERS.toSet(),
    private val pinnedCerts: Set<String> = BuildConfig.PINNED_CERT_SHA256.map(::normalise).toSet(),
) {
    /** Throws [SecurityException] unless [uid] is an allowed, correctly signed caller. */
    fun enforce(uid: Int) {
        val packages = packageManager.getPackagesForUid(uid).orEmpty()
        val ok = packages.any { it in allowedPackages && isPinned(signingDigests(it), pinnedCerts) }
        if (!ok) throw SecurityException("Caller uid $uid is not allowed")
    }

    private fun signingDigests(packageName: String): List<String> {
        val info = try {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            return emptyList()
        }
        val signing = info.signingInfo ?: return emptyList()
        // The current signer(s) of the APK. With several signers, isPinned
        // requires every one of them to be pinned.
        return signing.apkContentsSigners.map { sha256Hex(it.toByteArray()) }
    }

    companion object {
        /** True when there is at least one signer and every signer is pinned. */
        fun isPinned(digests: List<String>, pinned: Set<String>): Boolean =
            digests.isNotEmpty() && digests.all { normalise(it) in pinned }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun normalise(digest: String): String = digest.replace(":", "").lowercase()
    }
}
