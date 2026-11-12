# Handoff: Gotcha side of the companion shell (Phases 2 and 3)

For the agent working in the Gotcha repository (`com.gotcha`). The companion
app, Gotcha Shell (`com.gotcha.shell`), is built and verified up to Phase 1;
your job is Gotcha's side. Read this first, then the documents it points to.

## Read first (all in `samosa-ai-com/Gotcha-Shell`, branch `development`)

- `docs/plan.md`: the whole design. "Changes in Gotcha", "Access rules" and
  "The agent is also a path" are the sections that apply to you. Gotcha's
  older copy at `docs/companion-shell-plan.md` is out of date; prefer this one.
- `docs/interface.md`: how each Binder call behaves (timeouts, caps, errors,
  foreground state, DNS). The AIDL files are the contract; this page covers
  what they do not say.
- `app/src/main/aidl/com/gotcha/shell/`: the AIDL files to copy into Gotcha
  unchanged (same package, `com.gotcha.shell`). Interface version 2.
- `CHANGELOG.md`: interface versions.
- `docs/spike-results.md`: what was measured on a phone.

## What the companion gives you

A bound service, `ComponentName("com.gotcha.shell",
"com.gotcha.shell.ShellService")`, running Ubuntu 24.04 arm64 under PRoot:

- `getInfo` → interface version, rootfs ready and release, installing,
  disk use, running jobs.
- `run(RunRequest)` → blocking `/bin/sh -c`, with cwd, env, timeout
  (default 60 s, max 1 h), optional stdin descriptor; 32 KB kept per stream.
- `startJob` / `pollJob(id, stdoutOffset, stderrOffset)` / `killJob`, for long
  work such as `apt-get install` (up to 4 running, 24 h max).
- `install(IInstallCallback)` (downloads about 30 MB, checks a pinned
  SHA-256, reports progress), `repair`, `reset`.
- `importFile(fd, guestPath)` / `exportFile(guestPath) → fd`. The companion
  has no storage permission; files cross only as descriptors.
- `openSession(rows, cols)` → a socket to `bash -l` on a pty (for Phase 4;
  no resize yet).

The companion puts itself in the foreground while any work runs. You do not
need to keep it alive yourself.

## Phase 2: refactor (no behaviour change)

Introduce `ShellBackend` with Termux as the only implementation.

- `TermuxTool` becomes `TermuxShellBackend` behind a `ShellBackend`
  interface. Design the interface from what both backends can do: run once,
  start/poll/kill job, import/export file, availability and setup state.
- Call sites to move onto the interface: `AgentEngine`, `ToolExecutor`,
  `DeviceCapabilities`, `FfmpegCommand`, `MediaConvertTool`,
  `TermuxFileBridge`, the permissions UI, and the five `termux_*` skill
  files. Check for others with a search; this list comes from the plan.
- The command deny-list moves into the backend layer, shared by both
  backends.
- Done when the existing Termux tests pass unchanged.

## Phase 3: integration

- **Copy the AIDL** files and enable `aidl` in the build. Add a CI check that
  compares their hash with the companion version Gotcha pins. Never edit the
  copies; changes are made in Gotcha-Shell and are additive only.
- **Manifest:** declare and request `com.gotcha.permission.SHELL` with
  `protectionLevel="signature"` (both apps declare it, so install order does
  not matter), and add a `<queries>` entry for `com.gotcha.shell`.
- **Check the companion before binding.** Its signing certificate must match
  the expected one, so an impostor with that package name never gets
  commands or files. Both apps use the same key, so comparing with Gotcha's
  own signer works: release SHA-256 `995ce4eb…482063b` (full value in the
  companion's `app/build.gradle.kts`), and the machine's default debug key
  for debug builds.
- **`CompanionShellBackend`**, preferred when the companion is installed,
  bound and has `rootfsReady`; Termux stays as the fallback.
  - Refuse an interface version other than the one you were built against
    (`getInfo().interfaceVersion`, currently 2); offer to update the
    companion.
  - `rootfsReady == false` on an installed companion means a first run or a
    user who cleared its data: offer to install.
  - Run long commands as jobs and poll, rather than one blocking `run`.
  - Calls throw `IllegalStateException` or `IllegalArgumentException` across
    Binder; `DeadObjectException` means the companion died and its jobs are
    gone. Rebind and report the lost job.
  - Binder calls block; never make them on the main thread.
- **Tool rename:** `run_termux_command` becomes `run_shell`, keeping the old
  name as an alias.
- **Settings → Linux shell:** install (with progress), status, disk use,
  Repair, Reset, Uninstall. The Termux setup page stays as a fallback
  section.
- **`update.json`** gains a `shell` entry (URL, version, sha256) and Gotcha
  installs or updates the companion APK from it. The companion has no
  release or CI yet; ask the user before assuming a URL.
- **Untrusted output.** Shell output is wrapped and labelled as untrusted
  data in the prompt. In a turn that has consumed shell output, tools that
  change Gotcha (settings, memory, scheduled tasks) ask the user first.
- Done when the Termux tool tests pass against the companion.

## Rules that must hold

- Only Gotcha calls the companion. The interface is one-way: nothing lets
  the companion call into Gotcha or write its data. Do not add a callback
  that does, apart from the install progress callback that already exists.
- No `sharedUserId`. Never grant the companion storage access.
- Do not hand the companion descriptors to Gotcha's own private files unless
  that file is meant to go into the shell.
- AIDL changes go to Gotcha-Shell first, additively, with a version bump.

## Testing

- The runtime does not work on x86_64 emulators (PRoot hangs under ARM
  translation). Anything that runs commands needs a real arm64 phone; say so
  when a change was not run on one. Binding and caller checks do work on an
  emulator.
- Install the companion from Gotcha-Shell: `./gradlew assembleDebug`, then
  `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Its debug build
  accepts `com.gotcha` signed with the default debug key.
- Gotcha-Shell's `testclient/` app drives every call from `adb shell am
  start` and logs under the tag `ShellTest`; see `TestActivity.kt`. It is a
  working example of each call.
- A fresh install plus `apt-get install python3 ffmpeg` took about
  26 minutes on the test phone, so plan tests around an already installed
  rootfs.
- On the user's phone: install over existing builds, never uninstall
  Gotcha, and do not inject input while the user may be using it. On MIUI,
  accept "Install via USB" on the phone; `adb shell input text` breaks on
  quotes and parentheses.

## Known gaps on the companion side

- No session cap and no resize yet (Phase 4/5).
- Each short `run` briefly shows the companion's notification, because it
  enters and leaves the foreground every time. A short hold after work ends
  is planned for Phase 5.
- Verified on one phone (Android 12, MIUI). The second phone has not been
  tested yet.
