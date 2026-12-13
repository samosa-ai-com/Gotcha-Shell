# Gotcha Shell

A companion Android app for [Gotcha](https://github.com/samosa-ai-com/Gotcha).
It runs a Linux userspace (PRoot plus an Ubuntu rootfs) and exposes it to
Gotcha over a bound service, so the shell has its own Android user ID and
cannot touch Gotcha's data.

Design and phases: [docs/plan.md](docs/plan.md). Read it before making
structural changes. How the licences fit together is in
[docs/licensing.md](docs/licensing.md).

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
licences fit together: [docs/licensing.md](docs/licensing.md).

## Building

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew detekt lintDebug
```

The release build must contain PRoot, its libraries and their licence
texts; see `checkReleaseApkLicences` in [app/build.gradle.kts](app/build.gradle.kts).
