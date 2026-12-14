# Gotcha Shell

A companion Android app for [Gotcha](https://github.com/samosa-ai-com/Gotcha).
It runs a Linux userspace (PRoot plus an Ubuntu rootfs) and exposes it to
Gotcha over a bound service, so the shell has its own Android user ID and
cannot touch Gotcha's data.

## Why a separate app

A shell built into Gotcha would run with Gotcha's Android user ID. PRoot only
rewrites file paths and is not a security boundary, so any command could read
or change Gotcha's settings, chats and memory. A separate app gets its own
user ID, and Android's sandbox keeps it out of Gotcha's data. It can also
target Android 9 (API 28), which still lets an app run programs from its own
storage, while Gotcha keeps its newer target.

How Gotcha talks to it: [docs/interface.md](docs/interface.md). Who may call
it: [docs/security.md](docs/security.md).

## Known limits

- **ARM64 phones only.**
- **Process kills.** Android 12 and later may end child processes of
  background apps, so a long build can die with signal 9. The foreground
  service makes this less likely but cannot prevent it.
- **Speed.** PRoot intercepts every system call, so package installs and
  compiles are slower than in Termux.
- **Target 28.** Installing may show an "app built for an older version of
  Android" warning, updates always ask the user, and the app cannot be on the
  Play Store. The minimum target Android accepts rises over time.
- **First run needs the internet** to download the Ubuntu rootfs.

## Licence

Gotcha Shell is free software: you can redistribute it and/or modify it under
the terms of the GNU Affero General Public License, version 3 or (at your
option) any later version, the same licence as Gotcha. Copyright (C) 2026
Samosa AI. See [LICENSE](LICENSE).

Third-party code in the APK:

- **Libraries**: AndroidX and the Kotlin standard library (Apache-2.0), and
  Apache Commons Compress (Apache-2.0).
- **The Linux runtime, built from source and run as a separate program**:
  PRoot (GPL-2.0-only), its loader, talloc (LGPL-3.0-or-later) and
  libandroid-shmem (BSD-3-Clause). They are compiled from the submodules under
  `app/src/main/cpp`, at the commits listed in
  [app/src/main/assets/licenses/proot-SOURCE.txt](app/src/main/assets/licenses/proot-SOURCE.txt).
  This repository is their corresponding source.
- **The spawn helper** `shell_spawn.c` and the CMake build are adapted from
  Mobile-Harness (MIT).

Every licence text and notice travels in the APK under
[app/src/main/assets/licenses](app/src/main/assets/licenses). Why the
licences fit together: [third_party/README.md](third_party/README.md).

## Building

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew detekt lintDebug
```

The release build must contain PRoot, its libraries and their licence
texts; see `checkReleaseApkLicences` in [app/build.gradle.kts](app/build.gradle.kts).
