# Changelog

## 0.3.0 (versionCode 6) - 2026-12-15, Binder interface version 6

### Licensing
- Gotcha Shell is free software again, under AGPL-3.0-or-later like Gotcha.
  The proprietary licence of 0.2.0 is replaced. PRoot (GPL-2.0-only) is built
  in and runs as a separate program; the rules are in `third_party/README.md`.

### Changed
- PRoot is built into the APK from source (with talloc and libandroid-shmem)
  and runs as a separate program; the runtime download, the backend lookup
  and the pinned bundle are gone. An old downloaded copy (`proot/`,
  `proot-staging/` and `proot-version` under filesDir) is removed on start;
  the Linux system is left alone.
- `offerRuntime` does nothing (released Gotcha versions still call it, so the
  method stays) and `installRuntime` returns at once; `ShellInfo.runtimeReady`
  is always true and `runtimeInstalling` always false. The Binder interface
  version stays 6.
- Gotcha treats Shell versionCode 6 and later as carrying PRoot, so this must
  ship as versionCode 6 or later.

## 0.2.0 (versionCode 5) - 2026-11-20, Binder interface version 6

The companion is now proprietary software, and no GPL or LGPL binary ships in
its APK any more.

### Licensing

- Root `LICENSE` is proprietary (was AGPL-3.0, which could not be combined with
  PRoot's GPL-2.0-only in any case).
- PRoot, its loader, talloc and libandroid-shmem are **no longer in the APK**.
  They are downloaded on first use, verified against a SHA-256 compiled into
  the signed APK, and run as a separate process.
- `checkReleaseApkLicences` fails a release build that contains any of them,
  and CI checks the published artefact again.
- Licence texts: the three notices for the downloaded libraries left the APK
  and now travel with the binaries. Apache Commons Compress's licence and
  NOTICE were missing and are now included.

### First use needs the network

A command run before the runtime is installed installs it first, showing
progress in the foreground notification. Without a network connection, or with
the backend unreachable, the shell cannot start. There is deliberately no
bundled fallback: it would put GPL bytes back in the APK.

### Interface (versions 4 to 6, additive)

- Version 4: `installRuntime(IInstallCallback)`; `ShellInfo.runtimeReady` and
  `runtimeVersion`; `IInstallCallback` gained the phases `download-runtime`,
  `verify-runtime` and `install-runtime`.
- Version 5: `offerRuntime(version, url, sha256)`, so Gotcha can pass a signed
  URL it obtained with the user's session. The companion holds no credential.
- Version 6: `ShellInfo.runtimeInstalling`.
- The runtime checksum must equal the one compiled into this build. A backend
  answer or a pushed URL chooses where the bytes come from, never which bytes
  they are.

### Build

- `-PbundleProot=true` builds a debug APK carrying PRoot for offline work. It is
  refused for any release task.
- `-PbackendBaseUrl=...` points a build at another runtime endpoint.
- `-PdebugCertSha256=...` supplies the pinned debug certificate, which is
  per-machine; without it a developer whose debug keystore differs cannot test
  the service at all.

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
