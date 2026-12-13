# Licensing boundary

> **Out of date from 0.3.0 (versionCode 6): read this first.** PRoot, talloc
> and libandroid-shmem are now built into the APK from the sources in
> `third_party/` and run as a separate program; nothing is downloaded. The
> rest of this page describes 0.2.0.
>
> That makes every 0.3.0 APK a distribution of GPL-2.0 and LGPL-3.0 code, so
> whoever receives it must be able to get the corresponding source (this
> repository's `third_party/` and the build that compiles it). While this
> repository is private and Shell's own licence is proprietary, **do not
> release 0.3.0 or give its APK to anyone outside the organisation**. Release
> it together with the publication of this repository under AGPL-3.0
> (Phase 5 of Gotcha's `docs/FDROID.md`), or after the owners settle the
> licence another way.

Decided 2026-11-20. This supersedes the "Licences" bullet in the
"Distribution" section of [plan.md](plan.md).

## Where this stands

Implemented and verified on a real arm64 phone on 2026-11-20; the results are in
[security-audit.md](security-audit.md#verification-on-a-real-device).

- The root `LICENSE` is proprietary. It is no longer AGPL-3.0.
- No PRoot, talloc or libandroid-shmem bytes are in the APK. A release build
  that contains them fails `checkReleaseApkLicences`, and CI checks the
  published artefact again. The release APK carries exactly one native library:
  our own `libshellspawn.so`.
- The downloaded runtime is verified against `Proot.PINNED_SHA256`, compiled
  into the signed APK. Nothing a server says can change which bytes are run.
- `app/src/main/assets/licenses/` holds only what ships: the Apache Commons
  Compress licence and `NOTICE`, and the Mobile-Harness MIT notice for the
  spawn helper adapted from it. The three texts for the downloaded libraries
  are in the runtime bundle instead, next to the binaries they cover.
- Still open before release: the distribution repository is private, so a build
  that downloads the bundle must not leave the organisation until it is public
  (a GPL source offer behind a private repository is not an offer).

## The rule

**Never link or embed. Always a separate process reached by `execve()`.**

Gotcha Shell's own code is proprietary (see the root `LICENSE`). PRoot is
GPL-2.0-*only*. The two are kept apart by a process boundary:

- Our `libshellspawn.so` forks and `execve()`s a path. It does not link
  against PRoot, talloc or libandroid-shmem, does not `dlopen` them, and
  does not include any of their headers.
- PRoot runs as a separate process, with its own address space, started with
  arguments and an environment. That is the only coupling.
- **No GPL or LGPL compiled code may be in a released APK.** The APK contains
  a URL and a SHA-256. The binaries are downloaded on first use into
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

`gotcha-proot-dist` contains the submodule pins, the CMake build, the build
script and the licence texts: it *is* the corresponding source for every
binary we publish there. The bundle itself also ships `licenses/` and a
`SOURCE.txt` pointing at the repository, so the licence travels with the
bytes even for a user who never sees the repository.

**The repository is private while this change is being built and becomes
public at release.** That window has a hard rule: corresponding source in a
repository nobody can read is not an offer, so no build that downloads the
bundle may leave the organisation, testers included, until the repository is
public. Anyone who receives the bytes must be able to reach the source on the
same day.

This repository keeps the PRoot build (`app/src/main/cpp/CMakeLists.txt`,
behind `GOTCHA_BUNDLE_PROOT`, default off) and the submodules so a developer
can build a local debug copy. Build *scripts* and *source* are not the
problem; shipped *binaries* are. A debug APK built with
`-PbundleProot=true` must not be given to anyone.

## How the bundle reaches the phone

The private repository cannot be fetched by an app with no credentials, and
no GitHub token is ever put on a phone. The path is:

- The Samosa backend holds a read-only GitHub token scoped to
  `gotcha-proot-dist`. The token never leaves the server.
- Gotcha, which holds the user's Samosa session, asks the backend for the
  runtime. The backend checks the tier and answers with a temporary download
  URL, the version and the SHA-256 — exactly `{version, url, sha256}`, all
  strings. The contract is in
  [air-backend-requirement.md](air-backend-requirement.md) and
  [backend-download-spec.md](backend-download-spec.md).
- Gotcha passes that source to the companion over Binder (`offerRuntime`). The
  companion downloads the bundle, checks it against the SHA-256 compiled into
  its own APK, and installs it.
- **The companion also asks the backend directly** when nothing was offered,
  through the URL compiled into it (`BuildConfig.BACKEND_BASE_URL`). That call
  carries no credential, so a tier-gated backend answers it with 401: the
  direct path exists but does not work while the runtime route is gated, which
  makes installation Gotcha-driven in practice. Nothing about that changes the
  guarantee below.
- **The pin inside the signed APK is the authority.** A SHA-256 from the
  backend, or from a pushed source, is only accepted when it equals the
  compiled pin; it never replaces it. Otherwise a compromised backend could
  choose what runs on the phone. Reasoning and the rest of the threat model:
  [security-audit.md](security-audit.md).
- The companion owns the download and shows its progress in the foreground
  notification, because it has no activity and no icon. Gotcha mirrors the
  progress it receives over Binder in Settings ▸ Linux shell.

Because the runtime route is tier-gated, the runtime download cannot be
"lazy on first spawn" on its own: the first spawn after a fresh install has
no source until Gotcha has asked the backend for one and pushed it. The
built-in URL in `ProotInstaller` only succeeds if that route ever answers an
anonymous caller; it is not expected to while the route is gated.

The tier check here is a delivery gate, not a licence control: the bundle is
GPL software and anyone may have it once the repository is public. It exists
because the bit that is private is the repository, not the software.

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
- Handing a build that downloads the bundle to anyone, testers included,
  while `gotcha-proot-dist` is private.
- Treating a backend-supplied SHA-256 as equal in authority to the compiled
  pin, or fetching the runtime with a GitHub token stored in either app.
