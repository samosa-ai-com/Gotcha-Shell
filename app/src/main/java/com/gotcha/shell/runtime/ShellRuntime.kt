package com.gotcha.shell.runtime

import android.content.Context
import android.net.ConnectivityManager
import java.io.File

/**
 * Launches commands inside the Ubuntu rootfs through PRoot.
 *
 * The argument list and environment follow Mobile-Harness's RuntimeInstaller
 * (https://github.com/techjarves/Mobile-Harness, MIT).
 */
class ShellRuntime(private val context: Context, val rootfs: Rootfs, val proot: Proot) {
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)

    /** How to start a guest command. */
    data class Options(
        val cwd: String? = null,
        val env: List<String> = emptyList(),
        /** Descriptor to use as stdin; the caller keeps ownership. -1 for a pipe. */
        val stdinFd: Int = -1,
        /** Above 0: run on a pty of this size. */
        val rows: Int = 0,
        val cols: Int = 0,
    )

    /** Spawns [guestCommand] inside the rootfs. */
    fun spawn(guestCommand: List<String>, options: Options = Options()): SpawnedProcess {
        // Separate messages: Gotcha tells them apart and offers the right
        // next step (reinstall this app, whose APK carries the runtime, or
        // install the Linux system).
        check(proot.isReady) { "No Linux runtime installed" }
        check(rootfs.isReady) { "No rootfs installed" }
        RootfsConfig.refreshDns(rootfs.dir, dnsServers())
        val prootTmp = File(context.cacheDir, "proot-tmp").apply { mkdirs() }
        val argv = buildList {
            // The installed copy, never a path a caller supplied.
            add(proot.binary.absolutePath)
            // dpkg creates hard links; Android denies link() to apps.
            add("--link2symlink")
            add("-0")
            add("-r")
            add(rootfs.dir.absolutePath)
            listOf("/dev", "/proc", "/sys").forEach {
                add("-b")
                add(it)
            }
            add("-w")
            add(options.cwd ?: "/root")
            addAll(guestCommand)
        }
        // One entry per name: with duplicates, glibc's getenv returns the
        // first, which would make overriding order-dependent.
        val env = linkedMapOf(
            "HOME" to "/root",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            // glibc 2.35+ registers rseq, which PRoot does not translate.
            "GLIBC_TUNABLES" to "glibc.pthread.rseq=0",
        )
        // Caller entries may replace the defaults above but not the PRoot
        // settings below; EnvPolicy has already refused PROOT_* and LD_*.
        options.env.forEach { entry -> env[entry.substringBefore('=')] = entry.substringAfter('=') }
        // The runtime's own directory first: it holds libtalloc.so and
        // libandroid-shmem.so, which PRoot needs by name and which no other
        // directory on the phone provides. nativeDir stays for our own
        // libraries. LD_LIBRARY_PATH is searched before a binary's DT_RUNPATH.
        env["LD_LIBRARY_PATH"] = "${proot.libDir.absolutePath}:${nativeDir.absolutePath}"
        env["PROOT_TMP_DIR"] = prootTmp.absolutePath
        env["PROOT_LOADER"] = proot.loader.absolutePath
        // Mobile-Harness found PRoot's seccomp acceleration unreliable on
        // some Android kernels; ptrace-only is slower but works everywhere.
        env["PROOT_NO_SECCOMP"] = "1"
        val result = NativeSpawn.spawn(
            argv.toTypedArray(),
            env.map { (k, v) -> "$k=$v" }.toTypedArray(),
            context.filesDir.absolutePath,
            intArrayOf(options.stdinFd, options.rows, options.cols),
        ) ?: error("spawn failed")
        val (pid, fd1, fd2) = result
        return SpawnedProcess(pid, fd1, fd2, result.last())
    }

    /**
     * DNS servers of the active network; empty when offline or unknown.
     * Android has no /etc/resolv.conf to bind, and Bionic's resolver is not
     * reachable from glibc, so the guest gets the addresses written out.
     */
    fun dnsServers(): List<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork ?: return emptyList()
        return manager.getLinkProperties(network)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }
    }
}

/** A child started by [NativeSpawn]; descriptors are -1 when not used. */
data class SpawnedProcess(val pid: Int, val fd1: Int, val fd2: Int, val fd3: Int)
