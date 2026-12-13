# Gotcha Shell

A companion Android app for [Gotcha](https://github.com/samosa-ai-com/Gotcha).
It runs a Linux userspace (PRoot plus an Ubuntu rootfs) and exposes it to
Gotcha over a bound service, so the shell has its own Android user ID and
cannot touch Gotcha's data.

Design and phases: [docs/plan.md](docs/plan.md). Read it before making
structural changes. How the licensing boundary works, and the one rule that
must not be broken, is in [docs/licensing.md](docs/licensing.md).

## Licence

Gotcha Shell is proprietary software. Copyright (c) 2026 Samosa AI. All rights
reserved. See [LICENSE](LICENSE).

Two kinds of third-party code are involved, and they are treated differently:

- **Bundled in the APK**, under permissive licences that allow it: AndroidX and
  the Kotlin standard library (Apache-2.0), and Apache Commons Compress
  (Apache-2.0). Their notices are in
  [app/src/main/assets/licenses](app/src/main/assets/licenses).
- **Bundled in the APK, built from source, and executed as a separate process**:
  PRoot (GPL-2.0-only), its loader, talloc (LGPL-3.0-or-later) and
  libandroid-shmem (BSD-3-Clause). They are compiled from the submodules at
  the commits listed in
  [app/src/main/assets/licenses/proot-SOURCE.txt](app/src/main/assets/licenses/proot-SOURCE.txt),
  which is their corresponding source. Their licence texts travel in the APK
  alongside them.

The rule that keeps this true: **never link or embed PRoot; always exec it as a
separate program** ([docs/licensing.md](docs/licensing.md)).

## Building

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew detekt lintDebug
```

The release build must contain PRoot, its libraries and their licence
texts; see `checkReleaseApkLicences` in [app/build.gradle.kts](app/build.gradle.kts).
