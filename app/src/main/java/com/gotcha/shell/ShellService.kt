package com.gotcha.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.StorageStatsManager
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.os.storage.StorageManager
import com.gotcha.shell.runtime.CommandRunner
import com.gotcha.shell.runtime.FileTransfer
import com.gotcha.shell.runtime.JobManager
import com.gotcha.shell.runtime.Proot
import com.gotcha.shell.runtime.ProotInstaller
import com.gotcha.shell.runtime.PtySession
import com.gotcha.shell.runtime.PushedRuntimeSource
import com.gotcha.shell.runtime.Rootfs
import com.gotcha.shell.runtime.RootfsConfig
import com.gotcha.shell.runtime.RootfsInstaller
import com.gotcha.shell.runtime.RuntimeSource
import com.gotcha.shell.runtime.SessionRegistry
import com.gotcha.shell.runtime.ShellRuntime
import com.gotcha.shell.runtime.WorkTracker
import java.io.File
import java.io.IOException

/**
 * The bound service Gotcha talks to. The manifest requires the
 * com.gotcha.permission.SHELL signature permission, and every call also
 * passes [CallerCheck]. Add no method that skips [enforceCaller].
 */
class ShellService : Service() {
    private lateinit var callerCheck: CallerCheck
    private lateinit var rootfs: Rootfs
    private lateinit var proot: Proot
    /**
     * Prefers a bundle Gotcha pushed over Binder, falling back to asking the
     * backend directly. Gotcha has the Samosa session and this app does not
     * (docs/air-backend-requirement.md).
     */
    private val runtimeSource =
        PushedRuntimeSource(RuntimeSource.backend(BuildConfig.BACKEND_BASE_URL))
    private lateinit var prootRuntime: ProotInstaller
    private lateinit var runtime: ShellRuntime
    private lateinit var runner: CommandRunner
    private lateinit var installer: RootfsInstaller
    private lateinit var jobs: JobManager
    private lateinit var files: FileTransfer
    private lateinit var work: WorkTracker
    private val sessions = SessionRegistry<PtySession>()

    /** True between [enterForeground] and [leaveForeground]. */
    @Volatile private var foreground = false

    override fun onCreate() {
        super.onCreate()
        callerCheck = CallerCheck(packageManager)
        rootfs = Rootfs(filesDir)
        // A debug build made with -PbundleProot=true carries PRoot in the
        // APK for offline work; a release build never does, so this is null
        // and the runtime is the downloaded one (docs/licensing.md).
        proot = Proot(filesDir, File(applicationInfo.nativeLibraryDir).takeIf { BuildConfig.BUNDLED_PROOT })
        prootRuntime = ProotInstaller(proot, cacheDir, runtimeSource)
        runtime = ShellRuntime(this, rootfs, proot)
        runner = CommandRunner(runtime)
        installer = RootfsInstaller(rootfs, cacheDir, runtime::dnsServers)
        val handler = Handler(Looper.getMainLooper())
        work = WorkTracker(
            onBusy = ::enterForeground,
            onIdle = ::leaveForeground,
            scheduler = { delayMs, task ->
                handler.postDelayed(task, delayMs)
                val cancel: () -> Unit = { handler.removeCallbacks(task) }
                cancel
            },
        )
        jobs = JobManager(runtime, File(noBackupFilesDir, "jobs"), work)
        files = FileTransfer(runtime, runner)
    }

    override fun onBind(intent: Intent): IBinder = binder

    // Started only by enterForeground, so that work survives the client
    // unbinding. Not restarted after a kill: jobs are gone with the process.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    private fun enforceCaller() = callerCheck.enforce(Binder.getCallingUid())

