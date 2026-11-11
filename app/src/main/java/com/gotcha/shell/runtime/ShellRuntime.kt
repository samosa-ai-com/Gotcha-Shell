package com.gotcha.shell.runtime

import android.content.Context
import java.io.File

/**
 * Launches commands inside the Ubuntu rootfs through PRoot.
 *
 * The argument list and environment follow Mobile-Harness's RuntimeInstaller
 * (https://github.com/techjarves/Mobile-Harness, MIT).
 */
class ShellRuntime(private val context: Context) {
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)
    private val activeFile = File(context.filesDir, "active-rootfs")

    val activeRelease: String?
        get() = activeFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { rootfsDir(it).isDirectory }

    fun rootfsDir(release: String) = File(context.filesDir, "rootfs-$release")

    fun setActive(release: String) = activeFile.writeText(release)

    /** Spawns [guestCommand] inside the active rootfs, on a pty if [rows] > 0. */
    fun spawn(guestCommand: List<String>, rows: Int = 0, cols: Int = 0): SpawnedProcess {
        val release = checkNotNull(activeRelease) { "No rootfs installed" }
        val rootfs = rootfsDir(release)
        val prootTmp = File(context.cacheDir, "proot-tmp").apply { mkdirs() }
        val argv = buildList {
            add(File(nativeDir, "libproot.so").absolutePath)
            // dpkg creates hard links; Android denies link() to apps.
            add("--link2symlink")
            add("-0")
            add("-r")
            add(rootfs.absolutePath)
            listOf("/dev", "/proc", "/sys").forEach {
                add("-b")
                add(it)
            }
            add("-w")
            add("/root")
            addAll(guestCommand)
        }
        val env = listOf(
            "HOME=/root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG=C.UTF-8",
            "TERM=xterm-256color",
            "LD_LIBRARY_PATH=${nativeDir.absolutePath}",
            "PROOT_TMP_DIR=${prootTmp.absolutePath}",
            "PROOT_LOADER=${File(nativeDir, "libprootloader.so").absolutePath}",
            // Mobile-Harness found PRoot's seccomp acceleration unreliable on
            // some Android kernels; ptrace-only is slower but works everywhere.
            "PROOT_NO_SECCOMP=1",
            // glibc 2.35+ registers rseq, which PRoot does not translate.
            "GLIBC_TUNABLES=glibc.pthread.rseq=0",
        )
        val result = NativeSpawn.spawn(
            argv.toTypedArray(),
            env.toTypedArray(),
            context.filesDir.absolutePath,
            rows,
            cols,
        ) ?: error("spawn failed")
        val (pid, fd1, fd2) = result
        return SpawnedProcess(pid, fd1, fd2, result.last())
    }
}

/** A child started by [NativeSpawn]; descriptors are -1 when not used. */
data class SpawnedProcess(val pid: Int, val fd1: Int, val fd2: Int, val fd3: Int)
