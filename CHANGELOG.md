# Changelog

## 0.1.2 (versionCode 4) - 2026-11-17, Binder interface version 3

### Interface (version 3, additive)

- New `IShellService` methods, appended at the end: `openSessionHandle(rows,
  cols)`, `resizeSession(sessionId, rows, cols)`, `closeSession(sessionId)`.
- New parcelable `SessionHandle` (`sessionId`, `socket`).
- `ShellInfo` gains `sessionCount` and `maxSessions` at the end. A version 2
  companion does not send them, so a client reads both as 0; `maxSessions`
  of 0 means "no cap information", not "no sessions allowed".
- The doc comment on `openSession` now mentions the cap; its signature is
  unchanged.

### App

- Sessions are capped at 4 (`openSession` included); the next open throws
  `IllegalStateException("Too many sessions (limit 4)")`.
- Rows and columns of `openSession`, `openSessionHandle` and `resizeSession` are clamped to 1..1000.
- The foreground notification stays 5 seconds after the last work ends, so short commands in a row do not make it flicker.
- A unit test fails when an `IShellService` method does not call `enforceCaller()` first.
- `reset` and `install` hang up open sessions first.

## 0.1.1 (versionCode 3) - 2026-11-17

### App

- No launcher icon. The "Managed by Gotcha" screen is gone, and with it the
  app's entry in the app drawer; Gotcha is the only way in. The app is still
  listed in Settings → Apps.

## 0.1.0 (versionCode 2) - 2026-11-13

First signed release, for testers who install the APK by hand. Binder
interface version 2. Signed with the same key as Gotcha (certificate SHA-256
`995ce4ebded0512b93bb558aa89ad0ee37e2220adbc82c8d1a1b26762482063b`); a
release build accepts calls only from `com.gotcha` carrying that
certificate.

### App

- Installs an Ubuntu 24.04.5 base rootfs, checked against a pinned SHA-256,
  and runs commands in it through PRoot.
- The guest gets the DNS servers of the phone's active network.
- Release builds are signed with Gotcha's keystore. Without the keystore
  the release APK stays unsigned; it never falls back to the debug key.

### Binder interface

- Interface version 2 (Phase 1). Replaces the spike interface, which Gotcha
  never copied. From this version on, changes are additive only.
  - `run(RunRequest)`: command, working directory, extra environment,
    timeout and an optional stdin descriptor.
  - `install(IInstallCallback)`, `repair()`, `reset()`.
  - Jobs: `startJob`, `pollJob` (output read from byte offsets), `killJob`.
  - Files: `importFile(fd, guestPath)`, `exportFile(guestPath)`.
  - `ShellInfo` gains `installing`, `dataBytes` and `runningJobs`.
  - Removed the spike-only `spikeInstallRootfs` and `spikeSetForeground`.
- Interface version 1 (Phase 0 spike): `getInfo`, `run`, `openSession`.
