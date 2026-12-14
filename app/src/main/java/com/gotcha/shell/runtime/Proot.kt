package com.gotcha.shell.runtime

import java.io.File

/**
 * Where the Linux runtime is. PRoot (GPL-2.0), talloc (LGPL-3.0) and
 * libandroid-shmem (BSD-3) are built from source into this APK and run as a
 * separate process. See app/src/main/assets/licenses/proot-SOURCE.txt and
 * third_party/README.md before changing anything here.
 *
 * Everything comes from [nativeDir], the app's nativeLibraryDir, which the
 * package manager keeps executable — the same reason the rootfs works under
 * targetSdk 28.
 *
 * Older builds downloaded the runtime into filesDir instead
 * (`proot/`, `proot-staging/`, `proot-version`); [removeDownloadedCopy]
 * cleans that up once on start.
 */
class Proot(private val filesDir: File, nativeDir: File) {

    /** The PRoot executable to run. Never a caller-supplied path. */
    val binary = File(nativeDir, BINARY)

    /** PRoot's own loader, passed to it as PROOT_LOADER. */
    val loader = File(nativeDir, LOADER)

    /** Goes first on LD_LIBRARY_PATH: holds libtalloc.so and libandroid-shmem.so. */
    val libDir: File = nativeDir

    /** The PRoot version this build compiles (CMakeLists.txt writes it as VERSION). */
    val version: String = VERSION

    /** True when the bundled binary is executable. */
    val isReady: Boolean get() = binary.canExecute()

    /**
     * Deletes ONLY what the old download left in filesDir: the directory
     * `proot/`, the directory `proot-staging/` and the file `proot-version`.
     * Nothing else is touched: not the rootfs (see [Rootfs] for where it
     * lives), not any other file. Deletion never follows symbolic links
     * ([Rootfs.deleteTree], and [File.delete] removes a link itself).
     */
    fun removeDownloadedCopy() {
        Rootfs.deleteTree(File(filesDir, "proot"))
        Rootfs.deleteTree(File(filesDir, "proot-staging"))
        File(filesDir, "proot-version").delete()
    }

    companion object {
        /** The PRoot release the build compiles; reported by [version]. */
        const val VERSION = "5.1.107.91"

        /** The executable names of the bundled runtime. */
        const val BINARY = "libproot.so"
        const val LOADER = "libprootloader.so"
    }
}