    private val binder = object : IShellService.Stub() {
        override fun getInfo(): ShellInfo {
            enforceCaller()
            return ShellInfo().apply {
                interfaceVersion = INTERFACE_VERSION
                rootfsRelease = rootfs.release
                rootfsReady = rootfsRelease != null
                installing = installer.isInstalling
                dataBytes = dataBytes()
                runningJobs = jobs.runningCount
                sessionCount = sessions.count
                maxSessions = sessions.max
                runtimeVersion = proot.version
                runtimeReady = runtimeVersion != null
                runtimeInstalling = prootRuntime.isInstalling
            }
        }

        override fun run(request: RunRequest): RunResult {
            enforceCaller()
            return work.around {
                ensureRuntime()
                runner.run(request)
            }
        }

        override fun openSession(rows: Int, cols: Int): ParcelFileDescriptor {
            enforceCaller()
            return openPtySession(rows, cols).second
        }

        override fun openSessionHandle(rows: Int, cols: Int): SessionHandle {
            enforceCaller()
            val (id, socket) = openPtySession(rows, cols)
            return SessionHandle().apply {
                sessionId = id
                this.socket = socket
            }
        }

        override fun resizeSession(sessionId: String, rows: Int, cols: Int): Boolean {
            enforceCaller()
            return sessions.resize(sessionId, rows, cols)
        }

        override fun closeSession(sessionId: String): Boolean {
            enforceCaller()
            return sessions.close(sessionId)
        }

        override fun install(callback: IInstallCallback?): String? {
            enforceCaller()
            return work.around {
                try {
                    // The runtime has to exist before a rootfs is any use, and
                    // this is what makes an old Gotcha's "Install Linux"
                    // button do the whole job.
                    ensureRuntime()
                    // A session must not outlive the rootfs it runs in.
                    sessions.closeAll()
                    jobs.killAll()
                    installer.install { phase, done, total ->
                        // A client that went away must not stop the install.
                        try {
                            callback?.onProgress(phase, done, total)
                        } catch (_: RemoteException) {
                            Unit
                        }
                    }
                    null
                } catch (e: IOException) {
                    "Install failed: ${e.message}"
                } catch (e: IllegalStateException) {
                    "Install failed: ${e.message}"
                }
            }
        }

        override fun repair(): RunResult {
            enforceCaller()
            check(rootfs.isReady) { "No rootfs installed" }
            return work.around {
                ensureRuntime()
                RootfsConfig.apply(rootfs.dir, runtime.dnsServers())
                runner.execute(
                    listOf("/bin/sh", "-c", "dpkg --configure -a && apt-get -f install -y"),
                    ShellRuntime.Options(env = listOf("DEBIAN_FRONTEND=noninteractive")),
                    REPAIR_TIMEOUT_S,
                )
            }
        }

        override fun reset() {
            enforceCaller()
            check(!installer.isInstalling) { "Install in progress" }
            sessions.closeAll()
            jobs.killAll()
            rootfs.delete()
        }

        override fun startJob(request: RunRequest): String {
            enforceCaller()
            ensureRuntime()
            return jobs.start(request)
        }

        override fun pollJob(jobId: String, stdoutOffset: Long, stderrOffset: Long): JobStatus {
            enforceCaller()
            return jobs.poll(jobId, stdoutOffset, stderrOffset)
        }

        override fun killJob(jobId: String): Boolean {
            enforceCaller()
            return jobs.kill(jobId)
        }

        override fun importFile(source: ParcelFileDescriptor, guestPath: String): RunResult {
            enforceCaller()
            return work.around {
                ensureRuntime()
                files.import(source, guestPath)
            }
        }

        override fun exportFile(guestPath: String): ParcelFileDescriptor? {
            enforceCaller()
            // The rootfs lives inside the runtime's mounts; exporting from an
            // uninstalled runtime would fail with a less obvious error.
            return work.around {
                ensureRuntime()
                files.export(guestPath)
            }
        }

        override fun installRuntime(callback: IInstallCallback?): String? {
            enforceCaller()
            return work.around {
                try {
                    prootRuntime.install { phase, done, total ->
                        onRuntimeProgress(phase, done, total)
                        // A client that went away must not stop the install.
                        try {
                            callback?.onProgress(phase, done, total)
                        } catch (_: RemoteException) {
                            Unit
                        }
                    }
                    null
                } catch (e: IOException) {
                    "Runtime install failed: ${e.message}"
                } catch (e: IllegalStateException) {
                    "Runtime install failed: ${e.message}"
                } finally {
                    restoreNotification()
                }
            }
        }

        override fun offerRuntime(version: String, url: String, sha256: String) {
            enforceCaller()
            // RuntimeBundle validates HTTPS and the checksum's shape, so a bad
            // answer fails here rather than at some later, odder failure.
            runtimeSource.offer(version, url, sha256)
        }
    }

