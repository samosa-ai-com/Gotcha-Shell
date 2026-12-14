# Security model

How Gotcha Shell stays usable only by Gotcha, and what that promise rests
on. The threat is another app on the phone reaching the shell. The design
answers it with two locks on every call, plus a sandbox that keeps the
Linux system away from Gotcha's data.

## Two locks on every Binder call

1. **Signature permission.** The service is exported with
   `com.gotcha.permission.SHELL` at `protectionLevel="signature"`
   (`app/src/main/AndroidManifest.xml`). Android grants a signature
   permission only to apps signed with the same key, so only an app
   carrying Gotcha's release certificate can bind. Both apps declare the
   permission, so install order does not matter.
2. **Caller check on every call.** Each Binder method calls
   `enforceCaller()` first
   (`app/src/main/java/com/gotcha/shell/ShellService.kt`), which runs
   `CallerCheck.enforce()` against the caller's UID
   (`app/src/main/java/com/gotcha/shell/CallerCheck.kt`). The check lists
   the packages for that UID and requires one of them to be in
   `ALLOWED_CALLERS` with every signing certificate SHA-256 in
   `PINNED_CERT_SHA256` (both from `BuildConfig`, set in
   `app/build.gradle.kts`). A release build allows only package
   `com.gotcha` with Gotcha's release certificate; a debug build also
   allows the test client with the debug certificate. Any other caller gets
   `SecurityException`. The check is deliberately redundant with the
   permission: a manifest mistake, or an impostor app that declared the
   permission first, still cannot reach the shell. A unit test fails when a
   service method does not call `enforceCaller()` first.

Gotcha checks back before binding: it verifies the installed
`com.gotcha.shell` carries the expected certificate, so a repackaged
companion under the same package name never receives commands or files.

## The sandbox

- **Separate Android user ID.** The shell runs as its own user, so it
  cannot read Gotcha's private data. There is no `sharedUserId`.
- **No storage permission.** Files cross between the apps only as file
  descriptors that Gotcha hands over. The shell cannot browse shared
  storage.
- **Few permissions.** `INTERNET` (for `apt`, `pip` and `npm`),
  `ACCESS_NETWORK_STATE` (to read the active network's DNS servers for the
  guest's `resolv.conf`), and what the foreground service needs. Nothing
  else.
- **No other entry points.** No activity and no launcher icon, no receivers
  or providers, and no intent filter on the service. It is still listed in
  Settings → Apps, where it can be uninstalled.
- **One-way interface.** Gotcha calls the shell. Nothing in the shell calls
  Gotcha or writes to its data.
- **No backup.** `android:allowBackup="false"`, so app data is not carried
  off the device by backup.

## What the sandbox does not promise

- **PRoot is not a security boundary.** It only rewrites file paths. The
  isolation comes from the Android user ID, not from the rootfs.
- **A caller cannot redirect the runtime.** Environment names starting with
  `PROOT_` or `LD_` are refused (`RequestPolicy`), so Gotcha cannot change
  the loader or the library search path. The shell sets `PROOT_LOADER` and
  `LD_LIBRARY_PATH` itself on every spawn.
- **`targetSdk` stays at 28.** From target 29 on, Android forbids executing
  files from app storage, which is where PRoot and the rootfs binaries live.
  Raising it would stop the shell rather than harden it.

## Limits

Sessions and jobs are capped, commands time out, and output kept per stream
is bounded; see [interface.md](interface.md). Shell output is untrusted
data to Gotcha's agent: tools that change Gotcha's settings or memory ask
the user for confirmation after consuming it. The licences that constrain
the build are in [third_party/README.md](../third_party/README.md).
