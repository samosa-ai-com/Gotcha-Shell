package com.gotcha.shell.runtime

import java.io.File

/**
 * Where the Linux runtime is. PRoot (GPL-2.0), talloc (LGPL-3.0) and
 * libandroid-shmem (BSD-3) are not part of this APK: they are downloaded on
 * first use by [ProotInstaller] and run as a separate process. See
 * docs/licensing.md before changing anything here.
 *
 * The files land in [dir], under filesDir, which targetSdk 28 lets us
 * execute from — the same reason the rootfs works. nativeLibraryDir is not
 * an option for downloaded files: the package manager owns it and the app
 * cannot write there.
 *
 * The version marker is written last, so a directory without it is
 * incomplete and treated as absent, exactly as [Rootfs] does.
 *
 * [bundledDir] is non-null only in a debug build made with
 * `-PbundleProot=true`, where PRoot is in the APK as `libproot.so` for
 * offline testing. Such a build must never be given to anyone.
 */
class Proot(private val filesDir: File, bundledDir: File? = null) {

    /** Non-null only when this build carries a usable bundled copy. */
    private val nativeDir = bundledDir?.takeIf { File(it, BUNDLED_BINARY).canExecute() }

    val dir = File(filesDir, "proot")
    val staging = File(filesDir, "proot-staging")
    private val marker = File(filesDir, "proot-version")

    /** The PRoot executable to run. Never a caller-supplied path. */
    val binary: File
        get() = nativeDir?.let { File(it, BUNDLED_BINARY) } ?: File(dir, BINARY)

    /** PRoot's own loader, passed to it as PROOT_LOADER. */
    val loader: File
        get() = nativeDir?.let { File(it, BUNDLED_LOADER) } ?: File(dir, LOADER)

    /** Goes first on LD_LIBRARY_PATH: holds libtalloc.so and libandroid-shmem.so. */
    val libDir: File
        get() = nativeDir ?: dir

    /** For example "5.1.107.91-1"; null when the runtime is not installed. */
    val version: String?
        get() = when {
            nativeDir != null -> BUNDLED_VERSION
            else -> marker.takeIf { it.isFile }?.readText()?.trim()
                ?.takeIf { it.isNotEmpty() && File(dir, BINARY).canExecute() }
        }

    val isReady: Boolean get() = version != null

    fun markReady(version: String) = marker.writeText(version)

    /** The one runtime this build will install and run. */
    companion object {
        /**
         * The bundle version and its SHA-256, compiled into the signed APK.
         *
         * This is the authority for what the app executes. A backend answer or
         * a URL pushed by Gotcha may say anything; if its checksum is not this
         * one, the install is refused. Without a compiled-in pin the checksum
         * would arrive in the same answer as the URL, which only protects the
         * bytes in transit and lets whoever answers choose what runs
         * (docs/security-audit.md, F1).
         *
         * Raising the runtime version means editing both constants and shipping
         * a new APK. That is deliberate: an install that a server can redirect
         * to different bytes is not a pin.
         */
        const val PINNED_VERSION = "5.1.107.91-1"
        const val PINNED_SHA256 = "d68b054711b30eda10fa232de4597838a8a790a3274e1008b9af21bba6da459e"

        /** The four names the bundle must contain, and which are made executable. */
        val REQUIRED = listOf("proot", "loader", "libtalloc.so", "libandroid-shmem.so")

        /** The executable names used for a downloaded runtime. */
        const val BINARY = "proot"
        const val LOADER = "loader"

        private const val BUNDLED_BINARY = "libproot.so"
        private const val BUNDLED_LOADER = "libprootloader.so"
        private const val BUNDLED_VERSION = "bundled-debug"
    }

    /** Removes the installed runtime and any staging left by a failed install. */
    fun delete() {
        deleteInstalled()
        Rootfs.deleteTree(staging)
    }

    /**
     * Removes only the installed runtime and its marker. [ProotInstaller] uses
     * this while a verified staging directory is waiting to be renamed into
     * [dir]; [delete] would remove that staging directory too.
     */
    fun deleteInstalled() {
        marker.delete()
        Rootfs.deleteTree(dir)
    }
}
