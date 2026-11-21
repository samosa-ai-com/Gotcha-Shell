> **Historical.** This handoff predates the closed-source conversion of
> 2026-11-20. Where it disagrees with `docs/licensing.md` or `CHANGELOG.md` on
> licensing or the runtime, those are correct.

# Handoff: start of Gotcha Shell (Phase 0 spike)

Written 2026-11-11 by the Claude session working in `../Gotcha`, for the
session working in this repository. Read `docs/plan.md` first; this file only
adds what you need to begin.

## What this repository is

Gotcha Shell is a companion Android app for Gotcha
(`/home/diogenes/projects/samosa/parent-repos/Gotcha`, package `com.gotcha`).
It gives Gotcha a full Linux shell (PRoot plus an Ubuntu rootfs) so Gotcha no
longer needs Termux. It is a separate app so that it has its own Android user
ID: the shell must not be able to modify Gotcha's data.

Only Gotcha may use it. That is enforced by a signature permission plus a
per-call certificate check, not by hiding the app.

## Decisions already made

- Package name: `com.gotcha.shell`.
- `targetSdk = 28` (needed to execute files from app storage), `minSdk = 30`
  (same as Gotcha), `arm64-v8a` only.
- Signed with the same release keystore as Gotcha. For the spike, debug
  signing on both apps is enough; both use the machine's default debug
  keystore, so their certificates match.
- No `sharedUserId`. No storage permission. Only `INTERNET`,
  `ACCESS_NETWORK_STATE` (DNS) and what a foreground service needs.
- The pty stays inside this app; clients get one end of a socket pair.
- This repository owns the AIDL files. Gotcha will carry a copy.
- Licence: proprietary, superseded 2026-11-20. This document said AGPL-3.0;
  the companion is now closed-source and no GPL binary ships in it. See
  `docs/licensing.md`.

Open decisions are listed at the end of `docs/plan.md`. None of them block
the spike.

## Your task: Phase 0 only

Build the smallest thing that answers the five spike questions in
`docs/plan.md` ("Questions the spike must answer"). Do not build the rootfs
installer, the job API, file transfer or any polish yet.

1. **Gradle project.** Module `:app` (`com.gotcha.shell`), Kotlin, no Compose
   needed. One activity: plain text "Managed by Gotcha".
2. **PRoot.** Follow Mobile-Harness
   (https://github.com/techjarves/Mobile-Harness, MIT). The parts to study:
   - `app/src/main/cpp/CMakeLists.txt`: builds PRoot, talloc and
     libandroid-shmem; packages executables as `lib*.so` through a "carrier"
     library that is overwritten after linking.
   - `app/src/main/cpp/pocket_spawn.c`: JNI spawn with an optional pty.
   - `app/build.gradle.kts`: `packaging.jniLibs.useLegacyPackaging = true`,
     NDK 28.2.13676358, `-Wl,-z,max-page-size=16384`.
   - `RuntimeInstaller.kt` around the `-0` / `-r` / `-b` argument list: how
     PRoot is launched.
   - `.gitmodules`: where its PRoot fork comes from.
   Keep their licence notices and add attribution. PRoot is GPL-2.0.
3. **Rootfs for the spike.** A small arm64 Ubuntu base tarball, pushed with
   adb or downloaded from a hard-coded URL. Try 24.04 and 22.04; fall back to
   20.04 if newer glibc fails under PRoot. Use `--link2symlink` and `-0`.
   Bind only `/dev`, `/proc`, `/sys`.
4. **Bound service.** `ShellService` with a minimal AIDL:
   `getInfo()`, `run(cmd, timeoutSeconds) → {exitCode, stdout, stderr}`,
   `openSession(rows, cols) → ParcelFileDescriptor` (socket pair).
   - Manifest: declare `com.gotcha.permission.SHELL`
     (`protectionLevel="signature"`) and require it on the service.
   - In every Binder call, check that `Binder.getCallingUid()` maps to an
     allowed package whose signing certificate SHA-256 is in a pinned list.
     Make the allowed package list a build-config value: `com.gotcha` in
     release, plus the test client's package in debug.
5. **Test client.** A second small module (`:testclient`,
   `com.gotcha.shell.testclient`) that declares and uses the permission,
   binds, runs `echo hi`, and opens a session. Also a variant signed with a
   different key to confirm it gets `SecurityException`.
6. **Write up the answers** in `docs/spike-results.md`: MIUI bind behaviour,
   which Ubuntu versions work, phantom-process-killer behaviour on a long
   `apt install`, pty relay latency, and the wrong-key result.

## Working rules

The lasting rules are in `AGENTS.md` at the repository root (loaded through
`CLAUDE.md`). Parts of it describe the intended layout and checks, which you
will create during the spike: the `development` branch, detekt, the lint
config, `CHANGELOG.md` and `third_party/README.md` do not exist yet. Update
`AGENTS.md` if the spike shows something in it is wrong.

Specific to this machine and user:

- Do not commit or push until the user asks. Work on a branch, not `main`.
- `git push` hangs on this machine unless run with ssh BatchMode:
  `GIT_SSH_COMMAND="ssh -o BatchMode=yes" git push ...`. Edit pull requests
  through `gh api`.
- No attribution lines in commits or pull request descriptions.
- Pull request text says "a phone" or "two phones", never a model name.
- Testing on the user's phone: install over the existing build, never
  uninstall Gotcha, and do not inject input while the user may be using it.
- The MIUI test phone has quirks: it needs a SIM for adb taps to work, and
  `adb shell input text` breaks on quotes and parentheses.

## Where things stand

- This repository holds only the initial commit plus `AGENTS.md`,
  `CLAUDE.md`, `docs/plan.md` and this file (all uncommitted).
- Nothing has changed in Gotcha's code. Its copy of the plan is at
  `Gotcha/docs/companion-shell-plan.md`, also uncommitted. `docs/plan.md`
  here is the copy to keep current from now on.
- Gotcha's Termux integration, for reference when shaping the interface:
  `Gotcha/app/src/main/java/com/gotcha/tools/TermuxTool.kt`,
  `TermuxFileBridge.kt`, and `Gotcha/docs/termux-setup.md`.
