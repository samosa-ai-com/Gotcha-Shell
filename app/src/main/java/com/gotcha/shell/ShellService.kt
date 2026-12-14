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
import com.gotcha.shell.runtime.PtySession
import com.gotcha.shell.runtime.Rootfs
import com.gotcha.shell.runtime.RootfsConfig
import com.gotcha.shell.runtime.RootfsInstaller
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
        // PRoot ships in the APK, in the app's native library directory.
        proot = Proot(filesDir, File(applicationInfo.nativeLibraryDir))
        // Older builds downloaded PRoot into filesDir instead; remove that
        // copy once, off the main thread. Best effort: it must never fail
        // the start, and it touches only the old download paths.
        Thread(
            { runCatching { proot.removeDownloadedCopy() } },
            "remove-downloaded-proot",
        ).apply {
            isDaemon = true
            start()
        }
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
                runtimeReady = proot.isReady
                runtimeInstalling = false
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
            // The runtime ships in the APK, so there is nothing to install.
            // Kept because Gotcha calls it and interface methods are
            // positional; a missing method would shift every call after it.
            return if (proot.isReady) {
                null
            } else {
                "The Linux runtime is missing from this APK; reinstall the app"
            }
        }

        override fun offerRuntime(version: String, url: String, sha256: String) {
            enforceCaller()
            // No-op: PRoot ships in the APK, so there is nothing to offer.
            // Released Gotcha versions still call this before the first
            // command that needs the runtime, and the method must stay:
            // interface methods are called by position, so removing one would
            // shift every method after it.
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
     * Makes sure the Linux runtime is there. It ships in the APK, so this is
     * only a sanity check: a build without it is broken, and there is
     * nothing to download any more.
     */
    private fun ensureRuntime() {
        check(proot.isReady) { "The Linux runtime is missing from this APK; reinstall the app" }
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