    /**
     * Opens a session under the cap. work.begin() is paired with exactly one
     * work.end(): from the session's onClose, or here when no session starts.
     */
    private fun openPtySession(rows: Int, cols: Int): Pair<String, ParcelFileDescriptor> {
        // Before work.begin(): a failed download must not leak a work token.
        ensureRuntime()
        work.begin()
        var started = false
        try {
            val (id, opened) = sessions.open { _, onEnded ->
                val opened = PtySession.open(runtime, rows, cols) {
                    onEnded()
                    work.end()
                }
                started = true
                opened.session to opened
            }
            return id to opened.socket
        } finally {
            if (!started) work.end()
        }
    }

    private fun dataBytes(): Long = try {
        val stats = getSystemService(StorageStatsManager::class.java)
            .queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, Process.myUserHandle())
        stats.dataBytes + stats.cacheBytes
    } catch (_: IOException) {
        -1
    }

    /**
     * Makes sure the Linux runtime is there, fetching it if not. PRoot is not
     * part of this APK (docs/licensing.md) and a client speaking interface
     * version 3 or earlier does not know to ask for it, so every entry point
     * that needs it installs it first. It is about 250 KB, so this is a short
     * wait, not the rootfs download.
     *
     * It runs inside [WorkTracker.around] so the service is in the foreground
     * and the download gets the progress notification even when the caller
     * (startJob, openSession) has not begun its own unit of work yet.
     */
    private fun ensureRuntime() {
        if (proot.isReady) return
        try {
            work.around { prootRuntime.install(::onRuntimeProgress) }
        } catch (e: IOException) {
            error("Could not install the Linux runtime: ${e.message}")
        } catch (e: IllegalStateException) {
            error("Could not install the Linux runtime: ${e.message}")
        } finally {
            restoreNotification()
        }
    }

    /**
     * Shows the runtime download in the ongoing notification. Only updates an
     * existing foreground notification: without one there is nothing the user
     * is waiting on, and a free-standing notification would outlive the work.
     */
    private fun onRuntimeProgress(phase: String, done: Long, total: Long) {
        if (!foreground) return
        val text = when (phase) {
            ProotInstaller.PHASE_DOWNLOAD -> getString(R.string.notification_runtime_download)
            ProotInstaller.PHASE_VERIFY -> getString(R.string.notification_runtime_verify)
            ProotInstaller.PHASE_INSTALL -> getString(R.string.notification_runtime_install)
            else -> return
        }
        val percent = if (total > 0) ((done * PROGRESS_MAX) / total).toInt().coerceIn(0, PROGRESS_MAX) else null
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(text, percent, busy = true))
    }

    /** Puts the notification back to its normal text after a runtime install. */
    private fun restoreNotification() {
        if (!foreground) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(getString(R.string.notification_running), null))
    }

    private fun enterForeground() {
        // Started as well as bound, so unbinding does not destroy the service
        // while work runs. Target 28 may start a foreground service from the
        // background; startForeground follows at once, as required.
        startForegroundService(Intent(this, ShellService::class.java))
        foreground = true
        startForeground(NOTIFICATION_ID, notification(getString(R.string.notification_running), null))
    }

    private fun leaveForeground() {
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** [percent] non-null draws a determinate bar; [busy] draws an indeterminate one. */
    private fun notification(text: String, percent: Int?, busy: Boolean = false): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle(text)
            .setOngoing(true)
        when {
            percent != null -> builder.setProgress(PROGRESS_MAX, percent, false)
            busy -> builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        const val INTERFACE_VERSION = 6
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL = "shell"
        private const val REPAIR_TIMEOUT_S = 60 * 60
        private const val PROGRESS_MAX = 100
    }
}
