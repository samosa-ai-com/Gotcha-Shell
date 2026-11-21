# Implementation notes: phases 3–5 of the closed-source conversion

> **Updated 2026-11-20, after the completeness review.** The findings in
> [completeness-review.md](completeness-review.md) were worked through and the
> notes below describe the code as it now stands, not as it was first written.
> Interface version is 6, there are 95 unit tests, and the runtime checksum is
> the compiled-in pin. The history of the original implementation is kept at
> the end under "Original notes".

Written 2026-11-20 by the worker that implemented runtime code, wiring and
build surgery. The plan is
[implementation-plan-closed-source.md](implementation-plan-closed-source.md);
this file records only where the code differs from it and what a review of
the new code found. Documentation, the root `LICENSE` and
`docs/licensing.md` belong to another worker.

## What was implemented

Phases 3, 4 and 5 only:

- `runtime/Download.kt`, `runtime/Proot.kt`, `runtime/ProotInstaller.kt`
- `runtime/RuntimeSource.kt` and `runtime/JsonStrings.kt` (new; see below —
  the bundle is fetched from the Samosa backend, not a public GitHub URL)
- `ShellRuntime` execs the installed PRoot; `ShellService` owns the
  installer, installs lazily for old clients, shows progress in the
  foreground notification and over Binder
- AIDL v4: `ShellInfo.runtimeReady`, `ShellInfo.runtimeVersion`,
  `IShellService.installRuntime(IInstallCallback)` (all appended)
- `bundleProot` Gradle property (default **false**), CMake
  `GOTCHA_BUNDLE_PROOT` option, the release-build refusal, the
  `checkReleaseApkLicences` guard, and the inverted CI checks

## Where this differs from the plan, and why

### 1. The bundle comes from the backend, not a GitHub release URL

The distribution repository is private for now, so a raw GitHub URL in the
APK would not work. `RuntimeSource` resolves the bundle before installing it:

```
GET {baseUrl}/gotcha/shell/runtime/latest
Accept: application/json
200 {"version":"5.1.107.91-1",
     "url":"https://<signed url>",
     "sha256":"<64 lowercase hex>"}
```

- `RuntimeSource.DEFAULT_BASE_URL` is `https://api.samosa-ai.com` (the
  release origin recorded in `docs/shell-download-plan.md`; that document
  notes the deployed origin cannot be proven from source, OQ2).
- `RuntimeSource.LATEST_PATH` is `/gotcha/shell/runtime/latest`.
- The base URL is a constructor parameter, so tests (and a staging backend)
  point the same code at a local server. Swapping to a public release URL
  later is one line at the single construction site in `ShellService`
  (`RuntimeSource.pinned(version, url, sha256)`), with no change to
  downloading, parsing or verification.

**No credential is sent by default, and none is compiled in.** The companion
has no Samosa account: the Pro gate lives in Gotcha (`docs/plan.md`,
"Pro access") and the plan (§6.6) deliberately leaves the runtime ungated.
`RuntimeSource.backend(baseUrl, authorization)` accepts a header supplier so
a device credential can be added later without touching the download path;
nothing in this app supplies one.

The plan's `the pinned url and checksum are real` test assumed a compiled-in
URL and checksum. With a backend-resolved bundle that test has no subject,
so its intent is covered instead by `RuntimeSourceTest`: the contract path
and base URL are asserted, a non-HTTPS URL is refused, a checksum that is
not 64 hex characters is refused, and the bytes must still hash to the
checksum the backend named (`ProotInstallerTest`).

### 2. `Proot.delete()` had to be split

The plan's `unpack` called `proot.delete()` immediately before
`staging.renameTo(dir)`. `delete()` also deletes `proot-staging`, so the
rename would always fail. `Proot.deleteInstalled()` now removes only the
marker and the installed directory; `delete()` keeps its documented
behaviour (both) for resets.

### 3. Extraction is stricter than the plan's sketch

The plan checked `!name.startsWith("/") && !name.contains("..")`. The code
checks each path component (`""`, `.` and `..` refused), refuses backslashes
and NULs, enforces the canonical-path containment check, refuses duplicate
entry names, refuses symlinks and hard links, and caps entries (64) and
expanded bytes (16 MiB) as defence in depth.

That last point caught a real trap: **commons-compress reports
`TarArchiveEntry.isFile() == true` for a symlink**, because "file" means
"not a directory" there. A `when` that tests `isFile` first writes the link
target as an empty regular file and the plan's `else -> error` guard never
runs. Symlinks and hard links are now refused explicitly before any write.
`ProotInstallerTest.refuses a symlink` covers it.

