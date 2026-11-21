# Gotcha Shell: companion app plan

Status: draft, 2026-11-11. Phase 0 spike built and run on one phone on
2026-11-12; results in [spike-results.md](spike-results.md). Phase 1 built
on 2026-11-12 and its done condition met on the same phone: as a job, with
the phone on the home screen, `apt-get install python3 ffmpeg` finished in
26 minutes, then `python3 -c` and `ffmpeg -version` ran through `run`.
Interface notes for Gotcha: [interface.md](interface.md).

Access and distribution were decided on 2026-11-14: the shell is for Pro
subscribers only, Gotcha does the Pro check, Gotcha downloads and installs
the companion, and the companion has no launcher icon. See "Pro access" and
"Distribution".

## Goal

Give Gotcha a full Linux shell without depending on Termux, in a way that the
shell cannot modify Gotcha: not its settings, chats, memory (Second Brain) or
tool state.

## Why a separate app

Two facts rule out building the shell into Gotcha itself (the approach
[Mobile-Harness](https://github.com/techjarves/Mobile-Harness) takes):

- **No isolation.** A shell inside Gotcha runs with Gotcha's Android user ID.
  PRoot only rewrites file paths; it is not a security boundary. Any command
  could read or change Gotcha's private data.
- **Wrong Android target.** Apps that target Android 10 or later may not
  execute files from their own storage, which is where the Linux programs
  live. Mobile-Harness targets 28 to get around this. Gotcha targets 34 and
  depends on it.

A separate app has its own user ID, so Android's sandbox keeps it out of
Gotcha's data, and it can target 28 while Gotcha stays at 34.

## Architecture

```
Gotcha (com.gotcha, targetSdk 34)          Gotcha Shell (com.gotcha.shell, targetSdk 28)
 ├─ ShellBackend interface                  ├─ ShellService (bound, signature-protected)
 │   ├─ CompanionShellBackend  ── Binder ──►│   ├─ session manager (run-once, jobs, pty)
 │   └─ TermuxShellBackend (fallback)       │   ├─ PRoot launcher (libproot.so)
 ├─ Pro check (Samosa tier)                 │   └─ rootfs installer (Ubuntu arm64)
 ├─ downloads and installs the companion    └─ no launcher icon
 └─ terminal screen
```

The companion lives in its own repository (`samosa-ai-com/Gotcha-Shell`). It has
its own version numbers, tags, releases and CI, and its NDK build and
third-party sources stay out of Gotcha's repository. The Binder interface
(AIDL) files are owned by the companion repository and copied into Gotcha; a
CI check in Gotcha compares their hash against the pinned companion version.

## Access rules

These make the companion usable only by Gotcha.

1. **Signature permission.** Both apps declare
   `com.gotcha.permission.SHELL` with `protectionLevel="signature"`. Declaring
   it in both avoids Android's install-order problem. Both apps are signed
   with the same release key.
2. **Caller check on every call.** The service requires the permission, and
   each Binder call also checks that the caller is package `com.gotcha` with a
   signing certificate matching a SHA-256 pinned in the companion. Debug
   builds also accept the debug certificate; release builds do not.
   Gotcha does the same in reverse: before binding, it checks that the
   installed `com.gotcha.shell` carries the expected certificate, so an
   impostor app with that package name never receives commands or files.
3. **No other entry points.** Receivers and providers are not exported; no
   deep links. The companion declares no launcher activity, so it has no
   icon in the app drawer (decided 2026-11-14). Android adds a
   system-generated icon only for an app that declares a launcher activity
   and requests permissions, then disables that activity; an app that never
   declares one gets none. The companion still appears in Settings → Apps,
   which is where it is uninstalled if Gotcha is already gone. Launchers
   from phone makers may differ, so this is checked on a phone.
4. **No `sharedUserId`.** Sharing a user ID would merge the two sandboxes.
5. **One-way interface.** Gotcha calls the shell. The shell has no call that
   writes to Gotcha.
6. **No storage permission, ever.** Gotcha's memory and chat assets live in
   `/storage/emulated/0/Gotcha/`. A companion with storage permission could
   rewrite them. Files cross only as file descriptors that Gotcha hands over.
   The cost: the shell cannot browse `/sdcard`.
7. **Only `INTERNET`** (for `apt`, `pip`, `npm`) and `ACCESS_NETWORK_STATE`
   (to read the active network's DNS servers), plus what a foreground
   service needs.

### The agent is also a path

Android's sandbox stops the shell from touching Gotcha's files. It does not
stop text. Gotcha's agent reads shell output, and the agent has tools that
change settings and memory. So:

- Shell output is wrapped and labelled as untrusted data in the prompt.
- In a turn that has consumed shell output, tools that modify Gotcha
  (settings, memory, scheduled tasks) ask the user for confirmation.

## Binder interface (v1)

| Call | Purpose |
|---|---|
| `getInfo()` | interface version, rootfs version, disk use, ready state |
| `install(progressCb)` / `repair()` | download and verify the rootfs |
| `run(cmd, cwd, env, timeout, stdinFd) → result` | run-once command |
| `startJob` / `pollJob` / `killJob` | background jobs |
| `openSession(rows, cols) → socket` / `resize` | interactive terminal |
| `importFile(fd, guestPath)` / `exportFile(guestPath) → fd` | file transfer |
| `reset()` | wipe the rootfs |

- The pty stays inside the companion. Gotcha gets one end of a socket pair
  and the companion relays bytes. Passing the pty device itself between apps
  may be denied by SELinux.
- The companion enforces timeouts, a session cap and the 32 KB output cap.
- Gotcha's command deny-list sits in Gotcha's backend layer, shared by both
  backends.

## Runtime

- Based on Mobile-Harness (MIT, with attribution): PRoot built from source
  with CMake, executables packaged as `lib*.so` with
  `useLegacyPackaging = true`, `pocket_spawn.c` for the pty. NDK 28, 16 KB
  page alignment.
- PRoot flags: `-0`, `--link2symlink` (`dpkg` needs hard links), binds for
  `/dev`, `/proc`, `/sys`, a workspace and an exchange folder. No
  `/system`, `/vendor` or `/apex` until a tool needs them.
- Rootfs: Ubuntu arm64, zstd tarball, downloaded on first use, checked
  against a SHA-256 in a signed manifest. Ubuntu 24.04: the spike ran 20.04,
  22.04 and 24.04 under PRoot without problems.
- DNS: `resolv.conf` is written from the phone's active network before
  every spawn (only when it changed), with 1.1.1.1 and 8.8.8.8 as the
  fallback when no network reports servers.
- Jobs, and any `run` that may take long, run under a foreground service.
  Without it the spike's `apt install` was killed after about 7 minutes in
  the background, taking the whole companion process with it.
- Licences: PRoot GPL-2.0, talloc LGPL-3.0, libandroid-shmem BSD-3. They are
  not part of the app's own code and, after the conversion in
  [implementation-plan-closed-source.md](implementation-plan-closed-source.md),
  not in the APK: the runtime is downloaded and runs as a separate process.
  See [licensing.md](licensing.md).

## Changes in Gotcha

- `ShellBackend` interface. `TermuxTool` becomes `TermuxShellBackend`;
  `CompanionShellBackend` is new and preferred when the companion is
  installed. `run_termux_command` becomes `run_shell`, keeping the old name
  as an alias.
- Call sites: `AgentEngine`, `ToolExecutor`, `DeviceCapabilities`,
  `FfmpegCommand`, `MediaConvertTool`, `TermuxFileBridge`, the permissions
  UI, and the five `termux_*` skill files.
- `<queries>` entry for `com.gotcha.shell` in the manifest.
- Settings → Linux shell: install, status, disk use, Repair, Reset,
  Uninstall. The Termux setup page stays as a fallback section until the
  Termux backend is removed.
- Gotcha checks the Pro tier before it uses the companion (see "Pro
  access").
- Gotcha downloads and installs the companion for Pro users (see
  "Distribution"). It refuses an incompatible interface version, and
  detects a wiped rootfs (the user cleared the companion's data) and offers
  to reinstall.
- Terminal screen built on Termux's Apache-2.0 `terminal-emulator` and
  `terminal-view` libraries.

## Pro access

Decided 2026-11-14.

The shell is for accounts on the `pro` or `influencer` tier of Samosa AI
("Pro" below means either). The chat provider
does not matter: a Pro user on a custom provider keeps the shell, as long
as they are signed in to Samosa.

- **Gotcha does the check; the companion does none.** Gotcha reads the tier
  from the Samosa account and does not bind to the companion without it.
  The companion keeps answering any correctly signed Gotcha. A signed
  licence that the companion verifies itself was considered and set aside
  as more than is needed now; it would be an additive change to the Binder
  interface.
- **What that leaves open.** The rule lives only in Gotcha's code. Someone
  who rebuilds both apps under their own key gets a shell without paying.
  Accepted.
- **Offline.** Gotcha remembers the last confirmed tier. It checks again
  when it is online and the last check is more than 24 hours old. After 72
  hours without a successful check the shell is off until the next one.
- **When Pro ends.** The backend keeps the tier until the end of the paid
  period, then moves the account to `free`. Gotcha then stops calling the
  companion and stops offering the shell tools to the model. Commands
  already running finish. The Linux system and its files are kept, and
  Reset and Uninstall stay available.
- **`pro` and `influencer`.** Influencer carries Pro's features.
  `premium` does not include the shell today.
- **No device limit.**
- **Depends on** refresh-token support in Gotcha
  (`Gotcha/docs/samosa-token-refresh-plan.md`): the daily check needs a
  session that survives the backend's 30-minute access tokens.

## Distribution

Decided 2026-11-13, changed 2026-11-14 and 2026-11-20.

- **The companion is private.** This repository stays private and the APK
  is not published anywhere public: not in Gotcha's APK, not on a public
  release page, not in `update.json`.
- **Gotcha installs it for Pro users.** This replaces the earlier decision
  that Gotcha never downloads the companion.
  1. Each release is a signed APK attached to a release in this private
     repository.
  2. The Samosa backend holds a read-only GitHub token for this repository.
     The token never reaches a phone.
  3. Gotcha asks the backend for the companion with the user's Samosa
     session. The backend checks the tier and returns a temporary
     download link, the version and the SHA-256.
  4. Gotcha downloads the file, checks the SHA-256 and that the APK is
     signed with Gotcha's own key, and hands it to Android's installer.
- **One confirmation is unavoidable.** Android shows its install dialog on
  the first install, and before that a one-time "allow this app to install
  apps" switch. Updates prompt again: an update without a prompt needs the
  installed app to target a recent Android version, and the companion
  targets 28.
- **The backend endpoint does not exist yet.** It is specified for the
  backend's owner. Until it is live, testers install the APK by hand and
  Gotcha uses the companion when it finds it.
- **Secrecy is not the protection.** Anyone who has the APK can decompile
  it. What stops other apps using the service is the signature permission
  and the caller certificate check.
- **Licences.** Changed 2026-11-20: no GPL or LGPL binary ships in the APK.
  PRoot (GPL-2.0), talloc (LGPL-3.0) and libandroid-shmem (BSD-3) are
  downloaded on first use from a separate repository that holds their
  corresponding source, and run as a separate process. The companion's own
  code is proprietary; the root `LICENSE` is no longer AGPL-3.0. The rule and
  its reasons are in [licensing.md](licensing.md) and the conversion is in
  [implementation-plan-closed-source.md](implementation-plan-closed-source.md).
- **The Linux runtime is a second download.** About 250 KB, owned by the
  companion and separate from the rootfs. `gotcha-proot-dist` is private
  while the change is built and becomes public at release, so the Samosa
  backend holds the read-only GitHub token and gives Gotcha a temporary
  download URL; no token reaches a phone. The companion downloads it, checks
  the SHA-256 compiled into its APK, and shows progress in its notification;
  Gotcha mirrors that progress in Settings ▸ Linux shell. Contract:
  [air-backend-requirement.md](air-backend-requirement.md).

## Phases

Order matters: the companion spike comes first because all the feasibility
risk is there, and its results shape the interface.

| Phase | What is built | Done when |
|---|---|---|
| 0. Spike (about 1 week) | Companion with PRoot, a small rootfs, the bound service, and a test client signed with the same key | The spike questions below are answered on both test phones |
| 1. Runtime | Rootfs install and repair, `run`, jobs, file transfer | `apt install python3 ffmpeg` and `python3 -c` work through the test client |
| 2. Gotcha refactor | `ShellBackend` with Termux only; no behaviour change. Can overlap the end of phase 1 | Existing Termux tests pass unchanged |
| 3. Integration | `CompanionShellBackend`, settings page, skills, untrusted-output handling; a signed private release of the companion | Termux tool tests pass against the companion |
| 4. Terminal screen | Interactive pty in Gotcha | vim and htop render; resize works; session survives rotation |
| 5. Hardening | Caller-check audit, limits, crash recovery, docs | Security review and the tests below pass |
| 6. Pro access | Refresh tokens in Gotcha; Pro check with the offline rule; companion without a launcher icon; Pro-only download and install from Gotcha | A Pro account installs and uses the shell from Gotcha; a free account is offered neither |
| 7. Rollout | Companion is the default; the Termux backend is removed | Gotcha no longer needs Termux anywhere |

### Questions the spike must answer

1. Does a bind from Gotcha start the companion on MIUI without the user
   enabling Autostart? If not, what guided step is needed?
2. Do Ubuntu 22.04 and 24.04 run under PRoot on both phones, or do newer
   glibc system calls hit Android's filter? Fall back to 20.04 if so.
3. How quickly does Android's phantom process killer end a long `apt` or
   `npm` run, with and without the foreground service?
4. Does the socket-pair pty relay work with acceptable latency?
5. Does an app signed with a different key get `SecurityException`?

## Tests

- **Isolation:** from the shell, `ls /data/data/com.gotcha`,
  `/proc/<gotcha pid>/root`, and `/storage/emulated/0/Gotcha` all fail.
- **Access:** a differently signed app that declares the permission cannot
  bind. A debug Gotcha cannot use a release companion.
- **Integrity:** a tampered rootfs tarball and a companion APK with the wrong
  sha256 are both rejected.
- **Robustness:** companion killed mid-command; disk full; companion data
  cleared; companion older than Gotcha expects.
- **Injection:** shell output containing instructions does not cause a
  settings or memory change without confirmation.

## Known limits and risks

- **Process kills.** Android 12 and later end child processes of background
  apps beyond a system limit. Long builds can die with signal 9. The
  foreground service reduces this; there is no full fix without ADB.
- **Speed.** PRoot intercepts every system call, so package installs and
  compiles are slower than in Termux.
- **Updates always prompt.** Silent updates need a recent target; the
  companion targets 28. Installing may show an "app built for an older
  version of Android" warning.
- **Target 28 has a limited life.** The minimum installable target rises
  with each Android release (23 on Android 14, 24 on Android 15).
- **Play Store is excluded** for the companion at target 28.
- **Developer verification.** Google announced verification for sideloaded
  apps, rolling out from late 2026. Check whether both package names need
  registering.
- **ARM64 only.** No 32-bit phones. Gotcha's CI emulators are x86_64, so
  companion end-to-end tests run on real phones unless an x86_64 PRoot and
  rootfs are also built.
- **Two installs.** The user confirms the install of a second APK, and
  confirms again for each update. Until the Pro download exists, that is a
  manual install, and Gotcha cannot update the companion: a tester with an
  old companion has to be sent a new one.
- **No icon.** If Gotcha is uninstalled first, the companion stays on the
  phone with no icon and is removed from Settings → Apps.
- **Play Protect** may warn about an app installed by another app. Not yet
  checked on a phone.
- **A Play Store build of Gotcha could not install the companion.** Play
  policy does not allow it. The direct-download build can.
- **First run needs the internet twice.** The Linux runtime (about 250 KB)
  and the rootfs (about 60–100 MB) are both downloaded. Without a network
  the shell cannot start at all, not even to print a version.

## Open decisions

1. ~~Package name~~ Decided: `com.gotcha.shell`.
2. ~~Signing key~~ Decided: the same release keystore as Gotcha, held as an
   organisation-level CI secret. The companion pins a list of certificate
   hashes, not one, so a key rotation does not break the pairing.
3. ~~Keep the Termux backend?~~ Decided 2026-11-14: remove it, last, once
   the companion is ready.
4. Rootfs downloaded on first use (about 60–100 MB), or also an offline
   companion build with it bundled?
   The Linux runtime (PRoot) cannot be bundled in any build that is given to
   anyone, whatever is decided for the rootfs: see [licensing.md](licensing.md).
5. Should the shell get any shared-storage access at all (for example one
   folder outside `Gotcha/`), or stay file-descriptor only?
6. ~~Licence for the companion's own code~~ Decided 2026-11-20: proprietary,
   and the GPL parts are downloaded rather than shipped. See
   [licensing.md](licensing.md).
