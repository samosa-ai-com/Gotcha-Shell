# Phase 0 spike results

Tested 2026-11-12 on one arm64 phone: Android 12, MIUI 14, kernel 4.14,
4 KB pages. Debug builds of the companion and the test client, both signed
with the machine's debug key. The second test phone was not connected, so
everything below covers **one phone only**.

How to reproduce: install `app` and `testclient` debug APKs, then drive the
client with `am start` (see the header of `TestActivity.kt`) and read
`adb logcat -s ShellTest`.

## Answers

### 1. Does a bind from Gotcha start the companion on MIUI without Autostart?

**Yes, when the caller is in the foreground.** With the companion
force-stopped, never launched, and Autostart not enabled, a bind from the
test client's visible activity started the process
(`Start proc … for service … caller=com.gotcha.shell.testclient`) and
connected in 525 ms. Later binds to a running companion took 30–40 ms.

**Also yes from a background caller.** The test client was sent to the home
screen and bound 15 s later (`--el delay 15000`) while at oom adj 501. MIUI
started the force-stopped companion and the bind connected in 587 ms.
Not tested: a caller cached for a long time, or a bind from a Gotcha
WorkManager job.

### 2. Which Ubuntu releases run under PRoot?

**All three: 24.04, 22.04 and 20.04.** For each, the base tarball installed
in about 12 s, then `apt-get update` and `apt-get install python3` succeeded
and `python3` ran.

| Release | glibc | Checked |
|---|---|---|
| 24.04.5 | 2.39 | apt update/install; python3 3.12, node 18, gcc 13 compile and run |
| 22.04.5 | 2.35 | apt update, apt install python3 (3.10) |
| 20.04.5 | 2.31 | apt update, apt install python3 (3.8) |

Recommendation: **24.04**. Runtime settings used (from Mobile-Harness):
`--link2symlink -0`, binds `/dev /proc /sys` only,
`PROOT_NO_SECCOMP=1`, `GLIBC_TUNABLES=glibc.pthread.rseq=0`. Running
without those two variables was not tried.

Minor: bash prints `cannot find name for group ID 50283` because the app's
Android supplementary groups are missing from `/etc/group`. Phase 1 should
add them.

### 3. How quickly does the phantom process killer end a long `apt` run?

Both runs started from the test client, after which the phone was sent to
the home screen, so both apps were in the background.

- **Without the foreground service: killed after about 7 minutes.**
  `Killing PhantomProcessRecord … libproot.so: excessive cpu 84250 during
  300000 dur=433268 limit=25`: more than 25% CPU over a 5-minute window.
  Android then killed **the whole companion process** ("Caused by child
  process"), the client got `DeadObjectException`, and MIUI refused to
  restart the service ("skip restart … lowmemory device"). dpkg was left
  half-configured and needed `dpkg --configure -a`.
- **With the foreground service: not killed.**
  `apt-get install python3 build-essential nodejs npm` ran in the background
  for 40 minutes and finished with exit 0. The companion stayed at oom adj
  200 while PRoot used several minutes of CPU.

The device used the default limits (phantom monitoring on,
`max_phantom_processes=32`). Not tested: the 32-process cap, for example a
parallel `make -j` or a large `npm install`.

Consequences for Phase 1:

- Every `run` and job that may take long must hold the foreground service.
  The service is destroyed on unbind, so foreground state has to be tied to
  the work, not set by a separate call.
- Gotcha must expect `DeadObjectException` and offer a repair
  (`dpkg --configure -a`) when the companion was killed mid-install.

Speed: the 40-minute install is much slower than the same install in
Termux. `du -s /` over the 1.5 GB rootfs did not finish in 120 s. PRoot's
syscall tracing (with seccomp acceleration disabled) is the likely cost;
trying with seccomp enabled is worth a Phase 1 measurement.

### 4. Does the socket-pair pty relay work, with acceptable latency?

**Yes.** `openSession` starts `bash -l` on a pty inside the companion and
returns one end of a socket pair. Prompt, line editing and `exit` work. The
time from writing one keystroke to reading bash's echo, over 20 keystrokes:
min 0 ms, median 0 ms, max 1 ms. When the shell exits the client sees EOF.
Not tested: resize (not in the spike interface), full-screen programs.

### 5. Does an app signed with a different key get `SecurityException`?

**Yes, at bind time.** The `wrongkey` build of the test client (same
package, different key, requests the permission) is not granted
`com.gotcha.permission.SHELL` (`granted=false`), and `bindService` throws
`SecurityException: Not allowed to bind to service`. Its calls never reach
the per-call `CallerCheck`, which is covered by unit tests only.

Not tested: a differently signed app that *declares* the permission and is
installed before the companion. On recent Android the second app to declare
it with another key fails to install, so an impostor installed first could
block the companion's install. Gotcha must then show a clear error.

## Isolation

From inside PRoot, `/data/data/com.gotcha`, `/proc/<gotcha pid>/root`,
`/storage/emulated/0/Gotcha` and `/sdcard` do not exist, but only because
nothing binds them, and PRoot is not a security boundary. The real check
used the companion's UID outside PRoot (`run-as com.gotcha.shell`): all of
those paths, and a write to `/data/data/com.gotcha/x`, return
`Permission denied`. That is so even though `run-as` carries more
supplementary groups (`sdcard_rw` and others) than the app itself.

## Other findings

- A run-once command that times out is killed with its whole process group
  (exit 137, `timedOut=true`). No processes were left behind.
- Disk, measured with `du`: 20.04 after `apt-get update` and python3 is
  385 MB, 22.04 the same way is 570 MB, and 24.04 with python3,
  build-essential and nodejs/npm is 1.5 GB. The apt lists account for much
  of it. The size of a freshly unpacked base was not measured.
- Native libraries are 16 KB aligned (checked with `llvm-readelf`). The test
  phone uses 4 KB pages, so 16 KB-page behaviour is not covered.
- MIUI's "Install via USB" prompt must be accepted on the phone the first
  time a new package is installed over adb; until then the install fails
  with `INSTALL_FAILED_VERIFICATION_FAILURE`.
- The release build pins Gotcha's release certificate SHA-256, read from a
  built Gotcha release APK. A release companion was not built or tested.

## Emulator (x86_64, Android 16)

The arm64-only companion installs on the x86_64 Google emulator image
through its ARM translation layer (`libndk_translation`), but PRoot does not
run there: `echo hi` produced no output and was killed at the 60 s timeout.
The likely cause, not confirmed: under translation PRoot's ptrace sees x86_64
processes, not arm64 ones. So only the parts that do not start PRoot can be checked on it:

- Q1: a bind from a foreground app started the stopped companion in 423 ms.
  This says nothing about MIUI.
- Q2: the rootfs downloads and unpacks (6 s), but nothing runs in it.
- Q3 and Q4: cannot be tested.
- Q5: same result as the phone, `SecurityException` at `bindService`.

## Still to do before Phase 0 is complete

- Repeat questions 1–4 on the second phone.
