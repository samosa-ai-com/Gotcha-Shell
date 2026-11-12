package com.gotcha.shell.testclient

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import com.gotcha.shell.IShellService
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * Debug-only client for exercising ShellService, driven from adb so no taps
 * are needed:
 *
 *   adb shell am start -S -n com.gotcha.shell.testclient/.TestActivity \
 *       --es action run --es cmd 'echo hi' --ei timeout 30
 *
 * Optional "delay" (long, ms) waits before binding.
 * Actions: info, run (cmd, timeout, fg), install (release), fg (on: boolean),
 * session (measures keystroke echo latency). Results go to the screen and to
 * logcat under the tag ShellTest.
 */
class TestActivity : Activity() {
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        output = TextView(this).apply { setTextIsSelectable(true) }
        setContentView(ScrollView(this).apply { addView(output) })
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        runOnUiThread { output.append(line + "\n") }
    }

    private fun handle(intent: Intent) {
        // "delay" (ms) postpones the bind, so the test can move this app to
        // the background first and check how the companion starts then.
        val delay = intent.getLongExtra("delay", 0)
        if (delay > 0) {
            output.postDelayed({ bind(intent) }, delay)
        } else {
            bind(intent)
        }
    }

    private fun bind(intent: Intent) {
        val action = intent.getStringExtra("action") ?: "info"
        val started = SystemClock.elapsedRealtime()
        val bindIntent = Intent().setComponent(ComponentName("com.gotcha.shell", "com.gotcha.shell.ShellService"))
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                log("bound in ${SystemClock.elapsedRealtime() - started} ms")
                val service = IShellService.Stub.asInterface(binder)
                thread {
                    try {
                        perform(service, action, intent)
                    } catch (e: SecurityException) {
                        log("SecurityException: ${e.message}")
                    } catch (e: android.os.RemoteException) {
                        log("error: $e")
                    } catch (e: java.io.IOException) {
                        log("error: $e")
                    }
                    log("done: $action")
                    runOnUiThread { unbindService(this) }
                }
            }

            override fun onServiceDisconnected(name: ComponentName) = log("service disconnected")
        }
        try {
            val ok = bindService(bindIntent, connection, BIND_AUTO_CREATE)
            log("bindService($action) returned $ok")
        } catch (e: SecurityException) {
            log("bindService SecurityException: ${e.message}")
        }
    }

    private fun perform(service: IShellService, action: String, intent: Intent) {
        when (action) {
            "info" -> service.info.let {
                log("info: version=${it.interfaceVersion} ready=${it.rootfsReady} release=${it.rootfsRelease}")
            }
            "run" -> {
                // The service is destroyed on unbind, so foreground state has
                // to be set within the same binding as the command.
                val fg = intent.getBooleanExtra("fg", false)
                if (fg) service.spikeSetForeground(true).also { log("fg on") }
                val t0 = SystemClock.elapsedRealtime()
                val cmd = intent.getStringExtra("cmd") ?: "echo hi"
                val r = service.run(cmd, intent.getIntExtra("timeout", DEFAULT_TIMEOUT_S))
                if (fg) service.spikeSetForeground(false)
                log("run: exit=${r.exitCode} timedOut=${r.timedOut} truncated=${r.truncated} " +
                    "in ${SystemClock.elapsedRealtime() - t0} ms")
                log("stdout:\n${r.stdout}")
                log("stderr:\n${r.stderr}")
            }
            "install" -> log(service.spikeInstallRootfs(intent.getStringExtra("release") ?: "24.04"))
            "fg" -> service.spikeSetForeground(intent.getBooleanExtra("on", true)).also { log("fg set") }
            "session" -> session(service)
            else -> log("unknown action $action")
        }
    }

    /** Opens a pty session and times single keystrokes until bash echoes them. */
    private fun session(service: IShellService) {
        val pfd = service.openSession(ROWS, COLS)
        val input = ParcelFileDescriptor.AutoCloseInputStream(pfd.dup())
        val out = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        // Wait for a prompt, then type.
        log("prompt: " + readUntil(input) { it.contains("# ") || it.contains("$ ") }.takeLast(PROMPT_TAIL))
        val samples = (1..KEYSTROKES).map {
            val t0 = System.nanoTime()
            out.write('x'.code)
            out.flush()
            readUntil(input) { it.contains('x') }
            (System.nanoTime() - t0) / NANOS_PER_MS
        }.sorted()
        log("echo latency ms: min=${samples.first()} median=${samples[samples.size / 2]} max=${samples.last()}")
        out.write("\u0015echo session-ok; exit\n".toByteArray())
        out.flush()
        log("tail: " + readUntil(input) { it.contains("session-ok\r\n") }.takeLast(PROMPT_TAIL))
        out.close()
        input.close()
    }

    private fun readUntil(input: InputStream, done: (String) -> Boolean): String {
        val seen = StringBuilder()
        val buf = ByteArray(BUFFER)
        while (!done(seen.toString())) {
            val n = input.read(buf)
            if (n < 0) break
            seen.append(String(buf, 0, n))
        }
        return seen.toString()
    }

    private companion object {
        const val TAG = "ShellTest"
        const val DEFAULT_TIMEOUT_S = 30
        const val ROWS = 24
        const val COLS = 80
        const val KEYSTROKES = 20
        const val NANOS_PER_MS = 1_000_000L
        const val BUFFER = 4096
        const val PROMPT_TAIL = 80
    }
}
