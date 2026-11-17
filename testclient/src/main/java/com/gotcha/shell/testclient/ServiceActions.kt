package com.gotcha.shell.testclient

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.gotcha.shell.IInstallCallback
import com.gotcha.shell.IShellService
import com.gotcha.shell.JobStatus
import com.gotcha.shell.RunRequest
import com.gotcha.shell.RunResult
import kotlin.concurrent.thread

/** The test client's actions against a bound [IShellService]; see TestActivity. */
class ServiceActions(private val service: IShellService, private val log: (String) -> Unit) {

    fun perform(action: String, intent: Intent) {
        when (action) {
            "info" -> info()
            "run" -> run(intent)
            "install" -> install()
            "repair" -> logResult(service.repair())
            "reset" -> service.reset().also { log("reset") }
            "job" -> job(intent)
            "import" -> import(intent)
            "export" -> export(intent)
            "session" -> SessionProbe(service, log).run()
            "resize" -> SessionProbe(service, log).resize(intent.getStringExtra("tui"))
            "session_cap" -> SessionProbe(service, log).cap()
            else -> log("unknown action $action")
        }
    }

    private fun info() = service.info.let {
        log("info: version=${it.interfaceVersion} ready=${it.rootfsReady} release=${it.rootfsRelease} " +
            "installing=${it.installing} dataBytes=${it.dataBytes} runningJobs=${it.runningJobs} " +
            "sessions=${it.sessionCount}/${it.maxSessions}")
    }

    private fun run(intent: Intent) {
        val t0 = SystemClock.elapsedRealtime()
        val r = service.run(request(intent))
        log("run: in ${SystemClock.elapsedRealtime() - t0} ms")
        logResult(r)
    }

    private fun import(intent: Intent) {
        val text = intent.getStringExtra("text") ?: "hello from the test client\n"
        logResult(service.importFile(pipeOf(text), intent.getStringExtra("path") ?: DEFAULT_PATH))
    }

    private fun export(intent: Intent) {
        val pfd = service.exportFile(intent.getStringExtra("path") ?: DEFAULT_PATH)
        if (pfd == null) {
            log("export: not found")
            return
        }
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        log("export: ${bytes.size} bytes\n${String(bytes).take(PREVIEW)}")
    }

    /** Builds a RunRequest from extras: cmd, cwd, env (string array), timeout, stdin (text). */
    private fun request(intent: Intent) = RunRequest().apply {
        cmd = intent.getStringExtra("cmd") ?: "echo hi"
        cwd = intent.getStringExtra("cwd")
        env = intent.getStringArrayExtra("env")
        timeoutSeconds = intent.getIntExtra("timeout", 0)
        stdin = intent.getStringExtra("stdin")?.let(::pipeOf)
    }

    private fun logResult(r: RunResult) {
        log("exit=${r.exitCode} timedOut=${r.timedOut} truncated=${r.truncated}")
        log("stdout:\n${r.stdout}")
        log("stderr:\n${r.stderr}")
    }

    /** A pipe whose read end yields [text], written from a helper thread. */
    private fun pipeOf(text: String): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        thread { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(text.toByteArray()) } }
        return read
    }

    private fun install() {
        var lastLogged = ""
        val error = service.install(object : IInstallCallback.Stub() {
            override fun onProgress(phase: String, done: Long, total: Long) {
                val percent = if (total > 0) done * PERCENT / total else -1
                val key = "$phase ${percent / PROGRESS_STEP}"
                if (key != lastLogged) {
                    lastLogged = key
                    log("progress: $phase $done/$total")
                }
            }
        })
        log("install: ${error ?: "ok"}")
    }

    /**
     * Starts a job and polls it to the end, printing output as it arrives.
     * Extra "kill_after" (ms) kills the job after that long.
     */
    private fun job(intent: Intent) {
        val id = service.startJob(request(intent))
        log("job: started $id")
        val killAfter = intent.getLongExtra("kill_after", -1)
        val t0 = SystemClock.elapsedRealtime()
        var outOffset = 0L
        var errOffset = 0L
        while (true) {
            val status = service.pollJob(id, outOffset, errOffset)
            if (status.stdout.isNotEmpty()) log("job out: ${status.stdout.trimEnd()}")
            if (status.stderr.isNotEmpty()) log("job err: ${status.stderr.trimEnd()}")
            val unchanged = status.stdoutOffset == outOffset && status.stderrOffset == errOffset
            outOffset = status.stdoutOffset
            errOffset = status.stderrOffset
            if (status.state != JobStatus.RUNNING && unchanged) {
                log("job: state=${status.state} exit=${status.exitCode} dropped=${status.outputDropped} " +
                    "after ${SystemClock.elapsedRealtime() - t0} ms")
                break
            }
            if (killAfter >= 0 && SystemClock.elapsedRealtime() - t0 > killAfter) {
                log("job: kill -> ${service.killJob(id)}")
            }
            Thread.sleep(POLL_MS)
        }
    }

    private companion object {
        const val POLL_MS = 500L
        const val DEFAULT_PATH = "/root/imported.txt"
        const val PREVIEW = 2000
        const val PERCENT = 100
        const val PROGRESS_STEP = 10
    }
}
