# Binder interface notes

For whoever implements `CompanionShellBackend` in Gotcha. The AIDL files in
`app/src/main/aidl/com/gotcha/shell/` are the contract; this page covers
behaviour they do not spell out. Interface version: 6.

## Binding

- Bind with an explicit component:
  `ComponentName("com.gotcha.shell", "com.gotcha.shell.ShellService")`.
  The service has no intent filter.
- Gotcha must declare `com.gotcha.permission.SHELL` (signature) and request
  it, and should check the companion's signing certificate before binding.
- Every call throws `SecurityException` unless the caller is an allowed
  package with a pinned certificate (see `CallerCheck`).
- On MIUI a bind started the stopped companion from both a foreground and a
  background caller (see `spike-results.md`).

## Errors

Calls throw `IllegalStateException` (for example "No rootfs installed",
"Too many running jobs") or `IllegalArgumentException` (a rejected
environment entry or guest path). Both cross Binder. `DeadObjectException`
means the companion process died; jobs and sessions are then gone.

## Calls

| Call | Behaviour |
|---|---|
| `getInfo` | Cheap. `dataBytes` covers the whole companion, rootfs included. |
| `run` | `/bin/sh -c cmd`, blocking. Default timeout 60 s, at most 1 h. 32 KB kept per stream; `truncated` says more was written. A timeout kills the whole process group and reports exit 137. |
| `openSession` | `bash -l` on a pty. Read and write the returned socket; closing it hangs up the shell. Counts toward the session cap. `TERM` is `xterm-256color`; the terminal emulator on Gotcha's side must match it. |
| `openSessionHandle` | Version 3. Like `openSession`, and returns a `SessionHandle` (`sessionId`, `socket`). At most 4 open sessions in total, `openSession` ones included; the next open throws `IllegalStateException("Too many sessions (limit 4)")`. Gotcha matches on the "Too many sessions" prefix. A session that ends (`exit` in the shell, the socket closed, `closeSession`) frees its slot at once. |
| `resizeSession` | Version 3. Sets the pty's window size (rows and columns clamped to 1..1000, here and in the open calls); the shell gets SIGWINCH. Returns false when the id is unknown or the session ended. Resize is a Binder call, not a control message on the socket, because the socket carries raw terminal bytes that a program in the shell could also produce. |
| `closeSession` | Version 3. Hangs up the session (SIGHUP to its process group, then the socket is shut down). Returns false when the id is unknown; calling it again after a close returns false. |
| `installRuntime` | Version 4. Downloads, verifies and installs the Linux runtime (PRoot). Blocks; progress phases: `download-runtime`, `verify-runtime`, `install-runtime`. Returns null on success, an error message on failure, and null at once when it is already installed. Optional: every call that needs the runtime installs it first. |
| `offerRuntime` | Version 5. `(version, url, sha256)`. Records a signed URL Gotcha obtained with the user's session, since the companion holds no credential. Throws `IllegalStateException` if the answer is malformed, or if its checksum is not the one compiled into this build. Held for 10 minutes; dropped when a download fails. |
| `install` | Blocking, a minute or so. Progress phases: `download`, `verify`, `extract`, `configure`. Returns null on success or an error message. Replaces an existing rootfs and kills running jobs and sessions. |
| `repair` | Rewrites the companion's files in the rootfs, then `dpkg --configure -a && apt-get -f install -y`. Use it after the companion was killed during a package install. |
| `reset` | Kills jobs and sessions and deletes the rootfs. Refused while installing. |
| `startJob` | At most 4 running jobs. Default and maximum timeout 24 h. |
| `pollJob` | Returns up to 32 KB per stream from the given offsets, cut at a UTF-8 character boundary; pass the returned offsets next time. When `state` is no longer `RUNNING` and a poll returns no new output, the job is fully read. `UNKNOWN` means the id is not known, for example after a companion restart. The 16 finished jobs most recently ended are kept. |
| `killJob` | SIGKILL to the job's process group. |
| `importFile` | Copies the descriptor's contents to an absolute guest path, creating parent directories. Returns the `RunResult` of the copy. |
| `exportFile` | Returns a pipe with the file's contents, or null if the path is not a readable regular file. |

## Environment

Defaults: `HOME=/root`, `PATH` (standard Ubuntu), `LANG=C.UTF-8`,
`TERM=xterm-256color`. `RunRequest.env` entries replace defaults. Names
starting with `PROOT_` or `LD_` are refused. The working directory defaults
to `/root`.

