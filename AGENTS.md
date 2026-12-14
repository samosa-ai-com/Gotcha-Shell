# AGENTS.md

Instructions for coding agents working in this repository.

## What this is

Gotcha Shell (`com.gotcha.shell`) is a companion Android app for
[Gotcha](https://github.com/samosa-ai-com/Gotcha) (`com.gotcha`). It runs a
Linux userspace (PRoot plus an Ubuntu rootfs) and exposes it to Gotcha through
a bound service. It exists as a separate app so the shell has its own Android
user ID and cannot touch Gotcha's data.

Why it is a separate app and its known limits: [README.md](README.md). The
Binder interface: [docs/interface.md](docs/interface.md). Read both before
making structural changes.

## Rules that must not be broken

These are the security model. A change that weakens one needs the user's
explicit agreement first.

- **Only Gotcha may call the service.** The service requires the
  `com.gotcha.permission.SHELL` signature permission, and every Binder call
  checks the caller's package and signing certificate against the pinned
  list. Never add a call that skips the check.
- **No `sharedUserId`.**
- **No storage permission.** Files cross the app boundary only as file
  descriptors passed over Binder.
- **No new permissions** beyond `INTERNET`, `ACCESS_NETWORK_STATE` (to give
  the guest the phone's DNS servers) and what the foreground service needs.
- **No other exported components**, deep links or public entry points.
- **The interface is one-way.** Nothing here calls into Gotcha or writes to
  its data.
- **`targetSdk` stays at 28.** Executing files from app storage depends on
  it. Do not raise it to satisfy a lint warning.
- **Never commit** keystores, `local.properties`, API keys or rootfs
  archives.

## Build and checks

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew detekt lintDebug
```

- JDK 17, NDK 28.2.13676358, CMake 3.22.1, `arm64-v8a` only.
- Native code needs 16 KB page alignment (`-Wl,-z,max-page-size=16384`).
- Executables ship as `lib*.so` in the APK and need
  `packaging.jniLibs.useLegacyPackaging = true`.
- No detekt or lint baselines. Fix findings; do not suppress them with a
  baseline. The `targetSdk` lint check is the one deliberate exception and
  is disabled in the lint config with a comment.
- The runtime cannot be exercised on x86_64 emulators. Anything that starts
  PRoot is verified on a real arm64 phone; say so plainly when a change was
  not run on one.

## Layout

```
app/                    the companion app
  src/main/aidl/        the Binder interface (this repository owns it)
  src/main/cpp/         PRoot build, pty spawn
  src/main/java/com/gotcha/shell/
testclient/             debug-only client used to exercise the service
third_party/            PRoot (submodule), talloc, libandroid-shmem
docs/                   plan, spike results, interface notes
```

## The AIDL interface

- Gotcha carries a copy of the files in `app/src/main/aidl/`. A change here
  is a change to a contract with another repository.
- Changes are additive. Do not reorder, rename or remove methods or parcel
  fields; add new ones and raise the interface version returned by
  `getInfo()`.
- Note every interface change in `CHANGELOG.md`.

## Branches, commits, pull requests

Same conventions as Gotcha:

- `main` is the release branch. `development` is the working branch. Branch
  off `development` and open pull requests against it.
- Branch prefixes: `feat/`, `fix/`, `perf/`, `chore/`, `docs/`.
- Conventional commit prefixes: `feat:`, `fix:`, `chore:`, `docs:`.
- No attribution lines in commits or pull request descriptions.
- Pull request text does not name phone models; write "a phone" or "two
  phones".
- Commit or push only when the user asks.

## Third-party code

- PRoot is GPL-2.0, talloc LGPL-3.0, libandroid-shmem BSD-3-Clause. Build
  code adapted from Mobile-Harness is MIT. Keep each licence notice under
  `app/src/main/assets/licenses/` and keep attribution in file headers.
- Keep local changes to third-party sources minimal and listed in
  `third_party/README.md`.
- PRoot must always run as a separate process, never linked or loaded into
  Shell's own code. The licence rules are in `third_party/README.md`.

## Style

- Kotlin; match the surrounding code. C code follows the file it is in.
- Comments explain why, especially for Android or SELinux workarounds: name
  the Android version and the failure the workaround avoids.
- User-facing strings go in string resources.
