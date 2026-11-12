package com.gotcha.shell.runtime

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Downloads Ubuntu's official base tarball, checks it against the SHA-256
 * pinned in this APK, and unpacks it. The pin travels inside the signed APK,
 * so it is covered by the companion's own signature.
 */
class RootfsInstaller(
    private val rootfs: Rootfs,
    private val cacheDir: File,
    private val dnsServers: () -> List<String>,
) {

    /** Receives progress; total is -1 when unknown. */
    fun interface Progress {
        fun report(phase: String, done: Long, total: Long)
    }

    @Volatile var isInstalling = false
        private set

    @Synchronized
    fun install(progress: Progress) {
        isInstalling = true
        try {
            val tarball = File(cacheDir, "rootfs.tar.gz")
            download(tarball, progress)
            progress.report("verify", 0, -1)
            val actual = sha256(tarball)
            check(actual == SHA256) { "Checksum mismatch: got $actual" }

            // Outside the rootfs* names, which Rootfs.delete() removes below.
            val staging = File(rootfs.dir.parentFile, "install-staging")
            Rootfs.deleteTree(staging)
            val size = tarball.length()
            CountingStream(tarball.inputStream().buffered()) { progress.report("extract", it, size) }.use {
                extract(GZIPInputStream(it), staging)
            }
            tarball.delete()

            progress.report("configure", 0, -1)
            RootfsConfig.apply(staging, dnsServers())
            rootfs.delete()
            check(staging.renameTo(rootfs.dir)) { "Could not move the rootfs into place" }
            rootfs.markReady(RELEASE)
        } finally {
            isInstalling = false
        }
    }

    private fun download(out: File, progress: Progress) {
        val connection = URL(URL_STRING).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        try {
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "Download failed: HTTP $code" }
            val total = connection.contentLengthLong
            CountingStream(connection.inputStream) { progress.report("download", it, total) }.use { input ->
                out.outputStream().use { input.copyTo(it, BUFFER) }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun extract(input: InputStream, root: File) {
        root.mkdirs()
        val rootPath = root.canonicalPath
        val tar = TarArchiveInputStream(input)
        for (entry in generateSequence { tar.nextEntry }) {
            val dest = File(root, entry.name)
            // Refuse entries that would land outside the rootfs, including
            // through a symlink unpacked earlier.
            val parentPath = dest.parentFile!!.canonicalPath
            check(parentPath == rootPath || parentPath.startsWith("$rootPath/")) { "Bad entry ${entry.name}" }
            when {
                entry.isDirectory -> dest.mkdirs()
                entry.isSymbolicLink -> {
                    dest.parentFile!!.mkdirs()
                    dest.delete()
                    Os.symlink(entry.linkName, dest.path)
                }
                // Android denies link() to apps, so hard links become copies.
                entry.isLink -> File(root, entry.linkName).copyTo(dest, overwrite = true)
                entry.isFile -> {
                    dest.parentFile!!.mkdirs()
                    dest.outputStream().use { tar.copyTo(it) }
                }
                else -> Unit // device nodes and fifos: not creatable, not needed
            }
            if (entry.isDirectory || entry.isFile || entry.isLink) {
                // Keep exec bits; make everything owner-writable so dpkg can
                // replace files and reset() can delete them.
                runCatching { Os.chmod(dest.path, (entry.mode and MODE_MASK) or OWNER_RW) }
            }
        }
    }

    /** Reports bytes read so far, at most every [STEP] bytes. */
    private class CountingStream(input: InputStream, private val onCount: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        private var reported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) add(it.toLong()) }

        private fun add(n: Long) {
            count += n
            if (count - reported >= STEP) {
                reported = count
                onCount(count)
            }
        }
    }

    companion object {
        const val RELEASE = "ubuntu-24.04.5"
        private const val URL_STRING =
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
        private const val SHA256 = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
        private const val TIMEOUT_MS = 30_000
        private const val BUFFER = 64 * 1024
        private const val STEP = 512L * 1024
        private const val MODE_MASK = 0b111_111_111 // 0777
        private const val OWNER_RW = 0b110_000_000 // 0600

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
    }
}
