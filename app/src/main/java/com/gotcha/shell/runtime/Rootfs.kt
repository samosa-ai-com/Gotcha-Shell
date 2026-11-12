package com.gotcha.shell.runtime

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Where the rootfs lives. The release marker is written last during install,
 * so a rootfs without it is incomplete and treated as absent.
 */
class Rootfs(private val filesDir: File) {
    val dir = File(filesDir, "rootfs")
    private val marker = File(filesDir, "rootfs-release")

    val release: String?
        get() = marker.takeIf { it.isFile }?.readText()?.trim()?.takeIf { dir.isDirectory && it.isNotEmpty() }

    val isReady: Boolean get() = release != null

    fun markReady(release: String) = marker.writeText(release)

    /** Deletes the rootfs and any leftovers from earlier installs or the spike. */
    fun delete() {
        marker.delete()
        filesDir.listFiles().orEmpty()
            .filter { it.name.startsWith("rootfs") }
            .forEach { deleteTree(it) }
        File(filesDir, "active-rootfs").delete()
    }

    companion object {
        /**
         * Deletes [root] without following symbolic links. The guest can
         * create links to any host path, and File.deleteRecursively would
         * follow a link to a directory and delete what it points at.
         */
        fun deleteTree(root: File) {
            val path = root.toPath()
            if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
            root.setWritable(true)
            Files.walkFileTree(
                path,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        // Directories unpacked read-only (0555) must be made
                        // writable before their entries can be removed.
                        dir.toFile().setWritable(true)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.deleteIfExists(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        Files.deleteIfExists(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        Files.deleteIfExists(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }
}
