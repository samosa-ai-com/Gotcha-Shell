# Licensing

Gotcha Shell is licensed under the GNU Affero General Public License, version 3
or later (AGPL-3.0-or-later), the same licence as Gotcha. This page covers the
third-party code it ships and the rules that keep their licences compatible.

It replaces the closed-source arrangement of 2026-11-20. Under that
arrangement Shell was proprietary and downloaded PRoot at run time, so that no
GPL binary was in its APK. Shell now builds PRoot into the APK from source
(versionCode 6), and its own code is free software.

## What is in the APK

| Part | Licence | How it is used | What we do |
|---|---|---|---|
| Gotcha Shell's own code | AGPL-3.0-or-later | the app | source in this repository |
| PRoot and its loader | GPL-2.0-only | built from `third_party/proot`, packaged as `libproot.so` and `libprootloader.so`, run as a separate program | licence text and source note in `assets/licenses/` |
| talloc 2.4.3 | LGPL-3.0-or-later | built from `third_party/talloc` as `libtalloc.so`, used by PRoot only | licence text in `assets/licenses/` |
| libandroid-shmem | BSD-3-Clause | built from `third_party/libandroid-shmem` as `libandroid-shmem.so`, used by PRoot only | licence text in `assets/licenses/` |
| `shell_spawn.c` and `app/src/main/cpp/CMakeLists.txt` | MIT (adapted from Mobile-Harness) | `libshellspawn.so`, our pty helper | notice in `assets/licenses/mobile-harness-MIT.txt` and in the file header |
| Apache Commons Compress 1.27.1 | Apache-2.0 | unpacks the rootfs | licence **and** `NOTICE` in `assets/licenses/` (Apache-2.0 §4(d)) |
| AndroidX, Kotlin stdlib | Apache-2.0 | libraries | listed in Gotcha's licences screen |

Shell has no activity, so it cannot show these itself. Gotcha's open-source
licences screen is where a user reads them. The texts are also in Shell's APK,
so someone who has only that APK still has them. `checkReleaseApkLicences` in
`app/build.gradle.kts` fails a release build that lacks any of the native
libraries or any of the licence texts.

## The rule: PRoot stays a separate program

**Never link PRoot, talloc or libandroid-shmem into Shell's own code. Always
start PRoot as its own process with `execve()`.**

PRoot is GPL-2.0-*only*, and GPL-2.0-only code cannot be combined with
AGPL-3.0 code into one program. Two separate programs that talk only through
arguments, the environment, files and pipes are not one program. That is how
Shell uses PRoot:

- `libshellspawn.so` forks and `execve()`s a path. It does not link against
  PRoot, talloc or libandroid-shmem, does not `dlopen` them, and includes none
  of their headers.
- PRoot has its own address space and is started with arguments and an
  environment. That is the only coupling.
- talloc and libandroid-shmem are shared libraries that only PRoot loads.
  This is the same arrangement as Termux's PRoot build. talloc's LGPL-3.0
  allows it, because it stays a replaceable shared library and its full
  source and build are here.

This rule used to exist to keep Shell proprietary. Now it keeps two copyleft
licences that do not mix from being mixed.

## Corresponding source

GPL-2.0 §3 and LGPL-3.0 §4 require us to give everyone who receives an APK
the source of the GPL and LGPL parts. That source is this repository:

- `third_party/proot` and `third_party/libandroid-shmem` (submodules) and
  `third_party/talloc` (vendored from the 2.4.3 release tarball), at the
  versions listed in `assets/licenses/proot-SOURCE.txt`;
- `app/src/main/cpp/CMakeLists.txt` and the Gradle build that compile them.

So:

- Every APK we hand out, testers included, is built from a commit of this
  repository that is public on the day the APK is handed out.
- A change to any of the three (a patch to PRoot, a newer talloc) is
  published here before or with the APK that carries it, not after.
- `proot-SOURCE.txt` must name the versions the release was built from.
  Update it whenever one of them moves.

Shell's own AGPL-3.0 adds a network clause (§13). It applies to a modified
version that users interact with over a network. Shell is reached only over
Binder on the phone, so the clause changes nothing in practice. The source is
public anyway.

## Things that would break the rules

- Linking or `dlopen`ing PRoot, talloc or libandroid-shmem from
  `libshellspawn.so` or from any JNI code of ours.
- Copying PRoot source into Shell's own sources instead of keeping it under
  `third_party/`.
- Handing anyone an APK built from a commit that is not public.
- Removing a licence text from `assets/licenses/`, or the licence check that
  enforces it.
- Re-serving another project's PRoot binaries (Termux's, say) without their
  corresponding source next to them.