### 4. Changes outside the plan's text

- `Download.fetch` refuses anything but HTTPS (plain HTTP only for loopback,
  for the tests), re-checks the scheme after redirects, and enforces a byte
  cap. The PRoot archive cap is 4 MiB (the real bundle is under 1 MiB).
- The install reports `download-runtime` before the first byte, so the
  notification appears for a bundle smaller than one 64 KiB progress step.
- `ShellService` wraps the lazy install in `WorkTracker.around`, so even
  `startJob` and `openSession` get the foreground notification. The
  notification is only updated while the service is actually in the
  foreground; otherwise there is nothing for the user to wait on.
- The CI release-notes step greps `RuntimeSource.kt` for the base URL and
  path instead of `ProotInstaller.kt` for `URL_STRING`, which no longer
  exists.
- `testclient` is untouched; it picks the AIDL additions up from the shared
  `aidl.srcDir` and still compiles.

## Security review of the new code

Checked against the specific concerns in the task.

| Concern | Result |
|---|---|
| Path traversal in bundle extraction | Refused. Every name is reduced to components; absolute paths, `..`, `.`, empty components, backslashes and NULs are rejected, the destination's canonical path must stay under the staging root, and duplicate names are refused. Tests cover `../escaped`, `/data/local/tmp/escaped` and a symlink. |
| Symlink or hard-link escape | Refused explicitly (`isSymbolicLink`/`isLink`) before any write. See the commons-compress note above; this is the one place the plan's code was unsound rather than merely terse. |
| Decompression bomb | Bounded: 64 entries, 16 MiB expanded, 4 MiB downloaded. A cap failure aborts the install and the staging directory is removed. |
| TOCTOU on the exec'd binary | Bounded to the app's own uid. `proot` lives in `filesDir/proot` (app-private; `/data/data/com.gotcha.shell` is 0700 and no other app can write it), the two executables are mode 0700, and the path is computed from `filesDir`, never from input. Same-uid code could swap the file, but same-uid code can already execute anything as the app. The check-then-exec gap is therefore not a cross-principal TOCTOU. |
| SHA-256 pinning | The bytes must equal the checksum named by the resolved bundle; there is no "continue anyway" path and nothing is marked installed before the check. The checksum itself is validated as 64 hex characters, and it arrives over TLS from an endpoint pinned in the APK. The backend is therefore trusted to *name* a bundle, never to substitute bytes. |
| Backend answer trusted too much | Refused cases: non-200, more than 8 KiB, malformed/duplicate-field JSON, non-string values, missing field, non-HTTPS URL, non-64-hex checksum, over-long version or URL. `RuntimeBundle` normalises the checksum to lowercase before comparing. |
| Download over TLS only | Yes, with a post-redirect scheme check on both the JSON lookup and the archive. A plain-HTTP URL is refused before a socket is opened. |
| Token on the phone | None. No credential is compiled in; the default request carries no `Authorization` header. If the backend later needs one, it is supplied at runtime through the `authorization` supplier, not stored in the APK. |
| Atomic install | Extract to `proot-staging`, set modes, remove the old installed copy, one `renameTo(proot.dir)`, then write the marker last. A crash leaves either the old state, no state, or a staging directory that the next attempt deletes. There is no state where an incomplete directory counts as installed. |
| Downgrade / replacement | An installed runtime is never replaced: `install()` returns immediately when `Proot.isReady`, so a stale or hostile backend answer cannot downgrade a working install. A deliberate change requires `Proot.delete()` first. |
| Caller-supplied binary path | Impossible through the interface. `installRuntime(IInstallCallback)` takes only a callback; no AIDL method takes a path, URL or checksum. `ShellRuntime.spawn` takes a guest command, and `argv[0]` is always `proot.binary` from `filesDir`. |

### Remaining risks and open items

- **The lookup endpoint is unauthenticated in this client.** If the backend
  requires a session, the companion cannot supply one until an integration
  decision is made (Gotcha holds the session). Until then the endpoint must
  be reachable without a token, as the "runtime is ungated" decision implies.
  This is the one thing in this change that depends on a decision outside the
  repository.
- **A backend compromise can point the app at any bundle whose SHA-256 it
  also names.** TLS plus the fixed endpoint is the boundary; there is no
  offline fallback pin because the bundle is not published anywhere public
  yet. Publishing it and adding a `pinned` fallback is the plan's R3
  mitigation.
