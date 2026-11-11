package com.gotcha.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.gotcha.shell.runtime.CommandRunner
import com.gotcha.shell.runtime.PtySession
import com.gotcha.shell.runtime.ShellRuntime
import com.gotcha.shell.runtime.SpikeRootfsInstaller

/**
 * The bound service Gotcha talks to. The manifest requires the
 * com.gotcha.permission.SHELL signature permission, and every call also
 * passes [CallerCheck]. Add no method that skips [enforceCaller].
 */
class ShellService : Service() {
    private lateinit var callerCheck: CallerCheck
    private lateinit var runtime: ShellRuntime
    private lateinit var runner: CommandRunner
    private lateinit var installer: SpikeRootfsInstaller

    override fun onCreate() {
        super.onCreate()
        callerCheck = CallerCheck(packageManager)
        runtime = ShellRuntime(this)
        runner = CommandRunner(runtime)
        installer = SpikeRootfsInstaller(runtime, cacheDir)
    }

    override fun onBind(intent: Intent): IBinder = binder

    private fun enforceCaller() = callerCheck.enforce(Binder.getCallingUid())

    private val binder = object : IShellService.Stub() {
        override fun getInfo(): ShellInfo {
            enforceCaller()
            return ShellInfo().apply {
                interfaceVersion = INTERFACE_VERSION
                rootfsRelease = runtime.activeRelease
                rootfsReady = rootfsRelease != null
            }
        }

        override fun run(cmd: String, timeoutSeconds: Int): RunResult {
            enforceCaller()
            return runner.run(cmd, timeoutSeconds)
        }

        override fun openSession(rows: Int, cols: Int): ParcelFileDescriptor {
            enforceCaller()
            return PtySession.open(runtime, rows, cols)
        }

        override fun spikeInstallRootfs(release: String): String {
            enforceCaller()
            return runCatching { installer.install(release) }.getOrElse { "failed: $it" }
        }

        override fun spikeSetForeground(foreground: Boolean) {
            enforceCaller()
            if (foreground) {
                // A bound service may call startForeground without being
                // started; this keeps the process in the foreground state.
                startForeground(NOTIFICATION_ID, notification())
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle(getString(R.string.notification_running))
            .setOngoing(true)
            .build()
    }

    companion object {
        const val INTERFACE_VERSION = 1
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL = "shell"
    }
}
