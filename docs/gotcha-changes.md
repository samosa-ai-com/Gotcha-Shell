# Gotcha-side changes for interface 6

The companion now reports Binder **interface version 6** and installs its Linux
runtime over the network on first use. Gotcha is pinned to version 2 with an
equality check, so today it refuses the companion outright. This is the list of
what has to change in the Gotcha repository. Nothing here is done yet.

Written 2026-11-20, after the companion work was verified on a real phone.

## 1. Take the new AIDL (blocking)

The companion owns the interface. Copy the files again, do not edit them by
hand:

```
com/gotcha/shell/IInstallCallback.aidl
com/gotcha/shell/IShellService.aidl
com/gotcha/shell/JobStatus.aidl
com/gotcha/shell/RunRequest.aidl
com/gotcha/shell/RunResult.aidl
com/gotcha/shell/SessionHandle.aidl
com/gotcha/shell/ShellInfo.aidl
```

`SessionHandle.aidl` is **new since version 2** and is currently missing from
Gotcha entirely: version 3 of the interface was never taken. Without it the
copy does not compile.

Then update `app/shell-interface.lock`:

```
companionCommit=<the companion commit that ships this interface>
interfaceVersion=6
sha256=<cat $(ls *.aidl | LC_ALL=C sort) | sha256sum>
```

`ShellInterfacePinTest` fails until these agree, which is the point.

## 2. Accept an older companion (`!=` becomes `<`)

`app/src/main/java/com/gotcha/tools/CompanionShellBackend.kt:301` is:

```kotlin
info.interfaceVersion != INTERFACE_VERSION ->
    CompanionMessages.versionMismatch(info.interfaceVersion, INTERFACE_VERSION)
```

Change it to accept anything at or above the minimum this build can use:

```kotlin
info.interfaceVersion < MIN_INTERFACE_VERSION ->
    CompanionMessages.versionMismatch(info.interfaceVersion, INTERFACE_VERSION)
```

with `const val MIN_INTERFACE_VERSION = 6` next to `INTERFACE_VERSION = 6`.

**This alone is not enough.** A companion that passes the check but cannot
install its runtime fails every command instead, which is a worse message than
the version mismatch. Ship items 1 to 4 together.

## 3. Ask the backend for the runtime and push it

The companion holds no Samosa session, so it cannot ask the backend itself
while the distribution repository is private. Gotcha does it and passes the
answer on:

```kotlin
val runtime = backend.shellRuntime()   // GET /gotcha/shell/runtime/latest
companion.offerRuntime(runtime.version, runtime.url, runtime.sha256)
```

- Call it after the service binds and before the first command that needs the
  shell, and again after reconnecting.
- The response shape is in the companion's
  `docs/air-backend-requirement.md`: `{version, url, sha256}`, all strings.
- `sha256` **must** be the value the companion was built with. The companion
  refuses anything else, so a mismatch here is a build-skew bug, not a runtime
  one: log it loudly rather than retrying.
- `offerRuntime` throws `IllegalStateException` for a malformed answer. Treat
  it as a bug in the response, not as a user-facing error.

## 4. Show the first-use install

The companion reports progress through `installRuntime(IInstallCallback)`, or
you can read `ShellInfo.runtimeReady`, `runtimeVersion` and `runtimeInstalling`.
The strings the companion itself shows are "Downloading essential backend for
shell…", "Verifying the backend…" and "Installing the backend…".

Suggested behaviour: when `runtimeReady` is false at bind time, call
`installRuntime` with a callback and show a progress row in the shell screen.
Do not start a command while `runtimeInstalling` is true.

## 5. Report the reason a command cannot run

`run`, `job`, `openSession`, `import`, `export` and `repair` now install the
runtime first. If that fails they throw
`IllegalStateException("Could not install the Linux runtime: ...")`. Show that
message; the common cause is no network on a fresh install, which the user can
fix. There is deliberately no bundled fallback.

## 6. Licences screen

`app/src/main/assets/licenses/` in Gotcha already holds `OFL_figtree.txt` and
`openwakeword-notice.txt`, but nothing reads them. The companion now ships
`commons-compress-Apache-2.0.txt` and `commons-compress-NOTICE.txt`, which
Apache-2.0 requires to be reproduced for a bundled library.

Two acceptable shapes:

1. A screen in Gotcha listing the companion's bundled notices as well, read
   from those asset files copied into Gotcha's assets; or
2. The same files in the companion, and a licence entry in Gotcha's About
   screen that names them.

The downloaded runtime's notices (PRoot GPL-2.0, talloc LGPL-3.0,
libandroid-shmem BSD-3) do **not** belong in Gotcha: they are installed
alongside the binaries.

## 7. Changelog

Gotcha's `CHANGELOG.md` needs an entry for taking interface 6, the minimum
version, the runtime push, and the first-use install. AGENTS.md in the companion
requires interface changes to be recorded; the same discipline applies here.

## Order

1 and 2 can land together and are safe even before the backend exists: a
companion that cannot reach the backend shows an install error instead of a
version mismatch, which is more honest. 3 and 4 need the endpoint, which is
`docs/air-backend-requirement.md`.
