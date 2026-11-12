# Binder interface notes

For whoever implements `CompanionShellBackend` in Gotcha. The AIDL files in
`app/src/main/aidl/com/gotcha/shell/` are the contract; this page covers
behaviour they do not spell out. Interface version: 2.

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
| `openSession` | `bash -l` on a pty. Read and write the returned socket; closing it hangs up the shell. No resize yet (Phase 4). |
| `install` | Blocking, a minute or so. Progress phases: `download`, `verify`, `extract`, `configure`. Returns null on success or an error message. Replaces an existing rootfs and kills running jobs. |
| `repair` | Rewrites the companion's files in the rootfs, then `dpkg --configure -a && apt-get -f install -y`. Use it after the companion was killed during a package install. |
| `reset` | Kills jobs and deletes the rootfs. Refused while installing. |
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

## Foreground state

While a `run`, job, session, install, repair or import is in progress, the
companion keeps itself started and in the foreground, with a notification.
Without that, the spike saw Android kill a busy PRoot within minutes. The
companion goes back to the background when all work has ended.

## Limits that are not enforced yet

- No cap on the number of sessions.
