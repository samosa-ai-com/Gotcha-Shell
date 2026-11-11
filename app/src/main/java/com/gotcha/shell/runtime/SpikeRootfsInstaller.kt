package com.gotcha.shell.runtime

import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Phase 0 only: downloads an Ubuntu base tarball and unpacks it. Phase 1
 * replaces this with a verified, resumable installer driven by a signed
 * manifest.
 */
class SpikeRootfsInstaller(private val runtime: ShellRuntime, private val cacheDir: File) {

    private data class Release(val url: String, val sha256: String)

    private val releases = mapOf(
        "20.04" to Release(
            "$BASE/20.04/release/ubuntu-base-20.04.5-base-arm64.tar.gz",
            "f9b999afb4c4b10193087ea8c11be36d688f19e609b05179b571f29357954b52",
        ),
        "22.04" to Release(
            "$BASE/22.04/release/ubuntu-base-22.04.5-base-arm64.tar.gz",
            "075d4abd2817a5023ab0a82f5cb314c5ec0aa64a9c0b40fd3154ca3bfdae979f",
        ),
        "24.04" to Release(
            "$BASE/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2",
        ),
    )

    fun install(name: String): String {
        val release = releases[name] ?: return "unknown release $name; use one of ${releases.keys}"
        val tarball = File(cacheDir, "ubuntu-$name.tar.gz")
        val started = System.currentTimeMillis()
        download(release, tarball)
        val target = runtime.rootfsDir(name)
        target.deleteRecursively()
        val staging = File(target.parentFile, "${target.name}.partial").apply { deleteRecursively() }
        tarball.inputStream().buffered().use { extract(GZIPInputStream(it), staging) }
        configure(staging)
        check(staging.renameTo(target)) { "rename to $target failed" }
        tarball.delete()
        runtime.setActive(name)
        return "installed $name in ${(System.currentTimeMillis() - started) / MS_PER_S} s"
    }

    private fun download(release: Release, out: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        URL(release.url).openStream().use { input ->
            DigestInputStream(input, digest).use { d -> out.outputStream().use { d.copyTo(it) } }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != release.sha256) {
            out.delete()
            error("sha256 mismatch for ${release.url}: $actual")
        }
    }

    private fun extract(input: InputStream, root: File) {
        root.mkdirs()
        val rootPath = root.canonicalPath
        val tar = TarArchiveInputStream(input)
        for (entry in generateSequence { tar.nextEntry }) {
            val dest = File(root, entry.name)
            // Refuse entries that would land outside the rootfs.
            val parentPath = dest.parentFile!!.canonicalPath
            check(parentPath == rootPath || parentPath.startsWith("$rootPath/")) { "bad entry ${entry.name}" }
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
                // Keep exec bits; make everything owner-writable so later
                // updates and deleteRecursively work.
                runCatching { Os.chmod(dest.path, (entry.mode and MODE_MASK) or OWNER_RW) }
            }
        }
    }

    private fun configure(root: File) {
        // Spike: fixed resolvers. Phase 1 writes the phone's active DNS.
        File(root, "etc/resolv.conf").apply { delete() }.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        // apt drops to the _apt user for downloads; under PRoot's fake root
        // that user cannot write the partial directory.
        File(root, "etc/apt/apt.conf.d/99gotcha-shell").writeText("APT::Sandbox::User \"root\";\n")
        File(root, "root").mkdirs()
        File(root, "tmp").apply { mkdirs() }.setWritable(true, false)
    }

    private companion object {
        const val BASE = "https://cdimage.ubuntu.com/ubuntu-base/releases"
        const val MODE_MASK = 0b111_111_111 // 0777
        const val OWNER_RW = 0b110_000_000 // 0600
        const val MS_PER_S = 1000
    }
}
