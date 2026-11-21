# Implementation plan: closed-source Gotcha Shell with a downloaded PRoot

Written 2026-11-20. Status: plan only, nothing in it is built yet.

This document is the whole conversion, step by step, in the order the steps
must be done. It is written to be executed by someone (or something) that
has not read the rest of this repository: every step names the file it
touches, gives the exact text to write, a command to run, and what that
command must print.

Read [the non-negotiable rules](#2-non-negotiable-rules) and
[the do-NOT list](#7-do-not-do-any-of-this) before touching anything.

---

## 1. Context and constraints

### 1.1 What changes and why

Gotcha Shell today compiles PRoot, talloc and libandroid-shmem from
`third_party/` and ships all three inside the APK as
`lib/arm64-v8a/libproot.so`, `libprootloader.so`, `libtalloc.so` and
`libandroid-shmem.so` (see `app/src/main/cpp/CMakeLists.txt`, the
`*-carrier` targets, and the loop in `.github/workflows/release.yml` that
today *requires* those four files to be present).

PRoot is GPL-2.0-only. Handing someone a file that contains PRoot's compiled
bytes is distribution, and GPL-2.0 §3 then obliges us to offer the
corresponding source of that binary to every recipient. That is fine for a
free app and awkward for a paid, closed-source one: the obligation attaches
to the APK we charge for, and every argument about whether the rest of the
APK is a separate work is an argument we would rather not have in front of a
customer or a court.

The decision, already taken and **not open for relitigation in this plan**:

- The app becomes **closed-source commercial**. The root `LICENSE` stops
  being AGPL-3.0 and becomes a proprietary licence.
- **No GPL or LGPL binary ships in the APK.** PRoot, its loader, talloc and
  libandroid-shmem are **downloaded at first use** into a directory the app
  can execute from.
- **Gotcha Shell** does the downloading, not Gotcha: this app owns the exec
  paths, the install state and the integrity check.
- **Sideload only.** No Play Store, so `targetSdk` stays 28, which is what
  lets us execute a file we downloaded into our own data directory.
- Payment and provisioning (the Samosa Air proxy, the Pro-licence check)
  are an **interface to design against**, not work to do now. The contract
  points are flagged in [step 6.6](#step-66-contract-points-for-the-paid-channel).

### 1.2 What stays exactly as it is

- `app/src/main/cpp/shell_spawn.c` — our fork/execve/pty spawner, adapted
  from Mobile-Harness (MIT). It is our code, it links nothing GPL, and it
  keeps shipping as `libshellspawn.so`.
- `RootfsInstaller.kt` — already downloads, SHA-256-verifies and unpacks the
  Ubuntu base tarball. It is the template for the new PRoot installer and
  the precedent that "fetch at runtime, verify against a pin inside the
  signed APK" is how this app does things.
- The security model: signature permission, `CallerCheck` on every Binder
  call, no `sharedUserId`, no storage permission, no exported components
  beyond `ShellService`.
- The Ubuntu rootfs: still downloaded, still ~60–100 MB, unchanged.

### 1.3 Facts verified while writing this plan

These were checked against the working tree and the network on 2026-11-20.
An implementer should not have to re-derive them, but every one of them has
a verification command in the steps below.

| Fact | How it was checked |
|---|---|
| The four GPL/LGPL/BSD binaries are in the APK today, and CI *requires* them | `.github/workflows/release.yml`, the `for lib in ...` loop |
| `app/src/main/cpp/CMakeLists.txt` builds PRoot from ~55 sources plus a freestanding loader, and copies each executable over a shared-library carrier so AGP packages it | read in full |
| `third_party/proot` is pinned at `61681c6` (PRoot 5.1.107.91) and `third_party/libandroid-shmem` at `7f0bd7e`; **both submodules are currently uninitialised in this checkout** | `git submodule status` prints a leading `-` for both |
| Our talloc is a vendored copy (2.4.3), not a submodule | `third_party/talloc/` contains `talloc.c` directly |
| `ShellRuntime` execs `nativeLibraryDir/libproot.so` and sets `PROOT_LOADER` to `nativeLibraryDir/libprootloader.so`, `LD_LIBRARY_PATH` to `nativeLibraryDir` | `ShellRuntime.kt` |
| Termux publishes a prebuilt arm64 PRoot: `proot 5.1.107.102`, `Depends: libandroid-shmem, libtalloc`, at `https://packages.termux.dev/apt/termux-main/pool/main/p/proot/proot_5.1.107.102_aarch64.deb`, SHA-256 `10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030` | downloaded; checksum matches the `Packages` index |
| That binary has `RUNPATH /data/data/com.termux/files/usr/lib`, `NEEDED libtalloc.so.2 libandroid-shmem.so libc.so`, and 16 KB-aligned `LOAD` segments (`0x4000`) | `readelf -d`, `readelf -lW` |
| Termux's `libandroid-shmem.so` has **`/data/data/com.termux/files/usr/tmp/ashv_key_%d` compiled in**, a path that does not exist in our app and cannot be overridden by an environment variable | `strings lib/libandroid-shmem.so` |
| Termux's main APT pool keeps only the *current* version of each package, so a hard-pinned URL + checksum for a specific version will 404 on the next Termux bump | the `Packages` index lists exactly one version per package |
| Gotcha rejects the companion when `info.interfaceVersion != INTERFACE_VERSION` — an **equality** check — and its `app/shell-interface.lock` still pins version **2** while this app is at **3** | `Gotcha/app/src/main/java/com/gotcha/tools/CompanionShellBackend.kt:301`, `Gotcha/app/shell-interface.lock` |
| JVM unit tests pass today | `./gradlew testDebugUnitTest` (needs `ANDROID_HOME`; this checkout has no `local.properties`) |
| The native build **cannot** be run in this checkout: the submodules are empty and only NDK 27.2.12479018 is installed, not the required 28.2.13676358 | `ls ~/Android/Sdk/ndk` |

### 1.4 Why executing from `filesDir` works

Android 10 blocked `execve()` of files in an app's home directory — but only
for apps with `targetSdkVersion >= 29`. This app targets 28 on purpose, and
`AGENTS.md` and `app/lint.xml` both say so. The proof that it works is
already in the product: the entire Ubuntu rootfs lives in
`filesDir/rootfs/`, and `filesDir/rootfs/bin/bash` is executed on every
session today. A 250 KB PRoot in `filesDir/proot/` is the same mechanism.

`nativeLibraryDir` is **not** an option for downloaded files: it is created
by the package manager at install time and the app cannot write to it.

---

## 2. Non-negotiable rules

Everything in `AGENTS.md` still applies. These are the rules this plan adds.

1. **No GPL or LGPL binary in any APK we hand to anyone.** Not
   `libproot.so`, not `libprootloader.so`, not `libtalloc.so`, not
   `libandroid-shmem.so`, not under another name, not in `assets/`, not in
   `res/raw/`. A Gradle task and a CI step must fail the build if one
   appears ([step 5.3](#step-53-the-hard-guard-a-gradle-task-that-fails-the-release-build)).
2. **Never link, load or embed PRoot. Always a separate process reached by
   `execve()`.** No `dlopen`, no JNI wrapper around PRoot's internals, no
   static or shared linking of talloc into our code. `shell_spawn.c` forks
   and execs; that is the whole relationship, and it is what keeps the two
   works separate.
3. **The downloaded bundle carries its own licences.** The tar.gz contains
   the GPL-2.0, LGPL-3.0 and BSD-3-Clause texts and a `SOURCE.txt` naming
   the public repository that holds the corresponding source. The licence
   travels with the bytes.
4. **Integrity is not optional.** The bundle is refused unless its SHA-256
   matches the pin that travelled inside our signed APK. A downloaded
   executable we then run as the user is the most security-critical path in
   this app.
5. **`targetSdk` stays 28.** Raising it breaks exec-from-data and the whole
   design.
6. **AIDL changes stay additive** and bump `ShellService.INTERFACE_VERSION`.
7. **No new permissions.** `INTERNET` is already declared for the rootfs
   download; the PRoot download needs nothing more.
8. **No new exported component and no activity.** The companion still has no
   launcher icon. That has a consequence for the open-source-licences screen,
   handled in [step 1.5](#step-15-where-the-licence-notices-live).

---

## 3. Architecture

### 3.1 Before and after

```
  BEFORE (0.1.2)                          AFTER (0.2.0)

  Gotcha-Shell.apk                        Gotcha-Shell.apk
  ├── classes.dex        (proprietary)    ├── classes.dex        (proprietary)
  ├── lib/arm64-v8a/                      ├── lib/arm64-v8a/
  │   ├── libshellspawn.so   (ours/MIT)   │   └── libshellspawn.so   (ours/MIT)
  │   ├── libproot.so        GPL-2.0  ✗   │                       <- nothing else
  │   ├── libprootloader.so  GPL-2.0  ✗   ├── assets/licenses/
  │   ├── libtalloc.so       LGPL-3.0 ✗   │   ├── mobile-harness-MIT.txt
  │   └── libandroid-shmem.so BSD-3   ✗   │   ├── commons-compress-Apache-2.0.txt
  └── assets/licenses/ (4 texts)          │   └── commons-compress-NOTICE.txt
                                          └── (PRoot pin: URL + SHA-256 in BuildConfig-free
                                               Kotlin constants in ProotInstaller)
```

### 3.2 Runtime layout and flow

```
                        first use, once per install
  ┌──────────┐  bind   ┌───────────────────┐
  │  Gotcha  │────────>│   ShellService    │
  │ com.gotcha│ AIDL v4│  (com.gotcha.shell)│
  └──────────┘         └─────────┬─────────┘
       │ Pro check                │
       │ (Gotcha side only)       │ installRuntime() / lazy on first spawn
       v                          v
  Samosa backend           ┌──────────────┐   HTTPS GET + SHA-256 pin
  (tier, APK delivery)     │ProotInstaller│──────────────────────────────> public release asset
                           └──────┬───────┘                                gotcha-proot-dist
                                  │ atomic rename                          (GPL source + build)
                                  v
                  filesDir/proot/        <- 0700, exec-able because targetSdk=28
                    ├── proot            (GPL-2.0, downloaded)
                    ├── loader           (GPL-2.0, downloaded)
                    ├── libtalloc.so     (LGPL-3.0, downloaded)
                    ├── libandroid-shmem.so (BSD-3, downloaded)
                    ├── SOURCE.txt
                    └── licenses/*.txt
                  filesDir/proot-version <- written last; absent means "not installed"

  spawn:  libshellspawn.so  --fork/execve-->  filesDir/proot/proot  --ptrace-->  guest
          (ours, in the APK)                  (GPL, never in the APK)
          PROOT_LOADER=filesDir/proot/loader
          LD_LIBRARY_PATH=filesDir/proot:<nativeLibraryDir>
```

The process boundary in the bottom block is the licence boundary. Nothing in
the APK is linked against anything GPL; `libshellspawn.so` knows only how to
`execve` a path it is handed.

### 3.3 Where the PRoot bytes come from

Two candidates were examined. **Option B is the recommendation.**

**Option A — fetch Termux's official `proot` deb at runtime.**
*For:* we never distribute PRoot at all; the bytes come from Termux's own
servers, so the GPL obligation stays entirely with Termux. The binaries are
already 16 KB-aligned.
*Against, and this is decisive:*
- Termux's `libandroid-shmem.so` has `/data/data/com.termux/files/usr/tmp/`
  compiled in (verified by `strings`). Our build passes
  `-D_PATH_TMP="/data/data/com.gotcha.shell/cache/"`. There is no
  environment variable for it, so SysV shared-memory emulation would fail in
  ways that surface as odd guest bugs, not as a clean error.
- Termux's APT pool keeps only the newest version of each package. A pinned
  URL plus SHA-256 inside our signed APK would 404 the first time Termux
  bumps PRoot, bricking first-run install for every shipped build.
- Three debs (`proot`, `libtalloc`, `libandroid-shmem`), each with its own
  pin, plus `ar`/`tar.xz` deb unpacking in the app.
- It replaces a known-good binary we have tested on phones with a different
  build we have not.

**Option B — build it ourselves from the pinned submodule and publish it as
a release asset of a separate public repository. RECOMMENDED.**
- The binaries are **bit-for-bit the ones we ship today**: same submodule
  `61681c6`, same CMake flags, same `_PATH_TMP`, same 16 KB alignment, same
  loader `-Ttext`. Runtime behaviour does not change at all, which is the
  cheapest possible migration.
- A stable URL we control, versioned by us, that does not move under us.
- GPL compliance is trivial and complete: the repository *is* the
  corresponding source. It contains the submodule pins, the CMake files, the
  build script and the licence texts, and nothing proprietary.
- This is **not** "hosting a mirror". A mirror is re-serving someone else's
  binaries with no source. This is our own build, published together with
  everything needed to reproduce it.

New repository: **`samosa-ai-com/gotcha-proot-dist`**, public, GPL-2.0.
Release asset: `gotcha-proot-<prootversion>-<rev>-arm64-v8a.tar.gz` plus a
`.sha256` sidecar. Pin the URL and the SHA-256 in the app
([step 2.4](#step-24-publish-the-bundle-and-record-the-pin)).

A backend-served pin (so the pin can be rotated without shipping an APK) is
designed for but not implemented: see
[step 6.6](#step-66-contract-points-for-the-paid-channel).

---

## 4. Phase map

Each phase leaves the tree building and testable. Do them in order.

| Phase | What it does | The build after it |
|---|---|---|
| 1. Licensing hygiene | `LICENSE`, `docs/licensing.md`, licence assets, reconcile `docs/plan.md` | unchanged, still bundles PRoot |
| 2. The artifact | new public repo, build script, published tar.gz, pin constants | unchanged |
| 3. Runtime code | `Download.kt`, `Proot.kt`, `ProotInstaller.kt` + unit tests | unchanged; new code not yet wired |
| 4. Wiring | `ShellRuntime`, `ShellService`, AIDL v4; the CMake option and the `bundleProot` property, still **true** | identical APK to today, new code paths live |
| 5. Build surgery | `bundleProot` defaults **false**, guard task, CI inversion | **release APK has zero GPL bytes** |
| 6. Gotcha side | AIDL copy, lock, version check, install UX | Gotcha speaks interface 4 |
| 7. Release | versionCode 5 / 0.2.0, CHANGELOG, phone verification | shipped |

---

## Phase 1 — Licensing hygiene

Documentation and licence files only. No build behaviour changes, so this
phase cannot break anything, which is why it is first: it records the
decision before any code moves.

### Step 1.1 Replace the root `LICENSE`

**Goal.** Stop publishing this repository's own code under AGPL-3.0.

**Files touched.** `LICENSE` (overwrite the whole 661-line file).

**Exact content.** Replace the entire file with:

```
Gotcha Shell
Copyright (c) 2026 Samosa AI. All rights reserved.

This software and its source code are proprietary and confidential.

No licence to use, copy, modify, merge, publish, distribute, sublicense,
reverse engineer, decompile or disassemble this software or any part of it is
granted except under a separate written agreement with Samosa AI. Possession
of a copy of this software, or of a build of it, does not grant any such
licence.

The compiled application is made available to subscribers of Samosa AI Pro
under the terms accepted in the Gotcha application.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

Third-party components
----------------------

This application contains third-party code under permissive licences. Their
notices are in app/src/main/assets/licenses/ and are reproduced in Gotcha's
open-source licences screen.

The Linux runtime (PRoot, GPL-2.0-only; talloc, LGPL-3.0-or-later;
libandroid-shmem, BSD-3-Clause) is NOT part of this application. It is
downloaded from a separate public repository when the user first enables the
Linux shell, and it runs as a separate process. Its source, build scripts and
licence texts are published with it. See docs/licensing.md.
```

> The wording above is a starting point, not legal advice. It must be
> reviewed by whoever signs off the commercial terms before a release is
> tagged ([open question 1](#8-open-questions-for-the-user)).

**Verify.**
```bash
head -3 LICENSE && grep -ci 'affero' LICENSE
```
**Expected.** The first three lines of the new text, then `0`.

### Step 1.2 Write `docs/licensing.md`

**Goal.** One file that states the boundary rule, so nobody re-bundles PRoot
in six months "just to make the first run offline".

**Files touched.** `docs/licensing.md` (new).

**Exact content.**

~~~markdown
# Licensing boundary

Decided 2026-11-20. This supersedes the "Licences" bullet in the
"Distribution" section of [plan.md](plan.md).

## The rule

**Never link or embed. Always a separate process reached by `execve()`.**

Gotcha Shell's own code is proprietary (see the root `LICENSE`). PRoot is
GPL-2.0-*only*. The two are kept apart by a process boundary:

- Our `libshellspawn.so` forks and `execve()`s a path. It does not link
  against PRoot, talloc or libandroid-shmem, does not `dlopen` them, and
  does not include any of their headers.
- PRoot runs as a separate process, with its own address space, started with
  arguments and an environment. That is the only coupling.
- **No GPL or LGPL compiled code is in the APK.** The APK contains a URL and
  a SHA-256. The binaries are downloaded on first use into
  `filesDir/proot/`.

Distributing the bytes of a GPL binary is what triggers GPL-2.0 §3's
obligation to offer corresponding source to the recipient. We do not
distribute those bytes in the product we sell, so the product carries no such
obligation.

## Where the GPL parts live

| Part | Licence | Where |
|---|---|---|
| PRoot + its loader | GPL-2.0-only | downloaded; source in `samosa-ai-com/gotcha-proot-dist` |
| talloc | LGPL-3.0-or-later | downloaded, same bundle, same repository |
| libandroid-shmem | BSD-3-Clause | downloaded, same bundle, same repository |

`gotcha-proot-dist` is public and contains the submodule pins, the CMake
build, the build script and the licence texts: it *is* the corresponding
source for every binary we publish there. The bundle itself also ships
`licenses/` and a `SOURCE.txt` pointing at the repository, so the licence
travels with the bytes even for a user who never sees the repository.

This repository keeps the PRoot build (`app/src/main/cpp/CMakeLists.txt`,
behind `GOTCHA_BUNDLE_PROOT`, default off) and the submodules so a developer
can build a local debug copy. Build *scripts* and *source* are not the
problem; shipped *binaries* are. A debug APK built with
`-PbundleProot=true` must not be given to anyone.

## What stays in the APK

| Part | Licence | Obligation we meet |
|---|---|---|
| `shell_spawn.c` (adapted from Mobile-Harness) | MIT | notice in `app/src/main/assets/licenses/mobile-harness-MIT.txt` and in the file header |
| `app/src/main/cpp/CMakeLists.txt` (adapted from Mobile-Harness) | MIT | same |
| Apache Commons Compress 1.27.1 | Apache-2.0 | licence **and** `NOTICE` in `app/src/main/assets/licenses/` (Apache-2.0 §4(d)) |
| Kotlin stdlib | Apache-2.0 | listed in Gotcha's licences screen |

The companion has no activity on purpose, so it cannot display these itself.
Gotcha's open-source licences screen is where a user reads them; the texts
are in the companion's APK so a recipient of the APK alone still has them.

## Things that would break the boundary

- Putting PRoot, its loader, talloc or libandroid-shmem back into the APK
  under any name, including as an asset or a "fallback copy".
- `dlopen`ing any of them, or linking talloc into our code to reuse its
  allocator.
- Copying PRoot source into `app/src/main/cpp/`.
- Publishing the binaries anywhere without the corresponding source next to
  them.
- Re-serving Termux's binaries from our own servers with no source.
~~~

**Verify.**
```bash
test -f docs/licensing.md && grep -c 'execve' docs/licensing.md
```
**Expected.** A count of at least 2.

### Step 1.3 Reconcile `docs/plan.md`

**Goal.** `docs/plan.md` currently contradicts this plan. Fix it rather than
leaving two documents that disagree.

**Files touched.** `docs/plan.md`.

There are exactly four conflicts. Do all four.

**(a) The "Licences" bullet at the end of the "Distribution" section** says
PRoot and talloc ship inside the APK and that recipients are entitled to
their source. That is now false. Replace this bullet:

```
- **Licences.** PRoot (GPL-2.0) and talloc (LGPL-3.0) ship inside the APK
  as a separate executable. Whoever receives the APK, testers included, is
  entitled to the source of those two parts as built, with local changes.
  Keeping the companion's own code private and charging for it are both
  compatible with that, subject to legal review. The repository's
  `LICENSE` file is AGPL-3.0 today, which does not fit a private,
  proprietary app; the user decides its replacement.
```

with:

```
- **Licences.** Changed 2026-11-20: no GPL or LGPL binary ships in the APK.
  PRoot (GPL-2.0), talloc (LGPL-3.0) and libandroid-shmem (BSD-3) are
  downloaded on first use from a separate public repository that holds their
  corresponding source, and run as a separate process. The companion's own
  code is proprietary; the root `LICENSE` is no longer AGPL-3.0. The rule and
  its reasons are in [licensing.md](licensing.md) and the conversion is in
  [implementation-plan-closed-source.md](implementation-plan-closed-source.md).
```

**(b) Open decision 6** ("Licence for the companion's own code...") is now
decided. Replace it with:

```
6. ~~Licence for the companion's own code~~ Decided 2026-11-20: proprietary,
   and the GPL parts are downloaded rather than shipped. See
   [licensing.md](licensing.md).
```

**(c) Open decision 4** asks whether to also offer an offline build with the
rootfs bundled. Append to it:

```
   The Linux runtime (PRoot) cannot be bundled in any build that is given to
   anyone, whatever is decided for the rootfs: see [licensing.md](licensing.md).
```

**(d) "Known limits and risks"**: add a bullet.

```
- **First run needs the internet twice.** The Linux runtime (about 250 KB)
  and the rootfs (about 60–100 MB) are both downloaded. Without a network
  the shell cannot start at all, not even to print a version.
```

**Verify.**
```bash
grep -n 'ship inside the APK' docs/plan.md; grep -c 'licensing.md' docs/plan.md
```
**Expected.** The first command prints nothing (exit 1); the second prints at
least `4`.

### Step 1.4 Update `third_party/README.md`

**Goal.** Say what the third-party sources are *for*, now that they are not
in the product.

**Files touched.** `third_party/README.md`.

Insert after the table, before "The submodule commits are...":

```
These sources are **not** compiled into the released APK. PRoot, talloc and
libandroid-shmem are built from them only for the published runtime bundle
(repository `samosa-ai-com/gotcha-proot-dist`) and for local debug builds
made with `-PbundleProot=true`. See [../docs/licensing.md](../docs/licensing.md).
```

And replace the last line of the file ("Licence texts shipped in the APK are
in `app/src/main/assets/licenses/`.") with:

```
Licence texts for these three travel inside the runtime bundle, not in the
APK. The APK's `app/src/main/assets/licenses/` holds only the notices for
code that is actually in it.
```

**Verify.**
```bash
grep -c 'gotcha-proot-dist' third_party/README.md
```
**Expected.** `1`.

### Step 1.5 Where the licence notices live

**Goal.** The APK's `assets/licenses/` must list exactly what the APK
contains — no more (misleading), no less (a licence breach).

**Files touched.**
- delete `app/src/main/assets/licenses/proot-GPL-2.0.txt`
- delete `app/src/main/assets/licenses/talloc-LGPL-3.0-or-later.txt`
- delete `app/src/main/assets/licenses/libandroid-shmem-BSD-3-Clause.txt`
- keep `app/src/main/assets/licenses/mobile-harness-MIT.txt`
- add `app/src/main/assets/licenses/commons-compress-Apache-2.0.txt`
- add `app/src/main/assets/licenses/commons-compress-NOTICE.txt`

**Do not delete the three texts until they exist in `gotcha-proot-dist`**
(step 2.1 copies them there). Order: step 2.1 first, then come back and
delete. Until then they are harmless.

Commands:
```bash
# after step 2.1 has copied them into the new repository
git rm app/src/main/assets/licenses/proot-GPL-2.0.txt \
       app/src/main/assets/licenses/talloc-LGPL-3.0-or-later.txt \
       app/src/main/assets/licenses/libandroid-shmem-BSD-3-Clause.txt

curl -fsSLo app/src/main/assets/licenses/commons-compress-Apache-2.0.txt \
  https://www.apache.org/licenses/LICENSE-2.0.txt
curl -fsSLo app/src/main/assets/licenses/commons-compress-NOTICE.txt \
  https://raw.githubusercontent.com/apache/commons-compress/rel/commons-compress-1.27.1/NOTICE.txt
```

If either URL fails, take the two files out of the
`commons-compress-1.27.1-sources.jar` in the Gradle cache
(`~/.gradle/caches/modules-2/files-2.1/org.apache.commons/commons-compress/`)
rather than hand-writing them.

**Verify.**
```bash
ls app/src/main/assets/licenses/
grep -il 'apache license' app/src/main/assets/licenses/commons-compress-Apache-2.0.txt
```
**Expected.** Exactly three files: `commons-compress-Apache-2.0.txt`,
`commons-compress-NOTICE.txt`, `mobile-harness-MIT.txt`. The `grep` prints
the file name.

### Step 1.6 `README.md`

**Goal.** The front page must not advertise an AGPL app.

**Files touched.** `README.md`.

Find the licence section (if there is none, add one at the end) and make it:

```markdown
## Licence

Gotcha Shell is proprietary; see [LICENSE](LICENSE). The Linux runtime
(PRoot and friends, GPL-2.0 / LGPL-3.0 / BSD-3) is not part of this
application: it is downloaded at first use from a separate public repository
and run as a separate process. See [docs/licensing.md](docs/licensing.md).
```

**Verify.**
```bash
grep -in 'agpl\|affero' README.md
```
**Expected.** No output.

---

## Phase 2 — The runtime bundle and where it is published

Nothing in `app/` changes in this phase. The output is a published tar.gz and
its SHA-256.

### Step 2.1 Create `samosa-ai-com/gotcha-proot-dist`

**Goal.** A public repository that is, by itself, the complete corresponding
source for every binary we publish there.

**Layout to create** (in a working directory *outside* this repository —
nothing in Gotcha-Shell is modified by this step):

```
gotcha-proot-dist/
├── LICENSE                      GPL-2.0 text (the whole work is GPL-2.0)
├── README.md                    what this is, how to build, where it is used
├── .gitmodules                  proot and libandroid-shmem, same URLs and commits
├── third_party/
│   ├── proot/                   submodule, pinned at 61681c6
│   ├── libandroid-shmem/        submodule, pinned at 7f0bd7e
│   └── talloc/                  copied verbatim from Gotcha-Shell (vendored, not a submodule)
├── cmake/
│   ├── CMakeLists.txt           from Gotcha-Shell, trimmed (step 2.2)
│   └── GenerateLoaderInfo.cmake copied verbatim
├── licenses/
│   ├── proot-GPL-2.0.txt        moved out of the Gotcha-Shell APK assets
│   ├── talloc-LGPL-3.0-or-later.txt
│   ├── libandroid-shmem-BSD-3-Clause.txt
│   └── mobile-harness-MIT.txt   the CMake build is adapted from it
├── scripts/build-bundle.sh      step 2.3
└── .github/workflows/release.yml  optional; builds and attaches the asset on a tag
```

Commands, run from the parent directory of this repository:

```bash
SRC=$PWD/Gotcha-Shell
mkdir gotcha-proot-dist && cd gotcha-proot-dist && git init -b main

mkdir -p third_party cmake licenses scripts
git submodule add https://github.com/termux/proot.git third_party/proot
git -C third_party/proot checkout 61681c6481197e3c0cec6726075053adb740f235
git submodule add https://github.com/termux/libandroid-shmem.git third_party/libandroid-shmem
git -C third_party/libandroid-shmem checkout 7f0bd7e25dbdd146265aff7c6a890029e374622d

cp -r "$SRC/third_party/talloc" third_party/talloc
cp "$SRC/app/src/main/cpp/CMakeLists.txt" cmake/CMakeLists.txt
cp "$SRC/app/src/main/cpp/GenerateLoaderInfo.cmake" cmake/GenerateLoaderInfo.cmake
cp "$SRC/app/src/main/assets/licenses/proot-GPL-2.0.txt" \
   "$SRC/app/src/main/assets/licenses/talloc-LGPL-3.0-or-later.txt" \
   "$SRC/app/src/main/assets/licenses/libandroid-shmem-BSD-3-Clause.txt" \
   "$SRC/app/src/main/assets/licenses/mobile-harness-MIT.txt" licenses/
cp licenses/proot-GPL-2.0.txt LICENSE
```

**Note.** `third_party/proot` and `third_party/libandroid-shmem` are
uninitialised in the Gotcha-Shell checkout, so in Gotcha-Shell run
`git submodule update --init --recursive` before anything that needs their
contents.

**Verify.**
```bash
git -C gotcha-proot-dist submodule status
```
**Expected.** Two lines, with the commits `61681c6…` and `7f0bd7e…` and no
leading `-`.

### Step 2.2 Trim the copied `CMakeLists.txt`

**Goal.** The dist repo builds only the four third-party artefacts. It must
not know about `shellspawn` (our code, stays in the app) or the APK carriers
(an AGP packaging trick with no meaning here), and it must produce plainly
named outputs.

**Files touched.** `gotcha-proot-dist/cmake/CMakeLists.txt`.

Four edits.

**(1)** Change the paths at the top. Before:
```cmake
set(PROJECT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../..")
```
After:
```cmake
set(PROJECT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/..")
```

**(2)** Delete this line entirely (it is our code and is not built here):
```cmake
add_library(shellspawn SHARED shell_spawn.c)
```

**(3)** Delete the whole carrier block, from the comment
`# AGP packages shared-library targets but not executable targets.` down to
and including the second `add_custom_command(TARGET prootloader-carrier …)`
closing parenthesis. Then give the two executables their final names.
Before:
```cmake
set_target_properties(prootloader PROPERTIES OUTPUT_NAME "prootloader-bin" SUFFIX "")
```
After:
```cmake
set_target_properties(prootloader PROPERTIES OUTPUT_NAME "loader" SUFFIX "")
```
Before:
```cmake
set_target_properties(proot PROPERTIES OUTPUT_NAME "proot-bin" SUFFIX "")
```
After:
```cmake
set_target_properties(proot PROPERTIES OUTPUT_NAME "proot" SUFFIX "")
```

**(4)** The final `foreach` loop lists targets that no longer exist. Before:
```cmake
foreach(target shellspawn talloc android-shmem prootloader proot proot-carrier prootloader-carrier)
```
After:
```cmake
foreach(target talloc android-shmem prootloader proot)
```

Everything else — the `PROOT_SOURCES` list, `build.h`, the compile
definitions including `-D_PATH_TMP="/data/data/com.gotcha.shell/cache/"`, the
loader link options — stays byte-identical. That is the point: the published
binary is the binary we have tested.

> **Keep `_PATH_TMP` pointing at `com.gotcha.shell`.** It is compiled into
> `libandroid-shmem.so` and cannot be changed by an environment variable.
> Verified: Termux's own build has its own prefix baked in the same way.

**Verify.**
```bash
cd gotcha-proot-dist && grep -c 'carrier\|shellspawn' cmake/CMakeLists.txt
grep -c 'com.gotcha.shell/cache' cmake/CMakeLists.txt
```
**Expected.** `0`, then `1`.

### Step 2.3 `scripts/build-bundle.sh`

**Goal.** One command that produces the publishable tar.gz and refuses to
produce a broken one.

**Files touched.** `gotcha-proot-dist/scripts/build-bundle.sh` (new,
`chmod +x`).

**Exact content.**

```bash
#!/usr/bin/env bash
# Builds the Gotcha Shell Linux runtime bundle: PRoot (GPL-2.0), its loader,
# talloc (LGPL-3.0-or-later) and libandroid-shmem (BSD-3-Clause), for
# arm64-v8a, plus their licence texts and a pointer to this source.
#
# The bundle is downloaded at first use by Gotcha Shell, which never ships
# these binaries in its APK. See Gotcha-Shell/docs/licensing.md.
#
# Usage: ANDROID_NDK_HOME=/path/to/ndk/28.2.13676358 scripts/build-bundle.sh
set -euo pipefail

REPO_ROOT=$(cd "$(dirname "$0")/.." && pwd)
NDK=${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to NDK 28.2.13676358}
BUILD_DIR=$REPO_ROOT/build
OUT_DIR=$REPO_ROOT/out
REV=${BUNDLE_REV:-1}

# Must match app/src/main/cpp/CMakeLists.txt's build.h in Gotcha-Shell.
PROOT_VERSION=5.1.107.91

if [ ! -f "$REPO_ROOT/third_party/proot/src/cli/cli.c" ]; then
  echo "third_party/proot is empty: git submodule update --init --recursive" >&2
  exit 1
fi

rm -rf "$BUILD_DIR" "$OUT_DIR"
cmake -S "$REPO_ROOT/cmake" -B "$BUILD_DIR" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-30 \
  -DCMAKE_BUILD_TYPE=Release
cmake --build "$BUILD_DIR" --target proot prootloader talloc android-shmem -j"$(nproc)"

STAGE=$OUT_DIR/stage
mkdir -p "$STAGE/licenses"
cp "$BUILD_DIR/proot"            "$STAGE/proot"
cp "$BUILD_DIR/loader"           "$STAGE/loader"
cp "$BUILD_DIR/libtalloc.so"     "$STAGE/libtalloc.so"
cp "$BUILD_DIR/libandroid-shmem.so" "$STAGE/libandroid-shmem.so"
cp "$REPO_ROOT"/licenses/*.txt   "$STAGE/licenses/"

READELF=$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-readelf | head -n1)

# 1. Every shared library PRoot needs, apart from Bionic's own, must be in
#    the bundle: LD_LIBRARY_PATH is set to the bundle directory and nothing
#    else resolves these names on a phone.
missing=0
while read -r lib; do
  case "$lib" in
    libc.so|libdl.so|libm.so|libandroid.so|liblog.so) continue ;;
  esac
  if [ ! -f "$STAGE/$lib" ]; then
    echo "proot needs $lib, which is not in the bundle" >&2
    missing=1
  fi
done < <("$READELF" -d "$STAGE/proot" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p')
[ "$missing" -eq 0 ]

# 2. 16 KB page alignment, for phones with a 16 KB page size. The NDK
#    accepts -z max-page-size=16384 silently on older versions and still
#    emits 4 KB segments, so it is checked rather than trusted.
for f in proot loader libtalloc.so libandroid-shmem.so; do
  while read -r align; do
    if [ "$align" != "0x4000" ]; then
      echo "$f has a LOAD segment aligned $align, expected 0x4000" >&2
      exit 1
    fi
  done < <("$READELF" -lW "$STAGE/$f" | awk '$1=="LOAD" {print $NF}')
done

# 3. The loader is a static freestanding executable; a dynamic one would
#    mean the -nostdlib link options were lost.
"$READELF" -h "$STAGE/loader" | grep -q 'EXEC (Executable file)'
! "$READELF" -d "$STAGE/loader" 2>/dev/null | grep -q NEEDED

cat > "$STAGE/SOURCE.txt" <<EOF
Gotcha Shell Linux runtime bundle
PRoot $PROOT_VERSION, bundle revision $REV, arm64-v8a

  proot, loader           PRoot            GPL-2.0-only
  libtalloc.so            talloc 2.4.3     LGPL-3.0-or-later
  libandroid-shmem.so     libandroid-shmem BSD-3-Clause

Complete corresponding source, including the exact upstream commits, the
CMake build used to produce these files and this script:

  https://github.com/samosa-ai-com/gotcha-proot-dist
  commit $(git -C "$REPO_ROOT" rev-parse HEAD)

  third_party/proot            $(git -C "$REPO_ROOT/third_party/proot" rev-parse HEAD)
  third_party/libandroid-shmem $(git -C "$REPO_ROOT/third_party/libandroid-shmem" rev-parse HEAD)

Licence texts are in licenses/ next to this file.

These programs run as separate processes started by Gotcha Shell. They are
not linked into it and are not part of it.
EOF

NAME=gotcha-proot-$PROOT_VERSION-$REV-arm64-v8a.tar.gz
tar --numeric-owner --owner=0 --group=0 --mtime='UTC 2020-01-01' \
    --sort=name -czf "$OUT_DIR/$NAME" -C "$STAGE" .
( cd "$OUT_DIR" && sha256sum "$NAME" > "$NAME.sha256" )

echo
echo "built $OUT_DIR/$NAME"
cat "$OUT_DIR/$NAME.sha256"
echo
echo "Put the URL and this SHA-256 into Gotcha-Shell"
echo "app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt"
```

**Failure modes pre-empted.** `$BUILD_DIR/proot` is where CMake puts an
executable target whose `OUTPUT_NAME` is `proot` only because the dist
`CMakeLists.txt` has no subdirectories; if the build output lands elsewhere,
find it with `cmake --build … -v` rather than guessing. `--target proot` is
the CMake *target* name, which is `proot` in both repos — not `libproot.so`.
`tar` is given fixed owner and mtime so two builds of the same commit
produce the same archive and therefore the same SHA-256.

**Verify.**
```bash
cd gotcha-proot-dist
ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/28.2.13676358 scripts/build-bundle.sh
tar -tzf out/gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz
```
**Expected.** The script prints a 64-hex SHA-256 and the archive lists
`./proot`, `./loader`, `./libtalloc.so`, `./libandroid-shmem.so`,
`./SOURCE.txt` and four files under `./licenses/`. `proot` is roughly
200–400 KB; the whole archive is well under 1 MB.

> NDK 28.2.13676358 is required (`AGENTS.md`). This workstation has only
> 27.2.12479018 installed, so install 28.2 first:
> `~/Android/Sdk/cmdline-tools/latest/bin/sdkmanager "ndk;28.2.13676358"`.

### Step 2.4 Publish the bundle and record the pin

**Goal.** A stable HTTPS URL and a SHA-256 that will not change.

```bash
cd gotcha-proot-dist
git add -A && git commit -m "PRoot 5.1.107.91 runtime bundle for Gotcha Shell"
gh repo create samosa-ai-com/gotcha-proot-dist --public --source=. --push
git tag v5.1.107.91-1 && git push --tags
gh release create v5.1.107.91-1 \
  out/gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz \
  out/gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz.sha256 \
  --title "PRoot 5.1.107.91 runtime bundle (revision 1)" \
  --notes "arm64-v8a. Built by scripts/build-bundle.sh from this tag. GPL-2.0; corresponding source is this repository."
```

The download URL is then, verbatim:

```
https://github.com/samosa-ai-com/gotcha-proot-dist/releases/download/v5.1.107.91-1/gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz
```

**Verify.**
```bash
curl -fsSL -o /tmp/b.tar.gz "<the URL above>" && sha256sum /tmp/b.tar.gz
```
**Expected.** The same SHA-256 the build script printed. A release asset of a
public repository needs no token and no redirect handling beyond
`HttpURLConnection`'s default follow.

---

## Phase 3 — The runtime code

Three new files and two new test files. Nothing calls them yet, so the app
behaves exactly as before. All five are plain Kotlin or JVM-testable: no
`android.system.Os`, no `Context`, so `testDebugUnitTest` covers them off a
phone.

### Step 3.1 `Download.kt`

**Goal.** One place for "fetch a URL to a file" and "SHA-256 a file", so the
PRoot installer is not a second copy of `RootfsInstaller`'s plumbing.

**Files touched.** `app/src/main/java/com/gotcha/shell/runtime/Download.kt`
(new). `RootfsInstaller.kt` is **not** touched — see step 3.6.

**Exact content.**

```kotlin
package com.gotcha.shell.runtime

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Fetching a file over HTTPS and hashing it. Everything this app downloads
 * is checked against a SHA-256 pinned inside the APK, so the pin is covered
 * by the companion's own signature.
 */
object Download {

    /** Receives progress; total is -1 when unknown. */
    fun interface Progress {
        fun report(phase: String, done: Long, total: Long)
    }

    /**
     * Fetches [url] into [out], replacing it, reporting progress as [phase].
     * Throws IllegalStateException on any response other than 200.
     */
    fun fetch(url: String, out: File, phase: String, progress: Progress) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        try {
            val code = connection.responseCode
            check(code == HttpURLConnection.HTTP_OK) { "Download failed: HTTP $code" }
            val total = connection.contentLengthLong
            Counting(connection.inputStream) { progress.report(phase, it, total) }.use { input ->
                out.outputStream().use { input.copyTo(it, BUFFER) }
            }
        } finally {
            connection.disconnect()
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            var n = input.read(buf)
            while (n >= 0) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Reports bytes read so far, at most every [STEP] bytes. */
    class Counting(input: InputStream, private val onCount: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        private var reported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) add(it.toLong()) }

        private fun add(n: Long) {
            count += n
            if (count - reported >= STEP) {
                reported = count
                onCount(count)
            }
        }
    }

    private const val TIMEOUT_MS = 30_000
    private const val BUFFER = 64 * 1024
    private const val STEP = 64L * 1024
}
```

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:compileDebugKotlin detekt
```
**Expected.** `BUILD SUCCESSFUL`. (This checkout has no `local.properties`,
so `ANDROID_HOME` must be in the environment or `sdk.dir` in
`local.properties`. Do not commit `local.properties`.)

### Step 3.2 `Proot.kt`

**Goal.** One class that answers "where is PRoot, and is it installed?", and
that also knows how to use a bundled debug copy.

**Files touched.** `app/src/main/java/com/gotcha/shell/runtime/Proot.kt`
(new).

**Exact content.**

```kotlin
package com.gotcha.shell.runtime

import java.io.File

/**
 * Where the Linux runtime is. PRoot (GPL-2.0), talloc (LGPL-3.0) and
 * libandroid-shmem (BSD-3) are not part of this APK: they are downloaded on
 * first use by [ProotInstaller] and run as a separate process. See
 * docs/licensing.md before changing anything here.
 *
 * The files land in [dir], under filesDir, which targetSdk 28 lets us
 * execute from — the same reason the rootfs works. nativeLibraryDir is not
 * an option: the package manager owns it and the app cannot write there.
 *
 * The version marker is written last, so a directory without it is
 * incomplete and treated as absent, exactly as [Rootfs] does.
 *
 * [bundledDir] is non-null only in a debug build made with
 * `-PbundleProot=true`, where PRoot is in the APK as `libproot.so` for
 * offline testing. Such a build must never be given to anyone.
 */
class Proot(private val filesDir: File, private val bundledDir: File? = null) {

    val dir = File(filesDir, "proot")
    val staging = File(filesDir, "proot-staging")
    private val marker = File(filesDir, "proot-version")

    private val bundled: Boolean
        get() = bundledDir != null && File(bundledDir, BUNDLED_BINARY).canExecute()

    /** The PRoot executable to run. */
    val binary: File
        get() = if (bundled) File(bundledDir, BUNDLED_BINARY) else File(dir, "proot")

    /** PRoot's own loader, passed to it as PROOT_LOADER. */
    val loader: File
        get() = if (bundled) File(bundledDir, BUNDLED_LOADER) else File(dir, "loader")

    /** Goes first on LD_LIBRARY_PATH: holds libtalloc.so and libandroid-shmem.so. */
    val libDir: File
        get() = if (bundled) requireNotNull(bundledDir) else dir

    /** For example "5.1.107.91-1"; null when the runtime is not installed. */
    val version: String?
        get() = when {
            bundled -> BUNDLED_VERSION
            else -> marker.takeIf { it.isFile }?.readText()?.trim()
                ?.takeIf { it.isNotEmpty() && File(dir, "proot").canExecute() }
        }

    val isReady: Boolean get() = version != null

    fun markReady(version: String) = marker.writeText(version)

    /** Removes the installed runtime and any staging left by a failed install. */
    fun delete() {
        marker.delete()
        Rootfs.deleteTree(dir)
        Rootfs.deleteTree(staging)
    }

    companion object {
        /** Must be in the downloaded bundle, and are made executable. */
        val REQUIRED = listOf("proot", "loader")

        private const val BUNDLED_BINARY = "libproot.so"
        private const val BUNDLED_LOADER = "libprootloader.so"
        private const val BUNDLED_VERSION = "bundled-debug"
    }
}
```

**Failure modes pre-empted.** `File(bundledDir, …)` compiles with a
nullable `bundledDir` only because `bundled` has already proved it non-null
— Kotlin's smart cast does not reach across a custom getter, so if the
compiler complains use `File(bundledDir!!, …)`. `libDir` uses
`requireNotNull` for that reason. `dir` is `filesDir/proot`, which
`Rootfs.delete()` leaves alone (it only removes names starting with
`rootfs`) — deliberate: resetting the Linux system must not throw away the
runtime.

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:compileDebugKotlin detekt
```
**Expected.** `BUILD SUCCESSFUL`.

### Step 3.3 `ProotInstaller.kt`

**Goal.** Download, verify, unpack atomically. This is the
security-critical file in the whole change: it fetches an executable and the
app then runs it.

**Files touched.**
`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt` (new).

**Exact content.**

```kotlin
package com.gotcha.shell.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Installs the Linux runtime: PRoot, its loader, libtalloc and
 * libandroid-shmem. Those are GPL-2.0, LGPL-3.0 and BSD-3 licensed and are
 * deliberately not in this APK (docs/licensing.md); the APK carries only the
 * URL and the SHA-256 below, which travel under its own signature.
 *
 * Modelled on [RootfsInstaller]: download, check the pin, unpack into a
 * staging directory, then one rename into place, so a half-installed runtime
 * is never visible as installed.
 *
 * The URL and checksum are constructor parameters so tests can serve a
 * bundle from localhost; nothing in the app passes them.
 */
class ProotInstaller(
    private val proot: Proot,
    private val cacheDir: File,
    private val url: String = URL_STRING,
    private val expectedSha256: String = SHA256,
    private val version: String = VERSION,
) {

    @Volatile var isInstalling = false
        private set

    /**
     * Installs the runtime, or returns at once when it is already there.
     * Throws IllegalStateException with a reason, or IOException, otherwise.
     */
    @Synchronized
    fun install(progress: Download.Progress) {
        if (proot.isReady) return
        isInstalling = true
        try {
            val archive = File(cacheDir, ARCHIVE_NAME)
            try {
                Download.fetch(url, archive, PHASE_DOWNLOAD, progress)
                progress.report(PHASE_VERIFY, 0, -1)
                val actual = Download.sha256(archive)
                check(actual == expectedSha256) { "Runtime checksum mismatch: got $actual" }
                progress.report(PHASE_INSTALL, 0, -1)
                unpack(archive)
            } finally {
                archive.delete()
            }
        } finally {
            isInstalling = false
        }
    }

    private fun unpack(archive: File) {
        Rootfs.deleteTree(proot.staging)
        check(proot.staging.mkdirs()) { "Could not create the staging directory" }
        extract(archive, proot.staging)
        Proot.REQUIRED.forEach { name ->
            val file = File(proot.staging, name)
            check(file.isFile) { "The runtime archive has no $name" }
            // Owner only: nothing outside this app may read, write or run it.
            check(file.setExecutable(true, true)) { "Could not make $name executable" }
        }
        proot.delete()
        check(proot.staging.renameTo(proot.dir)) { "Could not move the runtime into place" }
        proot.markReady(version)
    }

    /**
     * Unpacks our own flat archive. It has regular files and directories and
     * nothing else; a symlink or an absolute path in it means the file is not
     * the one whose checksum we pinned, so it is refused rather than handled.
     */
    private fun extract(archive: File, root: File) {
        archive.inputStream().buffered().use { raw ->
            val tar = TarArchiveInputStream(GZIPInputStream(raw))
            for (entry in generateSequence { tar.nextEntry }) {
                val name = entry.name.removePrefix("./")
                check(!name.startsWith("/") && !name.contains("..")) { "Bad entry ${entry.name}" }
                if (name.isEmpty()) continue
                val dest = File(root, name)
                when {
                    entry.isDirectory -> dest.mkdirs()
                    entry.isFile -> {
                        dest.parentFile?.mkdirs()
                        dest.outputStream().use { tar.copyTo(it) }
                        dest.setReadable(true, true)
                        dest.setWritable(true, true)
                    }
                    else -> error("Bad entry ${entry.name}")
                }
            }
        }
    }

    companion object {
        /** PRoot version and bundle revision. Goes into the marker file. */
        const val VERSION = "5.1.107.91-1"

        /** Progress phases, also named in IInstallCallback's documentation. */
        const val PHASE_DOWNLOAD = "download-runtime"
        const val PHASE_VERIFY = "verify-runtime"
        const val PHASE_INSTALL = "install-runtime"

        // Release asset of samosa-ai-com/gotcha-proot-dist, tag v5.1.107.91-1,
        // which is also the corresponding source for it. PRoot is GPL-2.0:
        // never add it to this APK (docs/licensing.md).
        private const val URL_STRING =
            "https://github.com/samosa-ai-com/gotcha-proot-dist/releases/download/" +
                "v5.1.107.91-1/gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz"
        private const val SHA256 = "PUT-THE-SHA256-FROM-STEP-2.4-HERE"

        private const val ARCHIVE_NAME = "proot-runtime.tar.gz"
    }
}
```

**The `SHA256` value is a placeholder.** Replace it with the 64 hex
characters printed by `scripts/build-bundle.sh` in step 2.4. Step 3.5's test
fails while it is still the placeholder, which is the intended behaviour: the
build must not be releasable with an unpinned download.

**Failure modes pre-empted.** `java.io.File.setExecutable`, not
`android.system.Os.chmod`, so the class runs under `testDebugUnitTest`.
`GZIPInputStream` wraps the file stream, then `TarArchiveInputStream` wraps
that — in that order. `generateSequence { tar.nextEntry }` is the idiom
already used in `RootfsInstaller`; `nextEntry` (not the deprecated
`nextTarEntry`) is correct for commons-compress 1.27.1.

### Step 3.4 Installer states

**Goal.** One vocabulary for the state of the runtime, used by the service,
the AIDL and Gotcha.

There is no state machine class: the state is derived, which is what keeps it
honest after a crash.

| State | How it is determined | What Gotcha shows |
|---|---|---|
| `not-installed` | `!proot.isReady && !installer.isInstalling` | "Enable Linux shell" (downloads ~250 KB) |
| `downloading` | `installer.isInstalling`, last phase `download-runtime` | progress bar, bytes |
| `verifying` | last phase `verify-runtime` | "Checking the download" |
| `installing` | last phase `install-runtime` | "Installing" |
| `installed` | `proot.isReady` | version, then the rootfs step |
| `failed` | `installRuntime` returned a message | the message, with Retry |

A failed install leaves `proot-staging` behind and no marker, so the next
attempt starts clean (`Rootfs.deleteTree(proot.staging)` at the top of
`unpack`). There is no resumable partial download: the bundle is a quarter of
a megabyte, and resuming a file we then hash is more code than re-fetching
it. The rootfs download, which is 60–100 MB, is the one that would deserve
resume, and it does not have it today either — out of scope here.

### Step 3.5 Unit tests

**Goal.** Prove the installer's behaviour, including its refusals, without a
phone.

**Files touched.**
- `app/src/test/java/com/gotcha/shell/ProotTest.kt` (new)
- `app/src/test/java/com/gotcha/shell/ProotInstallerTest.kt` (new)

**Exact content of `ProotTest.kt`.**

```kotlin
package com.gotcha.shell

import com.gotcha.shell.runtime.Proot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProotTest {
    @get:Rule val folder = TemporaryFolder()

    private fun installed(filesDir: File) {
        File(filesDir, "proot").mkdirs()
        File(filesDir, "proot/proot").apply { writeText("x") }.setExecutable(true, true)
        File(filesDir, "proot/loader").writeText("x")
        File(filesDir, "proot-version").writeText("5.1.107.91-1\n")
    }

    @Test fun `absent until the marker is written`() {
        val proot = Proot(folder.root)
        assertFalse(proot.isReady)
        installed(folder.root)
        assertTrue(proot.isReady)
        assertEquals("5.1.107.91-1", proot.version)
    }

    @Test fun `a marker without an executable is not ready`() {
        File(folder.root, "proot-version").writeText("5.1.107.91-1")
        assertFalse(Proot(folder.root).isReady)
    }

    @Test fun `delete removes the runtime and the marker`() {
        installed(folder.root)
        val proot = Proot(folder.root)
        proot.delete()
        assertFalse(proot.isReady)
        assertFalse(File(folder.root, "proot").exists())
        assertFalse(File(folder.root, "proot-version").exists())
    }

    @Test fun `a bundled debug copy wins and needs no marker`() {
        val native = folder.newFolder("native")
        File(native, "libproot.so").apply { writeText("x") }.setExecutable(true, true)
        File(native, "libprootloader.so").writeText("x")
        val proot = Proot(folder.newFolder("files"), native)
        assertTrue(proot.isReady)
        assertEquals("bundled-debug", proot.version)
        assertEquals(File(native, "libproot.so"), proot.binary)
        assertEquals(File(native, "libprootloader.so"), proot.loader)
        assertEquals(native, proot.libDir)
    }

    @Test fun `no bundled copy means the downloaded paths`() {
        val files = folder.newFolder("files2")
        val proot = Proot(files, folder.newFolder("empty"))
        assertEquals(File(files, "proot/proot"), proot.binary)
        assertFalse(proot.isReady)
    }
}
```

**Exact content of `ProotInstallerTest.kt`.**

```kotlin
package com.gotcha.shell

import com.gotcha.shell.runtime.Download
import com.gotcha.shell.runtime.Proot
import com.gotcha.shell.runtime.ProotInstaller
import com.sun.net.httpserver.HttpServer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream

class ProotInstallerTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var server: HttpServer
    private var body = ByteArray(0)

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/bundle.tar.gz") { exchange ->
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/missing") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    /** A bundle like the published one: flat files plus a licences directory. */
    private fun bundle(vararg names: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        TarArchiveOutputStream(GZIPOutputStream(out)).use { tar ->
            names.forEach { name ->
                val bytes = "contents of $name".toByteArray()
                tar.putArchiveEntry(TarArchiveEntry("./$name").apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    private fun installer(files: File, sha: String? = null): ProotInstaller {
        val archive = File(folder.newFolder(), "b.tar.gz").apply { writeBytes(body) }
        return ProotInstaller(
            Proot(files),
            folder.newFolder(),
            url("/bundle.tar.gz"),
            sha ?: Download.sha256(archive),
            "5.1.107.91-1",
        )
    }

    @Test fun `installs and marks ready`() {
        body = bundle("proot", "loader", "libtalloc.so", "libandroid-shmem.so", "licenses/proot-GPL-2.0.txt")
        val files = folder.newFolder()
        val phases = mutableListOf<String>()
        installer(files).install { phase, _, _ -> if (phases.lastOrNull() != phase) phases.add(phase) }

        val proot = Proot(files)
        assertTrue(proot.isReady)
        assertEquals("5.1.107.91-1", proot.version)
        assertTrue(proot.binary.canExecute())
        assertTrue(proot.loader.canExecute())
        assertTrue(File(proot.libDir, "libtalloc.so").isFile)
        assertTrue(File(proot.dir, "licenses/proot-GPL-2.0.txt").isFile)
        assertFalse(proot.staging.exists())
        assertEquals(listOf("verify-runtime", "install-runtime"), phases.filter { it != "download-runtime" })
    }

    @Test fun `refuses a bundle whose checksum does not match`() {
        body = bundle("proot", "loader")
        val files = folder.newFolder()
        val error = runCatching { installer(files, "0".repeat(64)).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error!!.message!!.contains("checksum mismatch"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `refuses a bundle without the loader`() {
        body = bundle("proot")
        val files = folder.newFolder()
        val error = runCatching { installer(files).install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("no loader"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `reports a server error instead of installing`() {
        body = bundle("proot", "loader")
        val files = folder.newFolder()
        val installer = ProotInstaller(Proot(files), folder.newFolder(), url("/missing"), "0".repeat(64))
        val error = runCatching { installer.install { _, _, _ -> } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("HTTP 404"))
        assertFalse(Proot(files).isReady)
    }

    @Test fun `a second install does nothing`() {
        body = bundle("proot", "loader")
        val files = folder.newFolder()
        installer(files).install { _, _, _ -> }
        val stamp = Proot(files).binary.lastModified()
        installer(files, "0".repeat(64)).install { _, _, _ -> } // a wrong pin is never reached
        assertEquals(stamp, Proot(files).binary.lastModified())
    }

    @Test fun `the pinned url and checksum are real`() {
        // Fails while ProotInstaller still carries the placeholder checksum.
        val default = ProotInstaller(Proot(folder.newFolder()), folder.newFolder())
        val url = ProotInstaller::class.java.getDeclaredField("url")
            .apply { isAccessible = true }.get(default) as String
        val sha = ProotInstaller::class.java.getDeclaredField("expectedSha256")
            .apply { isAccessible = true }.get(default) as String
        assertTrue(url.startsWith("https://"))
        assertTrue(sha.matches(Regex("[0-9a-f]{64}")))
    }
}
```

**Failure modes pre-empted.** `HttpServer` is in the JDK
(`jdk.httpserver`), no dependency needed. The last test reads the private
fields by reflection because the constants are private; if that is rejected
by the toolchain, make `URL_STRING` and `SHA256` `internal const val` in the
companion and read them directly instead. `TarArchiveEntry("./name")` with
`size` set is required or `write` throws.

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew testDebugUnitTest detekt
```
**Expected.** `BUILD SUCCESSFUL`, with `the pinned url and checksum are
real` **failing** until step 2.4's real SHA-256 is pasted into
`ProotInstaller.kt`. Paste it, re-run, then expect a clean
`BUILD SUCCESSFUL`.

### Step 3.6 Optional: move `RootfsInstaller` onto `Download`

**Goal.** Remove the duplicated download and hash plumbing.

**Do this only after phase 7 is shipped and working.** It touches the
working rootfs install path for no functional gain, and if it goes wrong the
symptom is a broken 60–100 MB download on a phone.

When doing it: delete `RootfsInstaller.download`, `RootfsInstaller.sha256`
and `RootfsInstaller.CountingStream`; replace the body of `install`'s first
two statements with
`Download.fetch(URL_STRING, tarball, "download", progress)` and
`Download.sha256(tarball)`; change the `Progress` parameter type to
`Download.Progress`; keep `RootfsInstaller.sha256` as a thin delegate if any
test calls it. Then `./gradlew testDebugUnitTest` and a real-phone rootfs
install.

---

## Phase 4 — Wiring, with PRoot still bundled

After this phase the app *uses* `Proot` and `ProotInstaller`, but the
release APK is byte-for-byte equivalent to 0.1.2's: the new
`bundleProot` property defaults to **true**, so PRoot is still compiled and
packaged and the bundled path is taken at runtime. That is deliberate — it
separates "does the new code work" from "does removing PRoot work", and each
can be tested on a phone on its own.

### Step 4.1 The `bundleProot` property and the CMake option

**Goal.** One switch that decides whether the APK carries PRoot. It is
introduced here in its old position (on) so that phase 5 is a one-word
change.

**Files touched.** `app/build.gradle.kts`, `app/src/main/cpp/CMakeLists.txt`.

**`app/build.gradle.kts`** — add after the `presentSigningKeys` check and
before `android {`:

```kotlin
// PRoot (GPL-2.0), talloc (LGPL-3.0) and libandroid-shmem (BSD-3) are not
// part of this product: they are downloaded at first use and run as a
// separate process (docs/licensing.md). A developer can still build a debug
// APK that carries its own copy for offline work with -PbundleProot=true.
// Phase 5 of docs/implementation-plan-closed-source.md flips the default.
val bundleProot = (project.findProperty("bundleProot") as String? ?: "true").toBoolean()
```

In `defaultConfig`, after `ndk.abiFilters += "arm64-v8a"`:

```kotlin
        externalNativeBuild.cmake.arguments += "-DGOTCHA_BUNDLE_PROOT=${if (bundleProot) "ON" else "OFF"}"
```

In **both** `buildTypes` blocks, next to the existing `buildConfigField`
lines:

```kotlin
            buildConfigField("boolean", "BUNDLED_PROOT", bundleProot.toString())
```

**Failure modes pre-empted.** This is Kotlin DSL (`.kts`), not Groovy:
`project.findProperty(...)` returns `Any?`, so the cast and the default are
both needed, and `"true".toBoolean()` is `kotlin.text.toBoolean`. If
`arguments +=` is rejected, use `arguments("-DGOTCHA_BUNDLE_PROOT=ON")` —
the DSL has both forms. `buildConfigField`'s third argument is a *string of
Java source*, so a boolean must be passed as `"true"` / `"false"`, which is
what `bundleProot.toString()` gives. `buildFeatures.buildConfig = true` is
already set.

**`app/src/main/cpp/CMakeLists.txt`** — two insertions, no reindentation
(CMake ignores indentation, so do not re-indent the guarded block).

Insert after the `arm64-v8a` guard and before `set(PROJECT_ROOT ...)`:

```cmake
# PRoot, talloc and libandroid-shmem are GPL-2.0, LGPL-3.0 and BSD-3. They
# are NOT part of the shipped APK: the app downloads them at first use and
# runs PRoot as a separate process (see docs/licensing.md). Only a local
# debug build made with -PbundleProot=true compiles them, so that a developer
# can work offline. Never turn this on for anything anyone else receives.
option(GOTCHA_BUNDLE_PROOT "Build and package PRoot, talloc and libandroid-shmem" OFF)
```

Then move `shellspawn` — our own code, always built — above the guard and
give it its own link options, and wrap everything else. Before:

```cmake
add_library(shellspawn SHARED shell_spawn.c)

add_library(talloc SHARED "${TALLOC_ROOT}/talloc.c")
```

After:

```cmake
add_library(shellspawn SHARED shell_spawn.c)
# 16 KB-aligned LOAD segments, for phones with a 16 KB page size.
target_link_options(shellspawn PRIVATE "-Wl,-z,max-page-size=16384")

if(NOT GOTCHA_BUNDLE_PROOT)
    message(STATUS "GOTCHA_BUNDLE_PROOT=OFF: PRoot, talloc and libandroid-shmem are not built")
    return()
endif()

if(NOT EXISTS "${PROOT_ROOT}/cli/cli.c")
    message(FATAL_ERROR "third_party/proot is empty; run: git submodule update --init --recursive")
endif()

add_library(talloc SHARED "${TALLOC_ROOT}/talloc.c")
```

And at the end of the file, drop `shellspawn` from the loop (it now has its
own line). Before:

```cmake
foreach(target shellspawn talloc android-shmem prootloader proot proot-carrier prootloader-carrier)
```
After:
```cmake
foreach(target talloc android-shmem prootloader proot proot-carrier prootloader-carrier)
```

**Failure modes pre-empted.** `return()` in a top-level `CMakeLists.txt`
ends processing of that file, which is exactly what is wanted and is valid
in CMake 3.22. If a future CMake objects, replace the `if(NOT …) return()`
with an `if(GOTCHA_BUNDLE_PROOT)` that opens before `add_library(talloc …)`
and an `endif()` as the last line of the file — again without re-indenting.
`PROOT_ROOT` is defined above the guard because the `set(PROJECT_ROOT …)`
block comes first; keep that order.

**Verify.**
```bash
git submodule update --init --recursive
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:assembleDebug
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep 'lib/arm64-v8a'
```
**Expected.** Five libraries, as today: `libshellspawn.so`, `libproot.so`,
`libprootloader.so`, `libtalloc.so`, `libandroid-shmem.so`.

```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:assembleDebug -PbundleProot=false
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -c 'lib/arm64-v8a'
```
**Expected.** `1` — only `libshellspawn.so`. If the count is still 5, the
build was up to date and did not re-run CMake: add `--rerun-tasks`, or
`rm -rf app/.cxx app/build`.

> **Requires NDK 28.2.13676358**, which is not installed on this
> workstation. Install it, or expect AGP to fail with "NDK not configured".

### Step 4.2 `ShellRuntime` execs the installed PRoot

**Goal.** Run the downloaded binary instead of the one in
`nativeLibraryDir`.

**Files touched.**
`app/src/main/java/com/gotcha/shell/runtime/ShellRuntime.kt`.

Four edits.

**(1)** The constructor. Before:
```kotlin
class ShellRuntime(private val context: Context, val rootfs: Rootfs) {
```
After:
```kotlin
class ShellRuntime(private val context: Context, val rootfs: Rootfs, val proot: Proot) {
```

**(2)** The first line of `spawn`. Before:
```kotlin
        check(rootfs.isReady) { "No rootfs installed" }
```
After:
```kotlin
        // Separate messages: Gotcha tells them apart and offers the right
        // next step (download the runtime, or install the Linux system).
        check(proot.isReady) { "No Linux runtime installed" }
        check(rootfs.isReady) { "No rootfs installed" }
```

**(3)** The PRoot executable in `argv`. Before:
```kotlin
            add(File(nativeDir, "libproot.so").absolutePath)
```
After:
```kotlin
            add(proot.binary.absolutePath)
```

**(4)** The environment. Before:
```kotlin
        env["LD_LIBRARY_PATH"] = nativeDir.absolutePath
        env["PROOT_TMP_DIR"] = prootTmp.absolutePath
        env["PROOT_LOADER"] = File(nativeDir, "libprootloader.so").absolutePath
```
After:
```kotlin
        // The runtime's own directory first: it holds libtalloc.so and
        // libandroid-shmem.so, which PRoot needs by name and which no other
        // directory on the phone provides. nativeDir stays for our own
        // libraries. LD_LIBRARY_PATH is searched before a binary's DT_RUNPATH.
        env["LD_LIBRARY_PATH"] = "${proot.libDir.absolutePath}:${nativeDir.absolutePath}"
        env["PROOT_TMP_DIR"] = prootTmp.absolutePath
        env["PROOT_LOADER"] = proot.loader.absolutePath
```

`nativeDir` is still used, so leave its declaration alone.

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:compileDebugKotlin
```
**Expected.** It **fails**, because `ShellService` does not yet pass the
third argument. Step 4.3 fixes that; do the two together.

### Step 4.3 `ShellService`

**Goal.** Own the runtime installer, report its state, offer it over AIDL,
and install it quietly for clients that do not know to ask.

**Files touched.** `app/src/main/java/com/gotcha/shell/ShellService.kt`.

**(1) Imports.** Add, in alphabetical order among the existing
`com.gotcha.shell.runtime.*` imports:
```kotlin
import com.gotcha.shell.runtime.Proot
import com.gotcha.shell.runtime.ProotInstaller
```

**(2) Fields.** After `private lateinit var rootfs: Rootfs`:
```kotlin
    private lateinit var proot: Proot
    private lateinit var prootRuntime: ProotInstaller
```

**(3) `onCreate`.** Before:
```kotlin
        rootfs = Rootfs(filesDir)
        runtime = ShellRuntime(this, rootfs)
```
After:
```kotlin
        rootfs = Rootfs(filesDir)
        // A debug build made with -PbundleProot=true carries PRoot in the
        // APK for offline work; a release build never does, so this is null
        // and the runtime is the downloaded one (docs/licensing.md).
        proot = Proot(filesDir, File(applicationInfo.nativeLibraryDir).takeIf { BuildConfig.BUNDLED_PROOT })
        prootRuntime = ProotInstaller(proot, cacheDir)
        runtime = ShellRuntime(this, rootfs, proot)
```

**(4) `getInfo`.** Add, after `maxSessions = sessions.max`:
```kotlin
                runtimeVersion = proot.version
                runtimeReady = runtimeVersion != null
```

**(5) The new Binder method.** Add at the end of the `binder` object, after
`exportFile`:
```kotlin
        override fun installRuntime(callback: IInstallCallback?): String? {
            enforceCaller()
            return work.around {
                try {
                    prootRuntime.install { phase, done, total ->
                        // A client that went away must not stop the install.
                        try {
                            callback?.onProgress(phase, done, total)
                        } catch (_: RemoteException) {
                            Unit
                        }
                    }
                    null
                } catch (e: IOException) {
                    "Runtime install failed: ${e.message}"
                } catch (e: IllegalStateException) {
                    "Runtime install failed: ${e.message}"
                }
            }
        }
```

**(6) Quiet install for older clients.** Add this private method next to
`dataBytes()`:
```kotlin
    /**
     * Makes sure the Linux runtime is there, fetching it if not. PRoot is not
     * part of this APK (docs/licensing.md) and a client speaking interface
     * version 3 or earlier does not know to ask for it, so every entry point
     * that needs it installs it first. It is about 250 KB, so this is a short
     * wait, not the rootfs download.
     */
    private fun ensureRuntime() {
        if (proot.isReady) return
        try {
            prootRuntime.install { _, _, _ -> }
        } catch (e: IOException) {
            error("Could not install the Linux runtime: ${e.message}")
        } catch (e: IllegalStateException) {
            error("Could not install the Linux runtime: ${e.message}")
        }
    }
```

**(7) Call it.** Five one-line insertions.

- `run`: `return work.around { runner.run(request) }` becomes
  ```kotlin
            return work.around {
                ensureRuntime()
                runner.run(request)
            }
  ```
- `startJob`: insert `ensureRuntime()` between `enforceCaller()` and
  `return jobs.start(request)`.
- `importFile`: `return work.around { files.import(source, guestPath) }`
  becomes
  ```kotlin
            return work.around {
                ensureRuntime()
                files.import(source, guestPath)
            }
  ```
- `repair`: insert `ensureRuntime()` as the first line inside its
  `work.around { … }`, before `RootfsConfig.apply(…)`.
- `openPtySession`: insert `ensureRuntime()` as the first line of the
  method, **above** `work.begin()`, so a failed download does not leak a
  work token.

- `install`: insert `ensureRuntime()` inside its `try`, immediately before
  `sessions.closeAll()`. The runtime has to exist before a rootfs is any
  use, and this is what makes an old Gotcha's "Install Linux" button do the
  whole job.

**(8) The version.** Before:
```kotlin
        const val INTERFACE_VERSION = 3
```
After:
```kotlin
        const val INTERFACE_VERSION = 4
```

**Failure modes pre-empted.** `java.io.File` is already imported in this
file; `BuildConfig` is in the same package, so it needs no import.
`CallerCheckCoverageTest` fails if `installRuntime` does not call
`enforceCaller()` as its first statement — that is the point of that test,
so do not reorder it.

### Step 4.4 AIDL: interface version 4

**Goal.** Let Gotcha see and drive the runtime install. Additive only.

**Files touched.** `app/src/main/aidl/com/gotcha/shell/ShellInfo.aidl`,
`IShellService.aidl`, `IInstallCallback.aidl`.

**`ShellInfo.aidl`** — append inside the parcelable, after `maxSessions`:
```java
    // Added in interface version 4.

    /** True when the Linux runtime (PRoot, downloaded separately) is installed. */
    boolean runtimeReady;
    /** For example "5.1.107.91-1"; null when the runtime is not installed. */
    @nullable String runtimeVersion;
```

**`IShellService.aidl`** — append at the end of the interface, after
`closeSession`:
```java
    // Added in interface version 4.

    /**
     * Downloads, verifies and installs the Linux runtime (PRoot), which is
     * not part of the companion's APK. Blocks until done; progress goes to
     * callback with the phases "download-runtime", "verify-runtime" and
     * "install-runtime". Returns null on success, or an error message.
     * Returns null immediately when it is already installed.
     *
     * Calling it is optional: every call that needs the runtime installs it
     * first anyway. It exists so the user can be shown progress instead of
     * a command that takes an unexplained extra few seconds.
     */
    @nullable String installRuntime(IInstallCallback callback);
```

**`IInstallCallback.aidl`** — widen the comment (a comment-only change, but
it changes the file's bytes, so Gotcha's `shell-interface.lock` hash must be
updated with the rest in phase 6):
```java
    /**
     * phase is "download", "verify", "extract" or "configure" for the Linux
     * system, or "download-runtime", "verify-runtime" or "install-runtime"
     * for the runtime. total is -1 when unknown.
     */
    void onProgress(String phase, long done, long total);
```

**Order rules.** New fields go at the **end** of the parcelable and new
methods at the **end** of the interface. Reordering or renaming anything
above them silently breaks a Gotcha built against version 3.

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew testDebugUnitTest detekt lintDebug
```
**Expected.** `BUILD SUCCESSFUL`. If AIDL compilation complains about
`@nullable`, check the spelling: lower case, as in the existing files.

### Step 4.5 On-phone check for this phase

With `bundleProot` still true, install the debug APK on an arm64 phone and
run a command through the test client. It must behave exactly as 0.1.2 did,
and `getInfo` must report `runtimeVersion = "bundled-debug"`.

Then, on the same phone, build with `-PbundleProot=false`, install, and run
a command: the runtime must download (watch `logcat`), land in
`/data/data/com.gotcha.shell/files/proot/`, and the command must work.

```bash
adb shell run-as com.gotcha.shell ls -l files/proot files/proot-version
```
**Expected.** `proot`, `loader`, `libtalloc.so`, `libandroid-shmem.so`,
`licenses/`, `SOURCE.txt`, and a marker file containing `5.1.107.91-1`.
`proot` must be mode `-rwx------`.

---

## Phase 5 — Remove PRoot from the product

This is the phase that changes what we hand people. It is deliberately last
among the app changes, and it is three independent things: flip the default,
add a guard that cannot be forgotten, and make CI enforce the new rule
instead of the old one.

### Step 5.1 Flip the default

**Files touched.** `app/build.gradle.kts`.

Before:
```kotlin
val bundleProot = (project.findProperty("bundleProot") as String? ?: "true").toBoolean()
```
After:
```kotlin
val bundleProot = (project.findProperty("bundleProot") as String? ?: "false").toBoolean()
```

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:assembleDebug --rerun-tasks
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep 'lib/arm64-v8a'
```
**Expected.** One line: `lib/arm64-v8a/libshellspawn.so`.

### Step 5.2 Refuse `-PbundleProot=true` for a release build

**Goal.** Make the one dangerous combination impossible to reach by
accident.

**Files touched.** `app/build.gradle.kts`, right after the `bundleProot`
line.

```kotlin
// A released APK must never carry PRoot: it is GPL-2.0, and distributing its
// bytes would put the whole product's licensing in question
// (docs/licensing.md). A debug build may carry it for offline work; a
// release build may not, so refuse the combination outright rather than
// trust a reviewer to notice it.
if (bundleProot) {
    val releaseTasks = gradle.startParameter.taskNames.filter { it.contains("elease") }
    check(releaseTasks.isEmpty()) {
        "bundleProot=true cannot be combined with a release task (${releaseTasks.joinToString()}). " +
            "PRoot is GPL-2.0 and must never ship in a released APK; see docs/licensing.md."
    }
}
```

**Verify.**
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:assembleRelease -PbundleProot=true
```
**Expected.** The build fails at configuration time with that message.
(Without a keystore in `local.properties` a release build also produces an
unsigned APK; that is unrelated and expected here.)

### Step 5.3 The hard guard: a Gradle task that fails the release build

**Goal.** Whatever anyone does to the CMake files, the source sets, the
packaging options or a future dependency, a release APK containing one of
those four files does not get built.

**Files touched.** `app/build.gradle.kts`, appended at the **end** of the
file, after the `dependencies { … }` block.

```kotlin
// The licence boundary, enforced. Not a style check: if one of these ever
// appears in a release APK, the product is distributing GPL or LGPL binaries
// and docs/licensing.md is no longer true. The CMake option is supposed to
// prevent it; this proves it, from the artefact rather than from the build
// configuration, so it also catches a dependency or an asset that smuggles
// one in.
val forbiddenApkLibs = listOf("libproot.so", "libprootloader.so", "libtalloc.so", "libandroid-shmem.so")

val checkReleaseApkLicences = tasks.register("checkReleaseApkLicences") {
    group = "verification"
    description = "Fails when a release APK contains a GPL or LGPL binary."
    val apkDir = layout.buildDirectory.dir("outputs/apk/release")
    val forbidden = forbiddenApkLibs
    doLast {
        val dir = apkDir.get().asFile
        val apks = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".apk") }
        if (apks.isEmpty()) {
            throw GradleException("No release APK to check in $dir")
        }
        apks.forEach { apk ->
            val hits = java.util.zip.ZipFile(apk).use { zip ->
                zip.entries().toList().map { it.name }
                    .filter { name -> forbidden.any { name == it || name.endsWith("/$it") } }
            }
            if (hits.isNotEmpty()) {
                throw GradleException(
                    "${apk.name} contains ${hits.joinToString()}. PRoot, its loader, talloc and " +
                        "libandroid-shmem are GPL-2.0, LGPL-3.0 and BSD-3 licensed and must never " +
                        "ship in this APK. See docs/licensing.md."
                )
            }
            logger.lifecycle("Licence check: ${apk.name} carries no GPL or LGPL binary")
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    finalizedBy(checkReleaseApkLicences)
}
```

**Failure modes pre-empted.** `zip.entries().toList()` works because the
Kotlin standard library has `Enumeration<T>.toList()`. `GradleException` and
`layout` need no import in a `.kts` build script. `finalizedBy` runs the
task after `assembleRelease` and a failure in it fails the build, which is
what is wanted; `dependsOn` would run it before the APK exists. The task is
registered at the end of the file so `forbiddenApkLibs` is in scope.
`tasks.matching { … }.configureEach` avoids depending on when AGP creates
`assembleRelease`; `tasks.named("assembleRelease")` would fail during
configuration.

**Verify — the negative case must be seen to fail.** Do this once, and undo
it:
```bash
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:assembleRelease
# expected: "Licence check: app-release.apk carries no GPL or LGPL binary"

# now prove the guard bites: put a fake libproot.so into the APK
mkdir -p /tmp/fake/lib/arm64-v8a && : > /tmp/fake/lib/arm64-v8a/libproot.so
( cd /tmp/fake && zip -q -r $OLDPWD/app/build/outputs/apk/release/app-release.apk lib )
ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:checkReleaseApkLicences
# expected: FAILURE, "app-release.apk contains lib/arm64-v8a/libproot.so ..."
rm -rf /tmp/fake && ANDROID_HOME=$HOME/Android/Sdk ./gradlew :app:assembleRelease --rerun-tasks
```

A guard that has never been seen to fail is not a guard.

### Step 5.4 Invert the CI check

**Goal.** `.github/workflows/release.yml` today **requires** the four
binaries. It must forbid them.

**Files touched.** `.github/workflows/release.yml`. Four edits.

**(1) The checkout no longer needs the submodules.** Before:
```yaml
          # PRoot and libandroid-shmem are submodules; the release has to be
          # built from (and traceable to) the exact commits recorded here.
          submodules: recursive
```
After:
```yaml
          # No submodules: a release build does not compile PRoot,
          # libandroid-shmem or talloc at all. They are downloaded by the app
          # at first use from samosa-ai-com/gotcha-proot-dist, which holds
          # their source. See docs/licensing.md.
```

**(2) The library check.** Before:
```yaml
          for lib in libproot.so libprootloader.so libtalloc.so libandroid-shmem.so libshellspawn.so; do
            if ! unzip -l "$APK" | grep -q "lib/arm64-v8a/$lib"; then
              echo "::error::APK is missing lib/arm64-v8a/$lib"
              exit 1
            fi
          done
```
After:
```yaml
          # The licence boundary (docs/licensing.md). PRoot is GPL-2.0 and is
          # downloaded at first use; none of these may be in the APK. The
          # Gradle task checkReleaseApkLicences checks the same thing during
          # the build; this is the second lock, on the published artefact.
          for lib in libproot.so libprootloader.so libtalloc.so libandroid-shmem.so; do
            if unzip -l "$APK" | grep -q "lib/arm64-v8a/$lib"; then
              echo "::error::APK contains lib/arm64-v8a/$lib. PRoot and its libraries are GPL/LGPL and must never ship in the APK (docs/licensing.md)."
              exit 1
            fi
          done
          if ! unzip -l "$APK" | grep -q "lib/arm64-v8a/libshellspawn.so"; then
            echo "::error::APK is missing lib/arm64-v8a/libshellspawn.so"
            exit 1
          fi
          if unzip -l "$APK" | grep -c 'lib/arm64-v8a/' | grep -qv '^1$'; then
            echo "::error::The APK has native libraries other than libshellspawn.so:"
            unzip -l "$APK" | grep 'lib/arm64-v8a/'
            exit 1
          fi
```

**(3) The release notes.** Before:
```yaml
            echo "PRoot (GPL-2.0) and talloc (LGPL-3.0-or-later) are built from \`third_party/\` with the CMake files in \`app/src/main/cpp/\`; local changes are listed in \`third_party/README.md\`."
            echo
            git submodule status --recursive | sed 's/^[ +-]*\([0-9a-f]*\) \(.*\)$/- `\2` at `\1`/'
```
After:
```yaml
            echo "This APK contains no GPL or LGPL code. The Linux runtime (PRoot, GPL-2.0; talloc, LGPL-3.0-or-later; libandroid-shmem, BSD-3-Clause) is downloaded by the app on first use from https://github.com/samosa-ai-com/gotcha-proot-dist, which is also its complete corresponding source. See \`docs/licensing.md\`."
            echo
            echo "Runtime bundle pinned by this build:"
            grep -A2 'private const val URL_STRING' app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt \
              | sed 's/^/    /'
```

**(4) The heading above it.** Change
`### Third-party sources in this build` to
`### Third-party code and the Linux runtime`.

**Verify.** Push a branch and run the workflow with `workflow_dispatch`
(it builds and verifies without creating a release).
**Expected.** Green, with the step summary showing the APK SHA-256, and no
step mentioning a missing `libproot.so`.

### Step 5.5 Prove absence, three ways

Keep all three. They fail for different reasons.

| Check | Catches |
|---|---|
| `checkReleaseApkLicences` (Gradle, step 5.3) | anything that reaches the APK, including from a dependency or an asset |
| the `for lib in …` loop in CI (step 5.4) | a published artefact built with a tampered Gradle file |
| `grep -c 'lib/arm64-v8a/'` equals 1 in CI | a *renamed* copy — `libpr00t.so` would pass the name list but not the count |

Ad-hoc, on any APK:
```bash
unzip -l Gotcha-Shell.apk | grep -E 'lib/|\.so'
unzip -p Gotcha-Shell.apk 'lib/arm64-v8a/libshellspawn.so' | strings | grep -ci proot
```
**Expected.** One `.so` line; and `0` — our spawner must not even mention
PRoot.

---

## Phase 6 — Gotcha-facing changes

These are changes to the **Gotcha** repository
(`/home/rishabh/github_projects/Gotcha`, package `com.gotcha`), not to this
one. They are specified here because this repository owns the interface.
Do them after phase 5 is merged, and release the two together.

### Step 6.1 The blocking compatibility problem — read this first

`Gotcha/app/src/main/java/com/gotcha/tools/CompanionShellBackend.kt:301`
rejects the companion on **inequality**:

```kotlin
            info.interfaceVersion != INTERFACE_VERSION ->
                CompanionMessages.versionMismatch(info.interfaceVersion, INTERFACE_VERSION)
```

and `Gotcha/app/shell-interface.lock` still pins `interfaceVersion=2` while
this repository is already at 3. So:

- A Gotcha that has not been updated **refuses** a companion at interface 4
  outright. There is no graceful degradation today.
- Shipping companion 0.2.0 without a matching Gotcha release turns the shell
  off for every user, regardless of PRoot.

Two things must therefore happen in Gotcha, in this order:

**(a) Make the check forward-compatible** (recommended, and worth doing even
if the rest slips):
```kotlin
            info.interfaceVersion < INTERFACE_VERSION ->
                CompanionMessages.versionMismatch(info.interfaceVersion, INTERFACE_VERSION)
```
A companion newer than Gotcha is fine: the interface is additive, so every
method and field Gotcha knows about is still there and still means the same
thing. That is the whole point of the additive rule, and the equality check
throws it away. Update `CompanionMessages.versionMismatch`'s wording to
"older than Gotcha expects" accordingly.

**(b) Take the new interface**: copy the three changed `.aidl` files and
re-pin.

### Step 6.2 Copy the interface and re-pin it

**Files touched.** `Gotcha/app/src/main/aidl/com/gotcha/shell/*.aidl`,
`Gotcha/app/shell-interface.lock`,
`Gotcha/app/src/main/java/com/gotcha/tools/CompanionShellBackend.kt`.

```bash
cd /home/rishabh/github_projects/Gotcha
cp ../Gotcha-Shell/app/src/main/aidl/com/gotcha/shell/*.aidl app/src/main/aidl/com/gotcha/shell/
cd app/src/main/aidl/com/gotcha/shell
cat $(ls *.aidl | LC_ALL=C sort) | sha256sum
```

Put that hash in `Gotcha/app/shell-interface.lock`, together with
`interfaceVersion=4` and the Gotcha-Shell commit, and set
`CompanionShellBackend.INTERFACE_VERSION = 4`.

**Verify.**
```bash
cd /home/rishabh/github_projects/Gotcha && ./gradlew testDebugUnitTest --tests '*ShellInterfacePinTest*'
```
**Expected.** Both tests pass. `ShellInterfacePinTest` is exactly the test
that fails if the copy and the pin disagree.

### Step 6.3 How Gotcha behaves before the runtime is installed

**Files touched.** `CompanionShellBackend.kt`, `CompanionShellManager.kt`,
`CompanionMessages.kt`, `CompanionShellState.kt`, `ui/LinuxShellScreen.kt`,
strings.

**(a) `ready()`** gains a case, before the rootfs one:
```kotlin
            !info.runtimeReady -> CompanionMessages.runtimeMissing(info.installing)
```
with a new `CompanionMessages.runtimeMissing`, modelled on
`rootfsMissing`, saying: the Linux runtime (about 250 KB) has not been
downloaded yet; the user can start it in Settings ▸ Linux shell; it needs an
internet connection.

**(b) The `IllegalStateException` branch in `guarded()`** maps the
companion's new message:
```kotlin
            e.message.orEmpty().contains("Linux runtime", ignoreCase = true) ->
                CompanionMessages.runtimeMissing(installing = false)
```
Put it next to the existing `"No rootfs"` branch. The companion's messages
are "No Linux runtime installed" and "Could not install the Linux runtime:
…", so matching on `Linux runtime` catches both.

**(c) `CompanionShellManager`** gains:
```kotlin
    /** Downloads the Linux runtime (PRoot), which is not part of the companion's APK. */
    suspend fun installRuntime(onProgress: (phase: String, done: Long, total: Long) -> Unit): String? =
        managing {
            val callback = object : IInstallCallback.Stub() {
                override fun onProgress(phase: String, done: Long, total: Long) = onProgress(phase, done, total)
            }
            link.call { it.installRuntime(callback) }
        }
```

**(d) `LinuxShellScreen`** shows the runtime as its own line above the Linux
system: state, version, and a button that calls `installRuntime`. The phase
strings to label are `download-runtime`, `verify-runtime`,
`install-runtime`. The screen's existing install flow should call
`installRuntime` first and `install` second, so progress is honest instead
of a stall inside `install`.

**(e) The licences screen.** Gotcha's open-source licences screen gains an
entry it did not have:
```
Linux runtime (downloaded separately, not part of either app)
  PRoot                 GPL-2.0-only
  talloc                LGPL-3.0-or-later
  libandroid-shmem      BSD-3-Clause
  Source: https://github.com/samosa-ai-com/gotcha-proot-dist
```
plus the companion's own notices (Mobile-Harness MIT, Apache Commons
Compress with its NOTICE). All user-facing text goes in string resources.

**(f) `<env>` line.** `CompanionStatus.line` has a branch for
`rootfsReady == false`; add one above it for a missing runtime, so the model
is told the truth and does not retry shell tools in a loop.

### Step 6.4 Gotcha's CHANGELOG

Record: the interface version Gotcha now speaks (4), the forward-compatible
version check, and that the companion downloads its Linux runtime rather
than shipping it.

### Step 6.5 What does **not** change in Gotcha

- The Pro check stays entirely in Gotcha (`ShellEntitlement`). The companion
  still answers any correctly signed Gotcha; it does no licence check. That
  decision is in `docs/plan.md` ("Pro access") and this change does not
  touch it.
- The APK-delivery flow (`docs/backend-download-spec.md`) is unaffected: the
  endpoint serves the companion APK, which is simply smaller now.

### Step 6.6 Contract points for the paid channel

Design against these; do not build them now.

| Contract point | Shape | Why it matters here |
|---|---|---|
| **Runtime pin rotation** | an endpoint, say `GET /v1/gotcha/shell/runtime`, returning `{version, url, sha256, size_bytes}` for the PRoot bundle | lets the pin change without shipping an APK; the APK keeps its own pin as the default and only *replaces* it with a backend answer that is served over HTTPS from the Samosa Air proxy. **The backend answer must never be trusted more than the built-in pin: accept it only if its `sha256` is 64 hex characters and the bundle matches it.** |
| **Pro gate on the APK** | existing `GET /v1/gotcha/shell/release` (`docs/backend-download-spec.md`) | unchanged; the APK is smaller and has no GPL content |
| **Pro gate on the runtime** | *deliberately none* | the bundle is public GPL software; gating its download would add nothing (anyone may have it) and would make first run depend on an auth round trip |
| **Entitlement** | `ShellEntitlement` in Gotcha | unchanged |

The one decision this leaves open is whether the runtime bundle is ever
served through the Samosa Air proxy instead of GitHub
([open question 3](#8-open-questions-for-the-user)). If it is, the proxy
must also serve, or link to, the corresponding source — the GPL obligation
follows the bytes to whoever hands them over.

---

## Phase 7 — Release and migration

### Step 7.1 Versions

**Files touched.** `app/build.gradle.kts`.

```kotlin
        versionCode = 5
        versionName = "0.2.0"
```

A minor bump, not a patch: the interface version changed and the APK's
contents changed materially.

### Step 7.2 Existing installs

What happens to a phone that has 0.1.2 with a working rootfs:

| Thing | What happens | Action needed |
|---|---|---|
| `nativeLibraryDir/libproot.so` and the other three | the package manager replaces the whole native library directory on update, so they are gone with no cleanup from us | none |
| `filesDir/rootfs/` | untouched; still valid, still works | none |
| `filesDir/proot/` | does not exist; the first command after the update downloads it (about 250 KB, a second or two) | none, but see below |
| `cacheDir/proot-tmp/` | harmless leftovers, reused | none |
| A Gotcha at interface 3 or less | refuses the companion outright (step 6.1) | **release Gotcha and the companion together** |

So the migration is: the first shell command after updating takes a couple of
seconds longer and needs a network. If the phone is offline at that moment,
the command fails with "Could not install the Linux runtime: …" and works
later. `ensureRuntime()` (step 4.3) is what makes this invisible; without it
every existing install would break until Gotcha was updated too.

**No cleanup code is needed or wanted.** Do not write a migration that
deletes anything in `nativeLibraryDir`: the app cannot write there, and
trying is the kind of thing that gets an app flagged.

### Step 7.3 `CHANGELOG.md`

Add at the top:

```markdown
## 0.2.0 (versionCode 5) - 2026-11-??, Binder interface version 4

### Licensing

- The companion's own code is now proprietary; `LICENSE` is no longer
  AGPL-3.0. See `docs/licensing.md`.
- **The APK contains no GPL or LGPL code.** PRoot (GPL-2.0), talloc
  (LGPL-3.0-or-later) and libandroid-shmem (BSD-3-Clause) are no longer
  built into it. The app downloads them on first use from
  `samosa-ai-com/gotcha-proot-dist`, which is also their complete
  corresponding source, verifies them against a SHA-256 pinned in this APK,
  and runs PRoot as a separate process.
- A release build fails if one of those binaries reaches the APK
  (`checkReleaseApkLicences`, plus a check in CI).

### Interface (version 4, additive)

- New `IShellService.installRuntime(IInstallCallback)`, appended at the end:
  downloads and verifies the Linux runtime. Returns null on success,
  otherwise a message. Optional — every call that needs the runtime installs
  it first anyway.
- `ShellInfo` gains `runtimeReady` and `runtimeVersion` at the end. A client
  built against version 3 reads them as `false` and `null`.
- `IInstallCallback.onProgress` can now report the phases
  `download-runtime`, `verify-runtime` and `install-runtime`. Only the
  documentation changed.

### App

- First use needs the internet for the runtime (about 250 KB) as well as for
  the Linux system. An offline phone can no longer start a shell at all.
- `reset()` keeps the runtime and deletes only the Linux system.
- A debug build can still bundle PRoot for offline work with
  `-PbundleProot=true`. Such a build must not be given to anyone.
```

### Step 7.4 Must be verified on a real arm64 phone

`AGENTS.md` is firm about this, and nothing below can be checked on an
x86_64 emulator or in CI. State plainly in the pull request which of these
were run and on what.

1. Fresh install of 0.2.0, no rootfs: `installRuntime` downloads, verifies
   and installs; `getInfo` reports `runtimeReady` and the version.
2. `install` then a `run`: `uname -a` in the guest.
3. **Update from 0.1.2 with an existing rootfs**: the first command
   downloads the runtime and succeeds; the rootfs is not touched.
4. `apt-get install -y python3` and `python3 -c 'print(1)'` — proves the
   downloaded PRoot's `--link2symlink` and the fake-root extensions still
   work, which is the main thing a different PRoot build would break.
5. An interactive session: `vim`, `htop`, resize. Proves the pty path and
   the loader.
6. SysV shared memory: `ipcs` or anything that calls `shmget` — this is the
   check that `libandroid-shmem.so`'s compiled-in tmp path is right, and the
   one thing a Termux-built bundle would have failed.
7. Airplane mode on a fresh install: a clear failure message, no crash, and
   a successful retry once the network is back.
8. Checksum refusal: with `adb`, replace the installed
   `files/proot/proot` and delete `files/proot-version`, then force an
   install against a tampered local HTTP server, and confirm the app refuses
   it. (Or trust `ProotInstallerTest`, which covers the same logic off the
   phone.)
9. `adb shell run-as com.gotcha.shell ls -l files/proot` — mode `0700`
   files, owned by the app.

### Step 7.5 Release

Tag `v0.2.0` on `main` after `development` is merged. The workflow builds,
verifies the signature, verifies the **absence** of the four binaries, and
attaches the APK. Nothing else changes in the release process.

---

## 5. Verification matrix

Run from the repository root. `ANDROID_HOME=$HOME/Android/Sdk` is needed
unless `local.properties` has `sdk.dir` (this checkout has no
`local.properties`; do not commit one).

| # | After step | Command | Expected |
|---|---|---|---|
| V1 | 1.1 | `grep -ci affero LICENSE` | `0` |
| V2 | 1.3 | `grep -n 'ship inside the APK' docs/plan.md` | no output |
| V3 | 1.5 | `ls app/src/main/assets/licenses/` | exactly `commons-compress-Apache-2.0.txt`, `commons-compress-NOTICE.txt`, `mobile-harness-MIT.txt` |
| V4 | 2.3 | `scripts/build-bundle.sh` in `gotcha-proot-dist` | a 64-hex SHA-256; archive under 1 MB; 8 members |
| V5 | 2.4 | `curl -fsSL <release url> \| sha256sum` | the same SHA-256 |
| V6 | 3.1–3.3 | `./gradlew :app:compileDebugKotlin detekt` | `BUILD SUCCESSFUL` |
| V7 | 3.5 | `./gradlew testDebugUnitTest` | all pass; `the pinned url and checksum are real` fails until the real SHA-256 is pasted in |
| V8 | 4.1 | `./gradlew :app:assembleDebug && unzip -l …/app-debug.apk \| grep -c 'lib/arm64-v8a'` | `5` (PRoot still bundled in this phase) |
| V9 | 4.1 | the same with `-PbundleProot=false --rerun-tasks` | `1` |
| V10 | 4.4 | `./gradlew testDebugUnitTest detekt lintDebug` | `BUILD SUCCESSFUL`; `CallerCheckCoverageTest` passes, proving `installRuntime` checks its caller |
| V11 | 4.5 | on a phone: run a command with `bundleProot=true` | unchanged behaviour; `runtimeVersion == "bundled-debug"` |
| V12 | 5.1 | `./gradlew :app:assembleDebug --rerun-tasks` then `unzip -l` | one `.so`: `libshellspawn.so` |
| V13 | 5.2 | `./gradlew :app:assembleRelease -PbundleProot=true` | configuration-time failure with the licence message |
| V14 | 5.3 | `./gradlew :app:assembleRelease` | `Licence check: app-release.apk carries no GPL or LGPL binary` |
| V15 | 5.3 | the deliberate-tampering recipe in step 5.3 | `checkReleaseApkLicences` **fails** |
| V16 | 5.4 | `workflow_dispatch` run of the release workflow | green; APK SHA-256 in the summary |
| V17 | 5.5 | `unzip -p …apk lib/arm64-v8a/libshellspawn.so \| strings \| grep -ci proot` | `0` |
| V18 | 6.2 | in Gotcha: `./gradlew testDebugUnitTest --tests '*ShellInterfacePinTest*'` | both tests pass with `interfaceVersion=4` |
| V19 | 7.1 | `./gradlew :app:assembleRelease` then `aapt2 dump badging` | `versionCode='5' versionName='0.2.0'` |
| V20 | 7.4 | the nine on-phone checks | all pass, on an arm64 phone, stated as such in the pull request |

What **cannot** be verified off a phone, and must not be claimed:
anything that starts PRoot (V11, V20), and therefore every statement about
whether the downloaded bundle actually runs. `AGENTS.md`: *"The runtime
cannot be exercised on x86_64 emulators… say so plainly when a change was
not run on one."*

Note for whoever executes this: the native build cannot be run in the
current checkout at all — the submodules are uninitialised and only NDK
27.2.12479018 is installed, not the required 28.2.13676358. Fix both before
phase 2.

---

## 6. Risks

| # | Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|---|
| R1 | **Gotcha at interface ≤3 refuses companion 0.2.0** (equality check, step 6.1) | certain if released alone | the shell stops working for everyone | release the two together; make Gotcha's check `<` instead of `!=` |
| R2 | First run now needs the internet for the runtime too | certain | a user offline at first use gets an error | `ensureRuntime` retries on every call; the message says what is missing; the download is ~250 KB |
| R3 | The GitHub release asset becomes unreachable (repository renamed, org changed, GitHub down) | low | no new install can start a shell | the pin is a constant in one file, so a new APK fixes it; the backend pin-rotation endpoint (§6.6) removes the need for an APK; **never** delete or re-tag a published bundle release |
| R4 | A downloaded executable is a new attack surface | — | arbitrary code as the app's uid | HTTPS, SHA-256 pinned inside the signed APK, atomic rename, `0700`, marker written last; no fallback path that runs an unverified file |
| R5 | A future contributor "fixes" offline first-run by bundling PRoot again | medium | the licensing position is lost silently | `checkReleaseApkLicences`, the CI check, the `grep -c` count check, `docs/licensing.md`, and the refusal in step 5.2 |
| R6 | The published bundle behaves differently from today's bundled build | low (same source, same flags) | guest breakage found late | it is built from the same submodule commit and the same CMake file; on-phone checks 4, 5 and 6 in step 7.4 target exactly this |
| R7 | 16 KB page alignment lost in the dist repo's build | low | crashes on 16 KB-page phones | `build-bundle.sh` checks every `LOAD` segment is `0x4000` aligned and fails otherwise |
| R8 | `filesDir` exec stops working | low while targetSdk is 28 | total | targetSdk stays 28 (`AGENTS.md`, `app/lint.xml`); the rootfs already depends on the same rule, so this is not a new dependency |
| R9 | `targetSdk` 28 becomes uninstallable on a future Android | rising, known | the product needs rearchitecting | already recorded in `docs/plan.md` "Known limits"; unchanged by this work |
| R10 | Google's developer verification for sideloaded apps (from late 2026) | medium | distribution blocked | already in `docs/plan.md`; both package names may need registering |
| R11 | Legal review rejects the proprietary `LICENSE` wording | medium | a rewrite, not a redesign | the boundary (separate process, no shipped GPL bytes) is what matters and is independent of the wording; get the review before tagging |
| R12 | Someone argues the downloaded PRoot plus our app is one combined work | low | a GPL claim against the product | we never distribute PRoot; the coupling is `execve` with arguments, which is the textbook separate-process case; `docs/licensing.md` records the rule so the practice matches the claim |
| R13 | Termux's PRoot upstream moves and our pinned fork rots | low, slow | missing fixes | the submodule pin is ours to bump; a bump is a new bundle revision and a new pin, which is one file in each repo |
| R14 | A debug APK with `-PbundleProot=true` is handed to a tester | medium (human error) | GPL distribution, the thing being avoided | the default is off; `BUNDLED_PROOT` is in `BuildConfig` and `getInfo` reports `bundled-debug`, so such a build is identifiable from the outside; step 5.2 blocks the release path |
| R15 | `proot-staging` left behind by a killed install | medium | wasted space, confusing state | `unpack` deletes it first; `Proot.delete()` removes both; the marker is the only thing that means "installed" |

---

## 7. Do NOT do any of this

Each of these is a wrong turn that will look like a good idea at some point.

1. **Do not leave PRoot in the APK "just for the first run"**, or as a
   fallback, or compressed in `assets/`, or renamed. That is distribution of
   GPL bytes and it defeats the entire change. There is no "small enough"
   amount of PRoot.
2. **Do not `dlopen` PRoot, the loader, talloc or libandroid-shmem**, and do
   not link any of them into `libshellspawn.so`. The process boundary *is*
   the licence boundary. `fork` + `execve` and nothing else.
3. **Do not copy PRoot source into `app/src/main/cpp/`.**
4. **Do not bundle a second, "trimmed" or "minimal" PRoot.** A derived work
   of a GPL program is a GPL program.
5. **Do not mirror Termux's binaries from our own server with no source.**
   Publishing binaries is what creates the obligation; the published
   bundle's source repository is what discharges it. Our own build plus
   `gotcha-proot-dist` is fine; a bare CDN copy is not.
6. **Do not use Termux's prebuilt `proot` deb at runtime.** Its
   `libandroid-shmem.so` has `/data/data/com.termux/files/usr/tmp/` compiled
   in (verified), their pool keeps only the newest version so a pinned URL
   will 404, and it is a build we have never tested.
7. **Do not skip or soften the checksum check**, and do not add a "continue
   anyway" path. Running an unverified downloaded executable as the app's
   user is the worst thing this app could do.
8. **Do not put the downloaded files anywhere but `filesDir`.** Not
   `cacheDir` (Android may delete it under storage pressure, mid-session),
   not `getExternalFilesDir` (no storage permission, and noexec), not
   `nativeLibraryDir` (not writable by us).
9. **Do not raise `targetSdk`** to silence a lint warning. 29 breaks
   exec-from-data and the product with it.
10. **Do not reorder, rename or remove AIDL methods or parcelable fields.**
    Append only, and bump `INTERFACE_VERSION`.
11. **Do not add a permission.** The download needs `INTERNET`, which is
    already declared.
12. **Do not add an activity to the companion** for a licences screen. It
    has no launcher icon on purpose; the texts live in `assets/licenses/`
    and in the bundle, and Gotcha displays them.
13. **Do not make the companion check the Pro licence.** That lives in
    Gotcha (`docs/plan.md`, "Pro access") and is out of scope here.
14. **Do not delete or re-tag a published bundle release.** Shipped APKs pin
    that exact URL and checksum for ever.
15. **Do not commit `local.properties`**, a keystore, or the bundle archive.
16. **Do not add a detekt or lint baseline** to get through this change
    (`AGENTS.md`).
17. **Do not refactor `RootfsInstaller` in the same change** as this one.
    Step 3.6 is deliberately last and optional.
18. **Do not claim an on-phone verification that was not done.**

---

## 8. Open questions for the user

1. **The proprietary `LICENSE` text** in step 1.1 is a starting point, not
   legal advice. Who reviews it, and does it need to name a jurisdiction, a
   company entity, or a link to the Samosa AI terms?
2. **Repository name and owner for the bundle.** The plan assumes
   `samosa-ai-com/gotcha-proot-dist`, public, GPL-2.0. Is a public
   repository under that organisation acceptable, given that this
   repository is private? (It contains no proprietary code — only the
   third-party sources, the CMake build and the build script, all of which
   are already public upstream.)
3. **Serving the bundle through the Samosa Air proxy** instead of a GitHub
   release: nicer operationally (one domain, metrics, no GitHub dependency),
   but then *we* hand over the bytes and must serve or link the
   corresponding source from the same place. Worth it?
4. **The pin-rotation endpoint** (§6.6): design it now, or hard-pin in the
   APK until something forces the issue? Hard-pinning is one less thing to
   build and one more reason to ship an APK.
5. **Should `reset()` also delete the runtime?** This plan says no: it is
   250 KB and re-downloading it helps nobody. A "Reset everything" that
   leaves a downloaded binary behind may still surprise a user.
6. **`docs/plan.md` phase 6 ("Pro access")** lists "Pro-only download and
   install from Gotcha". Does the runtime download belong in that phase's
   definition of done, or is it independent? This plan treats it as
   independent and ungated.
7. **The vendored talloc** is a copy, not a submodule, taken from
   Mobile-Harness at 2.4.3. Should `gotcha-proot-dist` keep it as a copy
   (reproducible, matches today's binary) or switch to upstream talloc
   (cleaner provenance, a new binary to test)? This plan keeps the copy.
8. **Debug builds with bundled PRoot**: keep the capability at all? It is
   the only way to work offline, and it is also the only way a GPL binary
   could leave the building. The plan keeps it, defaulted off and blocked
   for release builds.