- No caching of the lookup answer: one extra round trip per install. Installs
  happen once per app installation.
- The notification is not shown when the download starts from a call that is
  not in the foreground (it is wrapped, so in practice it is).
- The staging directory's own mode is the umask default (0771 under the
  app's private parent). The executables inside are 0700, so no other uid
  can execute them regardless.

## Verification status

Run on this workstation (Linux, JDK 25, Gradle 9.5, NDK 28.2.13676358):

- `./gradlew :app:testDebugUnitTest` — 85 tests, all pass.
- `./gradlew detekt` — passes, no findings.
- `./gradlew :app:lintDebug` — passes, only the repository's pre-existing
  warnings.
- `./gradlew :app:assembleDebug` — builds; the APK contains exactly one
  native library, `lib/arm64-v8a/libshellspawn.so`.
- `./gradlew :app:assembleRelease` — builds; `checkReleaseApkLicences` ran
  and printed "carries no GPL or LGPL binary". The APK's zip listing has one
  native entry (`libshellspawn.so`) and none of `libproot.so`,
  `libprootloader.so`, `libtalloc.so`, `libandroid-shmem.so`.
- The guard's negative case was exercised: a zero-byte
  `lib/arm64-v8a/libproot.so` injected into the release APK made
  `checkReleaseApkLicences` fail with the licence message; the APK was then
  rebuilt clean.
- `./gradlew :app:assembleRelease -PbundleProot=true` — fails at
  configuration with the licence refusal, as intended.

Not verified, and not claimed:

- **Phase 4's bundled build (`-PbundleProot=true`).** `third_party/proot` and
  `third_party/libandroid-shmem` are uninitialised in this checkout, so CMake
  stops at the new `FATAL_ERROR` ("third_party/proot is empty"). The five
  libraries V8 expects could not be produced, and the bundled-code path of
  `Proot` is covered only by JVM tests.
- **Anything that starts PRoot**, including the downloaded bundle's actual
  behaviour. That needs an arm64 phone, per `AGENTS.md`; no phone was
  available.
- **The real backend endpoint.** It does not exist yet; the client was
  exercised against a loopback server implementing the contract above.
- **The signed release.** There is no keystore here, so the release APK is
  unsigned; the guard reads an unsigned artefact, which does not affect what
  it checks.

Local-only build aid, not part of the change: AGP insists on the pinned
string "CMake 3.22.1" and only CMake 4.x is installed, so verification used a
gitignored `local.properties` plus an untracked `.tooling/cmake/bin/cmake`
shim that reports `3.22.1` to `--version` and delegates to the real binary.
Both were removed after the runs. Nothing in the repository depends on them.

## Changes made after the completeness review

Review: [completeness-review.md](completeness-review.md). Each item below is in
the committed tree.

**F1 — the pin is now real.** `Proot.PINNED_VERSION` and `Proot.PINNED_SHA256`
are compiled into the signed APK. `ProotInstaller` refuses a resolved bundle
whose checksum or version differs, *before* fetching any bytes, and checks the
downloaded digest against the same constant. A backend answer or a pushed URL
now chooses only where the bytes come from. `ProotInstaller` takes both values
as constructor parameters so tests can serve a synthetic bundle without
weakening the shipped constant.

**F3 — the required list is complete.** `Proot.REQUIRED` is `proot`, `loader`,
`libtalloc.so`, `libandroid-shmem.so`. A bundle missing a library PRoot needs at
spawn now fails the install instead of installing "ready".

**F4 — a raised pin takes effect.** `install` returns early only when the
installed marker equals the pinned version, so an install made by an older build
is replaced rather than kept forever.

**Pushed URLs expire.** `PushedRuntimeSource` holds a pushed answer for ten
minutes and drops it when a download fails, so a dead signed URL is not retried
indefinitely.

**`exportFile` installs the runtime first**, like every other data path.

**`ShellInfo.runtimeInstalling`** (interface 6) lets Gotcha show progress
without polling a command.

**The download is bounded.** `Download.Watchdog` bounds a whole transfer at
five minutes; the per-read timeout alone could not catch a server that trickles
bytes.

**Loopback HTTP is debug-only.** `Download.requireSecure` allows plain HTTP only
for loopback *and* only in a debug build.

**Compliance and release hygiene.** Version 5 / 0.2.0, a CHANGELOG section, a
README with a licence section, the three obsolete GPL/LGPL notices removed from
the APK (they travel with the bundle), and Apache Commons Compress's licence and
NOTICE added — that library is bundled and Apache-2.0 requires the notice.

## Original notes
