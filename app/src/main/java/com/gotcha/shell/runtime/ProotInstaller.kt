package com.gotcha.shell.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Installs the Linux runtime: PRoot, its loader, libtalloc and
 * libandroid-shmem. Those are GPL-2.0, LGPL-3.0 and BSD-3 licensed and are
 * deliberately not in this APK (docs/licensing.md); the APK carries only the
 * backend endpoint that names the bundle and its checksum, and that answer is
 * itself used only after its SHA-256 matches the bytes.
 *
 * Modelled on [RootfsInstaller]: resolve, download, check the pin, unpack
 * into a staging directory, then one rename into place, so a half-installed
 * runtime is never visible as installed. The marker is written last.
 *
 * The source, cache directory and limits are constructor parameters so tests
 * can serve a bundle from localhost; the app passes only the defaults.
 */
class ProotInstaller(
    private val proot: Proot,
    private val cacheDir: File,
    private val source: RuntimeSource = RuntimeSource.backend(),
    /**
     * What this build will install. Defaults to the pin compiled into the APK;
     * tests pass their own so they can serve a synthetic bundle without
     * weakening the shipped constant.
     */
    private val pinnedVersion: String = Proot.PINNED_VERSION,
    private val pinnedSha256: String = Proot.PINNED_SHA256,
) {

    @Volatile var isInstalling = false
        private set

    /**
     * Installs the runtime, or returns at once when it is already there.
     * Throws IllegalStateException with a reason, or IOException, otherwise.
     *
     * An installed runtime is never replaced by this method, so a stale or
     * hostile backend answer cannot downgrade a working installation. A
     * changed bundle needs a new install after [Proot.delete].
     */
    @Synchronized
    fun install(progress: Download.Progress) {
        // Reinstalling over a different marker is how a raised pin takes effect;
        // returning early on isReady alone would pin the first install forever.
        if (proot.version == pinnedVersion) return
        isInstalling = true
        try {
            val bundle = source.resolve()
            // Before a single byte is fetched: the pin in the signed APK wins
            // over anything a backend or Gotcha says (security-audit.md F1).
            // check() rather than require(), so every refusal raised here is an
            // IllegalStateException — the type ShellService turns into an error
            // message. require() would throw IllegalArgumentException, which
            // escaped the service uncaught.
            check(bundle.sha256 == pinnedSha256) {
                "The runtime offered is not the one this build installs"
            }
            check(bundle.version == pinnedVersion) {
                "The runtime offered is version ${bundle.version}, not $pinnedVersion"
            }
            val archive = File(cacheDir, ARCHIVE_NAME)
            try {
                // Up front, so a UI shows the download before the first chunk
                // (and at all, for a bundle smaller than one progress step).
                progress.report(PHASE_DOWNLOAD, 0, -1)
                try {
                    Download.fetch(bundle.url, archive, PHASE_DOWNLOAD, progress, MAX_ARCHIVE_BYTES)
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    // A pushed URL that no longer works must not be retried for
                    // the rest of its TTL; drop it so the next attempt asks
                    // afresh. Download.fetch reports a bad HTTP status (an
                    // expired signed URL is a 403 or 410) as
                    // IllegalStateException, not IOException, so catching only
                    // IOException here would leave a dead URL cached.
                    (source as? PushedRuntimeSource)?.clear()
                    throw e
                }
                progress.report(PHASE_VERIFY, 0, -1)
                val actual = Download.sha256(archive)
                check(actual == pinnedSha256) { "Runtime checksum mismatch: got $actual" }
                progress.report(PHASE_INSTALL, 0, -1)
                unpack(archive)
                // Last, so an interrupted install is not "installed".
                proot.markReady(pinnedVersion)
            } finally {
                archive.delete()
            }
        } finally {
            isInstalling = false
        }
    }

    /**
     * Unpacks into [Proot.staging], makes the two executables owner-only
     * executable, then puts the directory in place with one rename. On any
     * failure the staging directory is removed, so nothing half-written is
     * left for a later attempt to pick up.
     */
    private fun unpack(archive: File) {
        Rootfs.deleteTree(proot.staging)
        check(proot.staging.mkdirs()) { "Could not create the staging directory" }
        var moved = false
        try {
            extract(archive, proot.staging)
            Proot.REQUIRED.forEach { name ->
                val file = File(proot.staging, name)
                check(file.isFile) { "The runtime archive has no $name" }
                // Owner only: nothing outside this app may read, write or run it.
                check(file.setReadable(true, true)) { "Could not make $name readable" }
                check(file.setWritable(true, true)) { "Could not make $name writable" }
                check(file.setExecutable(true, true)) { "Could not make $name executable" }
            }
            // Only the installed copy goes; staging is about to become it.
            proot.deleteInstalled()
            check(proot.staging.renameTo(proot.dir)) { "Could not move the runtime into place" }
            moved = true
        } finally {
            if (!moved) Rootfs.deleteTree(proot.staging)
        }
    }

    /**
     * Unpacks our own flat archive. It has regular files and directories and
     * nothing else; a symlink, an absolute path, a ".." component or a
     * duplicate name means the file is not the one whose checksum we pinned,
     * so it is refused rather than handled.
     *
     * The entry and byte limits bound what a hostile archive can do before
     * the checksum has had a chance to reject it (the checksum matches first,
     * but defence in depth is cheap here: the real bundle is under a
     * megabyte and has fewer than three dozen entries).
     */
    private fun extract(archive: File, root: File) {
        var entries = 0
        var total = 0L
        val seen = HashSet<String>()
        archive.inputStream().buffered().use { raw ->
            TarArchiveInputStream(GZIPInputStream(raw)).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    check(++entries <= MAX_ENTRIES) { "The runtime archive has too many entries" }
                    total += extractEntry(tar, root, entry, seen, MAX_EXPANDED_BYTES - total)
                }
            }
        }
    }

    /** Unpacks one entry, refusing anything that is not a plain file or directory. */
    private fun extractEntry(
        tar: TarArchiveInputStream,
        root: File,
        entry: TarArchiveEntry,
        seen: MutableSet<String>,
        remaining: Long,
    ): Long {
        val name = safeName(entry)
        check(seen.add(name)) { "The runtime archive repeats $name" }
        val dest = File(root, name)
        check(dest.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
            "Bad entry ${entry.name}"
        }
        // commons-compress reports isFile() true for symlinks and hard links
        // too ("not a directory"), so they are refused explicitly before
        // anything can be written.
        check(!entry.isSymbolicLink && !entry.isLink) { "Bad entry ${entry.name}" }
        return when {
            entry.isDirectory -> {
                check(dest.isDirectory || dest.mkdirs()) { "Could not create $name" }
                0
            }
            entry.isFile -> {
                val parent = dest.parentFile
                if (parent != null && !parent.isDirectory) {
                    check(parent.mkdirs()) { "Could not create the parent of $name" }
                }
                val copied = copy(tar, dest, remaining)
                check(dest.setReadable(true, true)) { "Could not make $name readable" }
                check(dest.setWritable(true, true)) { "Could not make $name writable" }
                copied
            }
            else -> error("Bad entry ${entry.name}")
        }
    }

    /**
     * The entry's name, made relative and reduced to plain path components.
     * `..` is refused rather than normalised away: our bundle never contains
     * one, so an archive that does is not ours.
     */
    private fun safeName(entry: TarArchiveEntry): String {
        var name = entry.name
        while (name.startsWith("./")) name = name.substring(2)
        name = name.trimEnd('/')
        check(name.isNotEmpty()) { "Bad entry ${entry.name}" }
        check(name.length <= MAX_NAME_LENGTH) { "Bad entry ${entry.name}" }
        check(!name.startsWith("/")) { "Bad entry ${entry.name}" }
        check(name.none { it == '\\' || it == '\u0000' }) { "Bad entry ${entry.name}" }
        val parts = name.split('/')
        check(parts.none { it.isEmpty() || it == "." || it == ".." }) { "Bad entry ${entry.name}" }
        return name
    }

    /** Copies at most [remaining] bytes, and fails rather than truncating. */
    private fun copy(input: InputStream, dest: File, remaining: Long): Long {
        var copied = 0L
        dest.outputStream().use { output ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                copied += n
                check(copied <= remaining) { "The runtime archive expands beyond $MAX_EXPANDED_BYTES bytes" }
                output.write(buffer, 0, n)
            }
        }
        return copied
    }

    companion object {
        /** Progress phases, also named in IInstallCallback's documentation. */
        const val PHASE_DOWNLOAD = "download-runtime"
        const val PHASE_VERIFY = "verify-runtime"
        const val PHASE_INSTALL = "install-runtime"

        private const val ARCHIVE_NAME = "proot-runtime.tar.gz"

        // The published bundle is a few hundred kilobytes; these are generous
        // ceilings, not expectations.
        private const val MAX_ARCHIVE_BYTES = 4L * 1024 * 1024
        private const val MAX_EXPANDED_BYTES = 16L * 1024 * 1024
        private const val MAX_ENTRIES = 64
        private const val MAX_NAME_LENGTH = 256
        private const val BUFFER = 64 * 1024
    }
}
