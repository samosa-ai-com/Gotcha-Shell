package com.gotcha.shell.testclient

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import com.gotcha.shell.IShellService
import kotlin.concurrent.thread

/**
 * Debug-only client for exercising ShellService, driven from adb so no taps
 * are needed:
 *
 *   adb shell am start -S -n com.gotcha.shell.testclient/.TestActivity \
 *       --es action run --es cmd 'echo hi' --ei timeout 30
 *
 * Optional "delay" (long, ms) waits before binding.
 * Actions: info; run and job (cmd, cwd, env as --esa, timeout, stdin; job
 * also kill_after); install; repair; reset; import (path, text);
 * export (path); session (measures keystroke echo latency); resize
 * (stty size, resize, stty size; optional tui, e.g. vim or htop);
 * session_hold (opens one and keeps it, hold_ms; kill this process to test cleanup);
 * session_cap (opens sessions to the cap, frees one, opens again). Results go to
 * the screen and to logcat under the tag ShellTest.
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
                        ServiceActions(service, ::log).perform(action, intent)
                    } catch (e: SecurityException) {
                        log("SecurityException: ${e.message}")
                    } catch (e: IllegalStateException) {
                        log("IllegalStateException: ${e.message}")
                    } catch (e: IllegalArgumentException) {
                        log("IllegalArgumentException: ${e.message}")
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

    private companion object {
        const val TAG = "ShellTest"
    }
}