## DNS

Before each command, session or job starts, the guest's `/etc/resolv.conf`
is rewritten from the active network's DNS servers if they changed. With no
network, or none reported, it falls back to 1.1.1.1 and 8.8.8.8. A long job
keeps the servers it started with.

## Background processes

What happens when a command starts a child with `&` or `nohup` and the
shell returns. This is read from the code and PRoot's source (PRoot runs
without `--kill-on-exit`, and its event loop exits only when it has no
tracees left); it has not yet been checked on a phone.

- **The command does not return.** PRoot is the process the companion
  waits for, and it keeps running while any process in the guest does. A
  `run` therefore blocks until the background child exits or the timeout
  hits; a job stays `RUNNING` the same way. Output written so far is still
  readable with `pollJob`.
- **At the timeout, or on `killJob`, the child dies too.** The companion
  sends SIGKILL to the process group, and `&` and `nohup` children stay in
  that group. A `run` then reports `timedOut` and exit 137; a job reports
  `TIMED_OUT` or `KILLED`.
- **A child that starts its own session (`setsid`, a daemon that forks
  away) is not in the group.** It survives the SIGKILL but is no longer
  traced, so any path it opens afterwards resolves against Android's file
  system instead of the rootfs. It ends at the latest when Android stops the companion.
- **Nothing survives the companion process.** Jobs are not restarted after
  the companion is killed.

So a model should not start a process with `&` and expect the command to
return: either run it as a job and poll it, or wait for it in the same
command. Whether background processes should outlive their command is an
open decision.

## Sessions

Session ids are random UUIDs, valid until the session ends; an id is never
reused. Every call that takes an id goes through the caller check like any
other. Sessions do not survive the death of Gotcha's process: the socket
closes and the shell is hung up. There is no reattach.

A session is tied to its id and nothing else: the companion does not record
which caller opened it. That is enough in a release build, where only
`com.gotcha` passes the caller check. A debug build also accepts the debug
certificate, so there the test client could close Gotcha's sessions. A session lives in
the companion's memory, so a companion restart ends it too.

## Foreground state

While a `run`, job, session, install, repair or import is in progress, the
companion keeps itself started and in the foreground, with a notification.
Without that, the spike saw Android kill a busy PRoot within minutes. The
companion goes back to the background 5 seconds after the last work ended,
so a run of short commands does not make the notification flicker.

## The Linux runtime (interface 4 to 6)

PRoot is not in the APK: it is GPL-2.0 and distributing its bytes would oblige
us to hand over the source of what we sell (see `licensing.md`). It is
downloaded on first use, so **most calls may now perform a network install**.

- `installRuntime(IInstallCallback)` (version 4) installs it up front and
  reports `download-runtime`, `verify-runtime` and `install-runtime`. It is
  optional: `run`, `job`, `openSession`, `import`, `export` and `repair` all
  install the runtime first if it is missing. **Call `offerRuntime` first:**
  the runtime route is tier-gated, so the companion's own fallback answers 401
  and a call that arrives before a source has been pushed fails with
  "Could not install the Linux runtime".
- `offerRuntime(version, url, sha256)` (version 5) lets Gotcha pass a signed
  URL it obtained with the user's session. The companion holds no credential
  of its own; it asks the backend directly only when nothing was pushed, and
  that call is anonymous, so a tier-gated route refuses it. The answer is held
  in memory, expires after ten minutes, and is dropped when a download fails,
  so a dead URL is not retried forever. Re-offer after the TTL. A malformed
  answer throws `IllegalStateException` at the call.
- `ShellInfo.runtimeReady` and `runtimeVersion` (version 4) and
  `runtimeInstalling` (version 6) let Gotcha show the state without polling a
  command.

**The checksum is not negotiable.** Whatever supplies the URL must also supply
a SHA-256 equal to `Proot.PINNED_SHA256`, compiled into the signed APK. A
different one is refused before any bytes are fetched. A URL chooses where the
bundle comes from; it never chooses which bundle it is. Raising the pinned
version means shipping a new APK.

Errors. A call that needs the runtime and cannot install it throws
`IllegalStateException("Could not install the Linux runtime: ...")`. This
includes being offline on a fresh install: there is deliberately no bundled
fallback.
