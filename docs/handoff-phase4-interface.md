# Handoff: Binder interface for the terminal screen (Phase 4)

Written 2026-11-17 by the Claude session working in `../Gotcha`, for the session
working in this repository. Read `AGENTS.md` first; its rules apply to
everything below. `docs/handoff-release-and-phase4.md` has the wider list of
tasks; this note is only the interface work for Gotcha's terminal screen, in
enough detail to start. It replaces "Task 3" there.

## State

- `v0.1.1` is released and verified (checksum, certificate, manifest). Interface
  version is 2.
- Gotcha's `development` accepts a companion with an interface version **higher**
  than 2 and refuses only a lower one, so a bump to 3 locks nobody out.
- Gotcha carries a copy of the AIDL files in `app/src/main/aidl/com/gotcha/shell/`,
  pinned by hash in its `app/shell-interface.lock`. A unit test there fails when
  the copy differs from the pin. **You change the AIDL here; the Gotcha session
  copies the files and moves the pin.** Tell the user when the AIDL is final.

## What Gotcha needs

Gotcha's terminal screen uses Termux's `terminal-emulator` and `terminal-view`
(Apache-2.0). Gotcha feeds the bytes it reads from the session socket into the
emulator and writes keystrokes back. For the plan's done condition ("vim and
htop render; resize works; session survives rotation") the interface lacks:

1. **A way to name a session.** `openSession(rows, cols)` returns a socket and
   nothing else, so nothing can be called on a session afterwards.
2. **Resize.** The view changes size on rotation, split screen and when the
   keyboard opens. The native call exists already:
   `NativeSpawn.setWindowSize(fd, rows, cols)` in `shell_spawn.c`. It is not
   reachable from a Binder call, because `PtySession` keeps the master private
   and has no registry.
3. **A cap on sessions.** `docs/interface.md` lists "no cap on the number of
   sessions" as not enforced. A leaked session is a running `bash` under PRoot
   plus two pump threads.
4. **Reattach after Gotcha's own process dies** (optional, decide with the
   user). Rotation alone does not need it: Gotcha keeps the socket in a view
   model or service across a configuration change. A killed Gotcha process
   loses the socket, and the `bash` behind it lives on until the companion
   notices the hang-up. Today that is acceptable (the socket closing ends the
   shell); reattach is only worth adding if the user wants sessions to outlive
   Gotcha.

## Proposed design (change it if you find a better one, but tell the user)

Additive methods, appended at the end of `IShellService.aidl`; the existing
`openSession` stays exactly as it is.

```
/** Like openSession, but returns the session's id with its socket. */
SessionHandle openSessionHandle(int rows, int cols);   // new parcelable
/** TIOCSWINSZ on the session's pty. Returns false if the id is unknown or ended. */
boolean resizeSession(String sessionId, int rows, int cols);
/** Hangs up the session. Returns false if unknown. */
boolean closeSession(String sessionId);
```

`SessionHandle` is a new parcelable holding `sessionId: String` and
`socket: ParcelFileDescriptor`. A new parcelable is additive; do not add a
field to an existing one in the middle. Raise `ShellService.INTERFACE_VERSION`
to 3 and add `sessionCount` (and the cap) to `ShellInfo` at the end.

Why a handle, not a control message on the socket: the socket carries raw
terminal bytes, so any in-band message (an escape sequence for resize) could
also be produced by a program in the shell. A Binder call is authenticated by
`CallerCheck`; bytes on the socket are not.

Implementation notes read from the code (check them, do not trust them):

- `ShellService.openSession` calls `PtySession.open(runtime, rows, cols, onClose)`
  and `work.begin()` / `work.end()` around it. `work` is what keeps the
  companion in the foreground; a new session path must pair `begin` and `end`
  exactly once, including on the failure path and when the session ends from
  the shell side.
- `PtySession.close()` is the single place a session ends and calls `onClose`.
  A registry keyed by id should remove the entry from there, so an `exit` typed
  in the shell frees its slot.
- `reset()` already says it kills sessions; check that it does, with the
  registry in place, and that `install()` does not leave sessions running
  against a rootfs it is replacing.
- Choose the cap and write it in `docs/interface.md`. A cap of 4 matches the
  jobs cap; a refused open is `IllegalStateException("Too many sessions")`,
  matching how `startJob` reports "Too many running jobs". Gotcha matches on
  that wording, so keep it.
- A session belongs to the caller that opened it: `resizeSession` and
  `closeSession` go through `enforceCaller()` like every other call, with no
  exception. Ids must not be guessable; use a random UUID.
- `TERM` is `xterm-256color` by default. Say in `docs/interface.md` that the
  emulator on Gotcha's side matches it.

## Questions for the user before you build

Bring these in one message, with your recommendation, then build:

1. The handle design above, or something else.
2. The cap (recommend 4).
3. Reattach after Gotcha dies: yes or no (recommend no for now).

## Tests

- Unit tests for the registry: open until the cap, the next open refused, a
  closed or ended session frees its slot, unknown id returns false, an id from
  one open is not accepted after it ended.
- The caller check test (if you add the enumerating one from
  `handoff-release-and-phase4.md`, Task 4) must cover the three new methods.
- Extend `testclient/` so `adb shell am start` can open a session, send
  `stty size`, resize, send `stty size` again and see the new numbers, then
  run `vim` or `htop` and read the output. Log under `ShellTest` as the
  existing calls do.
- The pty runs under PRoot, so the end-to-end check needs a real arm64 phone.
  **Another session is using the test phone for Gotcha-side testing right now.**
  Build, unit-test and run detekt and lint first, and ask the user before you
  put anything on the phone. When you do: install over the existing build,
  never uninstall Gotcha, and do not inject input while the user may be using
  it.

## Finishing

1. A branch `feat/session-handle` off `development`; conventional commits; no
   attribution lines.
2. `CHANGELOG.md`: interface version 3, listing the three methods, the new
   parcelable and the new `ShellInfo` field.
3. `docs/interface.md`: the new calls, the cap, and what happens to a session on
   `reset` and `install`.
4. Report to the user: the changed AIDL files (names, and whether any existing
   one changed other than by an appended line), the version, the cap, and what
   was and was not run on a phone. Do not merge, tag or push without being
   asked. A release is a separate step (`v0.1.2` or later) and needs the user's
   go-ahead.

The Gotcha session then copies the AIDL, updates its pin and raises its
`INTERFACE_VERSION` constant, and builds the terminal screen on top.

## Rules that still apply

- Do not weaken the caller check, add permissions or exported components, or
  raise `targetSdk`. The interface stays one-way: nothing here calls into
  Gotcha. The install progress callback is the only existing exception; do not
  add another.
- Push with `GIT_SSH_COMMAND="ssh -o BatchMode=yes" git push ...`. Pull request
  text says "a phone", never a model name.
- Anything that starts PRoot is verified on a real arm64 phone. Say plainly
  when it was not.
