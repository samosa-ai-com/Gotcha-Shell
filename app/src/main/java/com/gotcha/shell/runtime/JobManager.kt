package com.gotcha.shell.runtime

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.gotcha.shell.JobStatus
import com.gotcha.shell.RunRequest
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Background commands. Output goes to files so a client can poll from byte
 * offsets. Jobs live in memory: after the companion restarts their ids are
 * reported as [JobStatus.UNKNOWN].
 */
class JobManager(
    private val runtime: ShellRuntime,
    private val dir: File,
    private val work: WorkTracker,
) {
    private class Job(val id: String, val pid: Int, val out: File, val err: File) {
        @Volatile var state = JobStatus.RUNNING
        @Volatile var exitCode = 0
        @Volatile var dropped = false
        @Volatile var killRequested = false
        val finishedAt get() = if (state == JobStatus.RUNNING) Long.MAX_VALUE else endedAt
        @Volatile var endedAt = 0L
    }

    private val jobs = LinkedHashMap<String, Job>()

    init {
        // Output of jobs from before a restart can no longer be polled.
        Rootfs.deleteTree(dir)
    }

    val runningCount: Int get() = synchronized(jobs) { jobs.values.count { it.state == JobStatus.RUNNING } }

    fun start(request: RunRequest): String {
        val options = ShellRuntime.Options(
            cwd = request.cwd?.let(RequestPolicy::checkGuestPath),
            env = RequestPolicy.checkEnv(request.env),
        )
        val timeoutSeconds = RequestPolicy.jobTimeout(request.timeoutSeconds)
        // Check the limit, spawn and register under one lock so concurrent
        // calls cannot exceed MAX_RUNNING.
        val (job, proc) = request.stdin.use { stdin ->
            synchronized(jobs) {
                check(runningCount < MAX_RUNNING) { "Too many running jobs (limit $MAX_RUNNING)" }
                val proc = runtime.spawn(listOf("/bin/sh", "-c", request.cmd), options.copy(stdinFd = stdin?.fd ?: -1))
                val id = UUID.randomUUID().toString()
                val jobDir = File(dir, id).apply { mkdirs() }
                val job = Job(id, proc.pid, File(jobDir, "stdout"), File(jobDir, "stderr"))
                prune()
                jobs[id] = job
                job to proc
            }
        }
        if (proc.fd1 >= 0) ParcelFileDescriptor.adoptFd(proc.fd1).close()
        work.begin()
        val copiers = listOf(
            copier(job, ParcelFileDescriptor.adoptFd(proc.fd2), job.out),
            copier(job, ParcelFileDescriptor.adoptFd(proc.fd3), job.err),
        )
        thread(name = "job-wait") {
            try {
                waitForJob(job, timeoutSeconds)
                copiers.forEach { it.join(DRAIN_MS) }
            } finally {
                work.end()
            }
        }
        return job.id
    }

    private fun waitForJob(job: Job, timeoutSeconds: Int) {
        val deadline = SystemClock.elapsedRealtime() + timeoutSeconds * MS_PER_S
        var exit = NativeSpawn.waitFor(job.pid, true)
        while (exit == NativeSpawn.STILL_RUNNING && SystemClock.elapsedRealtime() < deadline && !job.killRequested) {
            Thread.sleep(POLL_MS)
            exit = NativeSpawn.waitFor(job.pid, true)
        }
        val timedOut = exit == NativeSpawn.STILL_RUNNING && !job.killRequested
        if (exit == NativeSpawn.STILL_RUNNING) {
            NativeSpawn.kill(job.pid, SIGKILL)
            exit = NativeSpawn.waitFor(job.pid, false)
        }
        job.exitCode = exit
        job.endedAt = SystemClock.elapsedRealtime()
        job.state = when {
            job.killRequested -> JobStatus.KILLED
            timedOut -> JobStatus.TIMED_OUT
            else -> JobStatus.EXITED
        }
    }

    private fun copier(job: Job, source: ParcelFileDescriptor, target: File) = thread(name = "job-copy") {
        ParcelFileDescriptor.AutoCloseInputStream(source).use { input ->
            target.outputStream().use { output ->
                val buf = ByteArray(CHUNK)
                var written = 0L
                var n = readOrEof(input, buf)
                while (n >= 0) {
                    val room = (OUTPUT_CAP - written).coerceAtLeast(0).toInt()
                    if (n > room) job.dropped = true
                    if (room > 0) {
                        output.write(buf, 0, minOf(n, room))
                        output.flush()
                        written += minOf(n, room)
                    }
                    // Keep reading past the cap so the job never blocks on a full pipe.
                    n = readOrEof(input, buf)
                }
            }
        }
    }

    fun poll(id: String, stdoutOffset: Long, stderrOffset: Long): JobStatus {
        val job = synchronized(jobs) { jobs[id] }
            ?: return JobStatus().apply {
                state = JobStatus.UNKNOWN
                stdout = ""
                stderr = ""
            }
        // Read the state first: output read afterwards is then complete
        // whenever a finished state is reported.
        val state = job.state
        val (out, outNext) = readChunk(job.out, stdoutOffset)
        val (err, errNext) = readChunk(job.err, stderrOffset)
        return JobStatus().apply {
            this.state = state
            exitCode = job.exitCode
            stdout = out
            stderr = err
            this.stdoutOffset = outNext
            this.stderrOffset = errNext
            outputDropped = job.dropped
        }
    }

    fun kill(id: String): Boolean {
        val job = synchronized(jobs) { jobs[id] }?.takeIf { it.state == JobStatus.RUNNING } ?: return false
        job.killRequested = true
        NativeSpawn.kill(job.pid, SIGKILL)
        return true
    }

    fun killAll() {
        val ids = synchronized(jobs) { jobs.keys.toList() }
        ids.forEach(::kill)
    }

    /** Keeps at most [MAX_KEPT] finished jobs, dropping the oldest. */
    private fun prune() {
        val finished = jobs.values.filter { it.state != JobStatus.RUNNING }.sortedBy { it.finishedAt }
        finished.take((finished.size - MAX_KEPT).coerceAtLeast(0)).forEach {
            jobs.remove(it.id)
            Rootfs.deleteTree(File(dir, it.id))
        }
    }

    private companion object {
        const val MAX_RUNNING = 4
        const val MAX_KEPT = 16
        const val OUTPUT_CAP = 16L * 1024 * 1024
        const val POLL_CHUNK = 32 * 1024
        const val CHUNK = 8192
        const val MS_PER_S = 1000L
        const val POLL_MS = 200L
        const val DRAIN_MS = 2000L
        const val SIGKILL = 9

        fun readOrEof(input: InputStream, buf: ByteArray): Int = try {
            input.read(buf)
        } catch (_: IOException) {
            -1
        }

        /**
         * Up to [POLL_CHUNK] bytes from [offset], cut back to a whole UTF-8
         * character so a multi-byte character is never split across polls.
         */
        fun readChunk(file: File, offset: Long): Pair<String, Long> {
            if (!file.isFile || offset < 0 || offset >= file.length()) return "" to offset.coerceAtLeast(0)
            val bytes = RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buf = ByteArray(minOf(POLL_CHUNK.toLong(), raf.length() - offset).toInt())
                raf.readFully(buf)
                buf
            }
            val end = Utf8.completePrefixLength(bytes)
            return String(bytes, 0, end, Charsets.UTF_8) to offset + end
        }
    }
}
