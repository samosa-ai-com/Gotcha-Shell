package com.gotcha.shell.runtime

import java.io.File

/** Files the companion owns inside the rootfs. Rewritten on install and repair. */
object RootfsConfig {

    fun apply(root: File) {
        writeFresh(File(root, "etc/resolv.conf"), RESOLV_CONF)
        // apt drops to the _apt user for downloads; under PRoot's fake root
        // that user cannot write the partial directory.
        writeFresh(File(root, "etc/apt/apt.conf.d/99gotcha-shell"), "APT::Sandbox::User \"root\";\n")
        writeFresh(File(root, "etc/hostname"), "gotcha-shell\n")
        val hosts = File(root, "etc/hosts")
        if (!hosts.isFile || "gotcha-shell" !in hosts.readText()) {
            hosts.appendText("127.0.0.1 localhost\n::1 localhost\n127.0.1.1 gotcha-shell\n")
        }
        val group = File(root, "etc/group")
        if (group.isFile) {
            val missing = missingGroupLines(group.readText(), androidGroups())
            if (missing.isNotEmpty()) group.appendText(missing)
        }
        File(root, "root").mkdirs()
        File(root, "tmp").apply { mkdirs() }.setWritable(true, false)
    }

    /**
     * Fixed public resolvers. Reading the phone's own DNS servers needs
     * ACCESS_NETWORK_STATE, which the companion does not hold.
     */
    private const val RESOLV_CONF = "nameserver 1.1.1.1\nnameserver 8.8.8.8\n"

    /** Replaces [file], which may be a symlink in the base image (resolv.conf is). */
    private fun writeFresh(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.delete()
        file.writeText(text)
    }

    /** Supplementary group ids of this process, from /proc/self/status. */
    private fun androidGroups(): List<Int> =
        File("/proc/self/status").readLines()
            .firstOrNull { it.startsWith("Groups:") }
            ?.substringAfter(':')
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.mapNotNull { it.toIntOrNull() }
            .orEmpty()

    /**
     * Lines to append to /etc/group so every id in [gids] has a name. Without
     * them bash and id print "cannot find name for group ID".
     */
    fun missingGroupLines(groupFile: String, gids: List<Int>): String {
        val known = groupFile.lineSequence().mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
        return gids.distinct().filter { it !in known }.joinToString("") { "android_$it:x:$it:\n" }
    }
}
