# Completeness review: the closed-source conversion

Reviewed 2026-11-20 against branch `docs/shell-download-plan` at `e5690ce`
(6 commits ahead of `origin/development`). Method: read
[implementation-plan-closed-source.md](implementation-plan-closed-source.md)
phase by phase, then the tree it describes, then Gotcha's copy of the
interface. No code, docs or configuration were changed by this review. The
checks that were run, and their results, are at the end. Nothing that needs a
phone was run; where that matters it is said so.

## Verdict

**The engineering is done; the product is not shippable yet.** Phases 1–5 of
the plan are substantially complete and the licence boundary is real and
enforced from the artefact (`checkReleaseApkLicences` in
[`app/build.gradle.kts:151`](../app/build.gradle.kts#L151) plus the inverted
CI check at [`.github/workflows/release.yml:193`](../.github/workflows/release.yml#L193)).
But the central security claim of the whole change is **not implemented**:
[licensing.md](licensing.md) and [security-audit.md](security-audit.md) both
state that the SHA-256 compiled into the signed APK is the authority and that a
backend-supplied checksum "never replaces it", and there is **no compiled-in
runtime pin anywhere in the tree** — the only checksum the installer has is the
one that arrives in the same TLS answer as the URL
([`RuntimeSource.kt:186`](../app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt#L186),
[`ProotInstaller.kt:54`](../app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L54)).
That is finding F1 of the repo's own audit, shipped as-is. Separately, Phase 6
(Gotcha) is **not started at all** — Gotcha is still on interface 2, has never
taken interface 3, has no `SessionHandle.aidl`, and contains zero references to
`offerRuntime`, `installRuntime` or `runtimeReady` — so while the dist
repository is private, a real user cannot obtain the runtime at all. Phase 7 is
not started: `versionCode`/`versionName` are still `4`/`0.1.2`
([`app/build.gradle.kts:64`](../app/build.gradle.kts#L64)) and `CHANGELOG.md`
has no entry past 0.1.2 / interface 3, which alone will fail the release
workflow. Add to that a one-line `README.md`, four licence assets that should
have moved out and two Apache-2.0 files that should have moved in, and several
docs that still describe the old world.

## Phase status

| Phase | Status | Evidence |
|---|---|---|
| **1. Licensing hygiene** | **partly done** | `LICENSE` is proprietary, `grep -ci affero LICENSE` → `0` (step 1.1 ✓, commit `5a43be9`). [`docs/licensing.md`](licensing.md) exists (1.2 ✓) but its "Where this stands" section still says "The app **still bundles** PRoot… An APK handed to anyone today therefore still distributes GPL and LGPL binaries" (`licensing.md:13-24`) — false since `e5690ce`. `docs/plan.md:136-140,226-243` reconciled (1.3 ✓). `third_party/README.md:11` still says "Licence texts shipped in the APK" and the table gives no hint the binaries are no longer shipped (1.4 ✗). **Step 1.5 not done**: `app/src/main/assets/licenses/` still holds `proot-GPL-2.0.txt`, `talloc-LGPL-3.0-or-later.txt`, `libandroid-shmem-BSD-3-Clause.txt`, and the required `commons-compress-Apache-2.0.txt` / `commons-compress-NOTICE.txt` are **absent** (plan V3 expects exactly three files; it finds four, none of them the right ones). **Step 1.6 not done**: `README.md` is one line, `# Gotcha-Shell`, with no licence section. |
| **2. The artifact** | **cannot be verified from here; by all evidence partly done** | `samosa-ai-com/gotcha-proot-dist` is referenced by `release.yml:102`, `licensing.md:51`, `air-backend-requirement.md:18`. The bundle exists and was served to a phone (`security-audit.md` "Verification on a real device": `proot` 1,366,984 B, `loader` 26,240 B, `SOURCE.txt` and `licenses/` present). The repository is private, which is what forces the whole Gotcha-pushes-the-URL design. **No pin was recorded in this repository** (step 2.4), which is the root of the F1 gap below. |
| **3. Runtime code** | **done, and better than the plan** | `Download.kt`, `Proot.kt`, `ProotInstaller.kt`, plus `RuntimeSource.kt` and `JsonStrings.kt` which the plan did not foresee (commit `e2c01b7`). Unit tests: `DownloadTest`, `ProotTest`, `ProotInstallerTest`, `RuntimeSourceTest`, `PushedRuntimeSourceTest`, `TestHttpServer` (step 3.5 ✓). Step 3.6 (move `RootfsInstaller` onto `Download`) was correctly left undone — it is optional and the plan forbids doing it in this change (`do-NOT` #17): `RootfsInstaller` still has its own fetch loop. |
| **4. Wiring** | **done, and went past the plan** | `ShellRuntime.kt:30,67-71` execs `proot.binary` with `LD_LIBRARY_PATH`/`PROOT_LOADER` from `proot.libDir` (4.2 ✓). `ShellService.kt:69-71,299-310` owns the installer and installs lazily (4.3 ✓). `bundleProot` property and `GOTCHA_BUNDLE_PROOT` option exist (`app/build.gradle.kts:29`, `CMakeLists.txt:18`) but default **false**, i.e. phase 4's "still true" step was skipped and phase 5.1 was folded in. AIDL went to **5**, not the planned 4: `installRuntime` (v4) and `offerRuntime` (v5) landed in one commit (`5e36647`), `ShellService.kt:370`. On-phone check 4.5 could not have been run with `bundleProot=true` — `implementation-notes.md` says the submodules are uninitialised and says so plainly. |
| **5. Build surgery** | **done** | Default off (5.1 ✓); configuration-time refusal of `bundleProot` + a release task (`app/build.gradle.kts:43-49`, 5.2 ✓); `checkReleaseApkLicences` finalising `assembleRelease` (`:151-181`, 5.3 ✓); CI inverted to assert **absence** of the four libs, presence of `libshellspawn.so`, and a count of exactly one `lib/arm64-v8a/` entry (`release.yml:193-207`, 5.4/5.5 ✓); submodules deliberately not checked out in CI (`release.yml:45-49`). `implementation-notes.md` records that the guard's negative case was exercised by injecting a fake `libproot.so`. |
| **6. Gotcha side** | **not done — nothing at all** | `Gotcha/app/shell-interface.lock` still reads `interfaceVersion=2`, `companionCommit=eb3fd14`, `sha256=b87f8310…`; the shell's current AIDL hashes to `8eb4c577…`. `Gotcha/app/src/main/aidl/com/gotcha/shell/` has **six** files — `SessionHandle.aidl` is missing entirely, so Gotcha never took interface 3 either. `CompanionShellBackend.kt:301` is still `!=` and `:357` is still `INTERFACE_VERSION = 2`. `grep -rln 'offerRuntime\|installRuntime\|runtimeReady' Gotcha/app/src/main/` → **no matches**. None of steps 6.1–6.4 has been started. |
| **7. Release** | **not done** | `versionCode = 4`, `versionName = "0.1.2"` (`app/build.gradle.kts:64-65`); the plan wants 5 / 0.2.0. `CHANGELOG.md`'s top section is `## 0.1.2 (versionCode 4) … Binder interface version 3`; there is no 0.2.0 section and no mention of interface 4 or 5, of the licence change, or of `offerRuntime`. The release workflow extracts notes from `CHANGELOG.md` and **fails** when there is no section matching `versionName` (`release.yml:93-96`), so this is a hard stop, not a nicety. Step 7.2 (migration) needs no code and correctly has none. Step 7.4's nine on-phone checks: nine were specified, the recorded run (`security-audit.md`, Galaxy M32 / Android 13) covers roughly checks 1, 2 and 9; `apt-get install`, the interactive pty, `ipcs`/`shmget`, airplane mode and the tampered-bundle refusal are listed in that document as **still open**. |

## Release blockers, in the order they should be cleared

Each is a thing that would be visible to, or materially harm, whoever receives
the next build.

1. **No compiled-in SHA-256 pin. The backend chooses what executes.**
   `ProotInstaller.install` compares the downloaded bytes against
   `bundle.sha256` ([`ProotInstaller.kt:54`](../app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L54)),
   and `bundle.sha256` came from the same HTTPS answer as `bundle.url`
   ([`RuntimeSource.kt:186-193`](../app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt#L186))
   or from Gotcha over Binder (`ShellService.kt:248-253`). `grep -rn '[0-9a-f]{64}'`
   over `app/src/main/java` finds exactly one pin, the rootfs one
   (`RootfsInstaller.kt:133`). So the implementation does precisely what
   `licensing.md:104-107` lists as *breaking the boundary* ("Treating a
   backend-supplied SHA-256 as equal in authority to the compiled pin") and what
   `security-audit.md` F1/T3 says must not be done ("that is not verification,
   it is a checksum"). Exact fix: add `const val PINNED_SHA256` (and a pinned
   version) to `Proot` or `ProotInstaller`, and in `install()` require
   `bundle.sha256 == PINNED_SHA256` before fetching anything; keep the
   byte-level compare as well. This also needs step 2.4 of the plan — recording
   the published bundle's digest in this repository — which was never done.
   Until then, every statement in `licensing.md`, `plan.md:239` ("checks the
   SHA-256 compiled into its APK") and `air-backend-requirement.md` about the
   pin is false, and a backend compromise is equivalent to the signing key.
2. **Gotcha cannot drive the install, so no real user can get a runtime.**
   See [the Gotcha-side gap](#the-gotcha-side-gap). Until Gotcha takes
   interface 5 and calls `offerRuntime`, the companion's only route is its own
   unauthenticated `GET https://api.samosa-ai.com/gotcha/shell/runtime/latest`
   (`ShellService.kt:48-49`, `RuntimeSource.kt:77-80`) — an endpoint that does
   not exist, and whose documented replacement is session-gated. Fix: Phase 6,
   released with the companion.
3. **`CHANGELOG.md` has no 0.2.0 section and the versions are not bumped.**
   `app/build.gradle.kts:64-65` → `versionCode = 5`, `versionName = "0.2.0"`;
   add the changelog section the plan drafts in step 7.3, extended to cover
   interface **5** (`offerRuntime`) as well as 4. Without the changelog section
   the release workflow aborts at `release.yml:93`.
4. **Licence assets are wrong in both directions.**
   `app/src/main/assets/licenses/` contains `proot-GPL-2.0.txt`,
   `talloc-LGPL-3.0-or-later.txt` and `libandroid-shmem-BSD-3-Clause.txt` for
   software that is no longer in the APK, and is **missing** the Apache Commons
   Compress licence and `NOTICE` for a dependency that **is** bundled
   (`app/build.gradle.kts:139`, `commons-compress:1.27.1`). Apache-2.0 §4(d)
   requires the NOTICE to travel with the distribution, and `licensing.md:120`
   already promises both files are there. Fix: delete the three movers once the
   bundle carries them (it does — `SOURCE.txt` and `licenses/` were confirmed
   in the installed runtime directory), add
   `commons-compress-Apache-2.0.txt` and `commons-compress-NOTICE.txt`, leaving
   exactly the three files plan V3 expects.
5. **`README.md` is `# Gotcha-Shell` and nothing else.** No description, no
   licence section, no pointer to `docs/licensing.md`. For a repository whose
   root `LICENSE` is now "all rights reserved" and whose whole point is a
   licence boundary, this is the first thing a reviewer or a new engineer sees.
   Fix: plan step 1.6's text.
6. **`docs/licensing.md:11-24` describes the pre-phase-5 world.** It opens
   "Until phase 5 … ships" and then asserts the app still bundles the four
   binaries and that assets still hold three texts that "move … in step 2.1 and
   are removed from the APK in step 1.5, in that order". Phase 5 has shipped.
   A reader is told the APK still contains GPL binaries. Fix: replace the
   "Where this stands" section with the state as of `e5690ce`.
7. **`third_party/README.md:11`**: "Licence texts shipped in the APK are in
   `app/src/main/assets/licenses/`." Both halves are now wrong for the GPL
   parts. The file also never says the binaries are not shipped, which is the
   single most important fact about `third_party/` now. Fix: add a sentence
   naming `GOTCHA_BUNDLE_PROOT` (default off) and `gotcha-proot-dist`.
8. **`docs/HANDOFF.md:30`** — "Licence: AGPL-3.0 (already in `LICENSE`)" — and
   **`docs/release-handoff.md:123`** — "It is AGPL-3.0 today" — are both now
   false. `HANDOFF.md:9` also points at `/home/diogenes/projects/...`. Both are
   finished handoffs (Phase 0 and the 0.1.0 release) and the repository already
   has a precedent for deleting those: commit `1b9976e`, "docs: remove the
   finished phase 4 handoff". Fix: delete both, or add a one-line superseded
   banner pointing at `licensing.md`. `docs/gotcha-handoff.md:17` ("Interface
   version 2") is stale in the same way.
9. **`docs/interface.md` never mentions the runtime.** Its "Calls" table
   (`:30-43`) has no row for `installRuntime` or `offerRuntime`, its "Errors"
   section does not mention `"No Linux runtime installed"` — the string Gotcha
   is supposed to match on (`ShellRuntime.kt:30`, plan step 6.3(b)) — and
   nothing records that `run`, `install`, `repair`, `startJob`, `importFile` and
   `openSession*` now perform a network install on first use. `AGENTS.md` makes
   this file the place for "what the AIDL files do not say".
10. **The in-app licences screen does not exist, and should not.** The plan is
    internally consistent here and was followed: do-NOT #12 forbids adding an
    activity to the companion, and step 6.3(e) puts the screen in **Gotcha**.
    Nothing was built in either repository, so the obligation is currently met
    only by the asset files (which are wrong, see 4). Fix: it is a Phase 6 item
    in Gotcha, not a gap here — but it must not be forgotten, because it is the
    only place a user can read the notices.
11. **`docs/implementation-notes.md` is stale about its own subject.** It is
    titled "phases 3–5", claims "AIDL v4" (`:19`), never mentions
    `offerRuntime`, `PushedRuntimeSource` or interface 5, and reports "85 tests"
    where the tree now has 91. `docs/security-audit.md`'s closing section says
    "**F1 and F2** remain findings" — F2 was in fact fixed
    (`MAX_ARCHIVE_BYTES`, `MAX_EXPANDED_BYTES`, `MAX_ENTRIES` at
    `ProotInstaller.kt:203-205`), F3/F4/F5 were not, and the list does not say
    so. Fix: a short addendum to each, or fold them into the changelog.
12. **Branch hygiene.** The branch is `docs/shell-download-plan` but carries
    `feat:` and `build:` commits that change the product. `AGENTS.md` prefixes
    are per-branch; a reviewer looking for a docs change will find a licensing
    conversion. Cosmetic, but mention it in the pull request.

## Correctness risks in the new code

Ordered by what would actually bite. The repo's own audit numbers are given
where they match.

1. **The trust anchor (F1).** As blocker 1. Concretely, answering the
   question asked: *if the backend returns a URL whose bytes hash to a
   checksum different from the compiled pin*, nothing happens — there is no
   compiled pin to disagree with. The install succeeds and the app `execve`s
   those bytes with its own UID
   (`ShellRuntime.kt:38-71` → `NativeSpawn.spawn`). The only things standing
   between a compromised backend (or a compromised Gotcha, which is already
   trusted) and code execution as `com.gotcha.shell` are TLS and the fixed
   endpoint. `implementation-notes.md` states this honestly ("A backend
   compromise can point the app at any bundle whose SHA-256 it also names");
   `licensing.md` and `security-audit.md` state the opposite.
2. **`Proot.REQUIRED` is still two names (F3).**
   [`Proot.kt:74`](../app/src/main/java/com/gotcha/shell/runtime/Proot.kt#L74)
   is `listOf("proot", "loader")`, and `ProotInstaller.unpack` only checks
   those exist (`:79-86`). `proot` NEEDs `libtalloc.so` and
   `libandroid-shmem.so`, which `ShellRuntime.kt:67` resolves from the same
   directory. A bundle (or a bundle revision) missing either one installs,
   writes the marker, reports `runtimeReady = true`, and then fails at the
   first spawn with a dynamic-linker error that looks like a product bug. The
   repo's own audit flagged this and it was not fixed. Fix: four names.
3. **An installed runtime is never replaced (F4).**
   `install()` returns at `ProotInstaller.kt:42` on `proot.isReady`, and
   `isReady` keys on the marker file plus `proot` being executable
   (`Proot.kt:44-52`). So a rotated bundle — including a PRoot security fix —
   never reaches an existing install, regardless of what the backend or Gotcha
   offers; `Proot.delete()` is the only way out and nothing on the interface
   calls it (`reset()` deliberately keeps the runtime,
   `ShellService.kt:187-193`). The plan's own §6.6 pin-rotation contract is
   therefore unusable as built. Fix: compare the installed marker against the
   resolved/pinned version and reinstall on a difference.
4. **A pushed bundle is sticky past its TTL.**
   `PushedRuntimeSource.pushed` is set in `offer()` and never cleared
   (`RuntimeSource.kt:124-136`); the KDoc at `:116-121` reasons that losing it
   "costs one extra backend call", which is only true if it can be lost. The
   service is long-lived (foreground, `START_NOT_STICKY`, killed only with the
   process). A signed URL with a 900 s TTL (`air-backend-requirement.md`)
   offered once and used an hour later fails with HTTP 403/404 at
   `Download.kt:37`, and **every retry re-uses the same dead URL** — the
   backend fallback at `:136` is never reached because `pushed != null`.
   Fix: store an offer deadline, or drop `pushed` when a download using it
   fails.
5. **No `runtimeInstalling` on the wire.** `getInfo` reports
   `installing = installer.isInstalling` — the *rootfs* installer
   (`ShellService.kt:103`) — and `ProotInstaller.isInstalling`
   (`ProotInstaller.kt:29`) is never read by anything. The plan's step 6.3(a)
   has Gotcha render `runtimeMissing(info.installing)`, which will say "not
   installing" during a runtime install. Since `ShellInfo` is additive-only,
   this wants a new field now rather than after Gotcha ships against it.
6. **`exportFile` is the one data path that does not install the runtime.**
   Every other method that touches the guest calls `ensureRuntime()`
   (`ShellService.kt:116,152,177,197,214,262`); `exportFile` at `:219-222`
   goes straight to `files.export`, which spawns and hits
   `check(proot.isReady) { "No Linux runtime installed" }`
   (`ShellRuntime.kt:30`). On a fresh install, `run` self-heals and
   `exportFile` throws. It is also not wrapped in `work.around`, so it has no
   foreground protection. Fix: one `ensureRuntime()`.
7. **No total download deadline (F5).** `Download.fetch` sets
   `connectTimeout`/`readTimeout` to 30 s each (`Download.kt:32-33,104`); a
   trickling origin that sends a byte every 29 s holds the foreground service
   and the `@Synchronized install()` open indefinitely, blocking every other
   caller of `ensureRuntime`. The 4 MiB cap bounds the bytes, not the time.
8. **`unpack` deletes the live runtime before the rename.**
   `ProotInstaller.kt:88-89`: `deleteInstalled()` then `staging.renameTo(dir)`.
   Same filesystem, so the rename should not fail — but if it does, a working
   installation has been destroyed and the staging copy is then deleted by the
   `finally` at `:92`. Recoverable by re-downloading; worth a comment or a
   retry. (The split itself was necessary and is correctly explained in
   `implementation-notes.md` §2.)
9. **`offerRuntime` throws the exception its own documentation denies.**
   `IShellService.aidl:97-98` says `IllegalArgumentException`;
   `RuntimeBundle`'s validation uses `check()`, i.e.
   `IllegalStateException` (`RuntimeSource.kt:18-24`, asserted by
   `PushedRuntimeSourceTest`). Both cross Binder, but Gotcha's `guarded()`
   routes the two to different messages
   (`CompanionShellBackend.kt:330-340` vs `:342`), so a malformed offer will be
   reported as a rejected shell request. Fix the doc or use `require()`.
10. **Plain HTTP is accepted for loopback in production builds.**
    `Download.requireSecure` allows `http://127.0.0.1|localhost|[::1]`
    (`Download.kt:70-78,108`) so the unit tests can serve a bundle. In a
    release build this means a caller-supplied `offerRuntime` URL, or a
    backend answer, can aim the installer at a localhost port. With a real
    compiled pin this would be harmless; without one (risk 1) it widens the
    set of places substituted bytes can come from. Consider gating the
    loopback exception on `BuildConfig.DEBUG`.
11. **Two sources of truth for the backend origin, and the release notes read
    the wrong one.** The compiled value is `BuildConfig.BACKEND_BASE_URL` from
    `app/build.gradle.kts:35-36`; `RuntimeSource.DEFAULT_BASE_URL`
    (`RuntimeSource.kt:77`) is only a default parameter that `ShellService`
    never uses. `release.yml:105` greps `RuntimeSource.kt` for
    `DEFAULT_BASE_URL`/`LATEST_PATH` and prints it in the release notes, so a
    release built with `-PbackendBaseUrl=https://staging…` would publish notes
    claiming `api.samosa-ai.com`. Fix: derive one from the other, or grep the
    APK's `BuildConfig`.
12. **TOCTOU, assessed and genuinely fine.** The archive is hashed and then
    re-read for extraction (`ProotInstaller.kt:53,56`) and the installed files
    are executed later with no re-check (F6). Everything in that window is
    same-UID: `/data/data/com.gotcha.shell` is 0700, the two executables are
    `setExecutable(true, true)` (`:85`), and no other package can write there.
    Same-UID code can already execute anything as the app, so this is not a
    cross-principal TOCTOU. Accepting it is correct.
13. **Partial-install handling, thread safety and the extractor are sound.**
    The marker is written last (`:58`), staging is wiped on any failure
    (`:92`), the cached archive is deleted in a `finally` (`:60`),
    `install()` is `@Synchronized` on the single service-owned instance, and
    `ensureRuntime`'s `isReady` pre-check is only an optimisation in front of
    that lock. The extractor refuses absolute paths, `..`, `.`, empty
    components, backslashes, NULs, duplicates, over-long names, symlinks and
    hard links, and verifies canonical containment
    (`:130-175`) — including the real commons-compress trap where
    `isFile()` is true for a symlink. `Counting` enforces the byte cap even
    when `Content-Length` is absent or lies (`:94-101`), and the scheme is
    re-checked after redirects on both the lookup and the download
    (`Download.kt:40`, `RuntimeSource.kt:165`). `JsonStrings` is a
    deliberately inexpressive parser that refuses non-string values,
    duplicate keys and unknown escapes. This part of the work is good.

## AGENTS.md compliance

No rule in `AGENTS.md` is broken by the new code.

| Rule | Result |
|---|---|
| Only Gotcha may call the service | Kept. Manifest service is `exported="true"` behind `android:permission="com.gotcha.permission.SHELL"` (signature), and `CallerCheckCoverageTest` mechanically asserts that **every** generated `IShellService` method's first statement is `enforceCaller()` — including the two new ones, because it enumerates the interface by reflection rather than by hand. |
| No `sharedUserId` | Kept; absent from `AndroidManifest.xml`. |
| No storage permission | Kept. |
| No new permissions | Kept: `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, nothing else. The download needed none. |
| No other exported components | Kept: one service, no activity, no receiver, no provider. |
| The interface is one-way | Kept. `offerRuntime` is data **into** the companion; nothing calls into Gotcha. The companion's own backend call goes to Samosa, not to Gotcha, and carries no credential. |
| `targetSdk` stays 28 | Kept (`app/build.gradle.kts:63`), with the comment and the two ignored lint checks in `app/lint.xml`. |
| No detekt/lint baselines | Kept; `find . -name '*baseline*'` outside `.git` finds nothing. |
| Never commit keystores/rootfs/`local.properties` | Kept; none present. |
| AIDL additive, version raised, changelog noted | **Half-broken.** The AIDL changes are correctly appended and `INTERFACE_VERSION` is 5, but `CHANGELOG.md` records nothing about interface 4 or 5, and `AGENTS.md` says "Note every interface change in `CHANGELOG.md`". This is blocker 3. |
| Say plainly when something was not run on a phone | Kept, and done well: both `implementation-notes.md` and `security-audit.md` enumerate what was not exercised. |

## The Gotcha-side gap

Current state, read directly:

- `Gotcha/app/shell-interface.lock` → `interfaceVersion=2`,
  `sha256=b87f8310f0b0299c478d21d7d963b9b4bfc339b26382b633983e89e6fa4882fe`,
  `companionCommit=eb3fd14`. The shell's seven `.aidl` files now hash to
  `8eb4c577fe17c6e174c23b0d2fcad7e5fd40f67f41af9660d345d4bd46a3fbbb`.
- `Gotcha/app/src/main/aidl/com/gotcha/shell/` has six files;
  `SessionHandle.aidl` is absent. `IShellService.aidl`, `ShellInfo.aidl` and
  `IInstallCallback.aidl` differ from the shell's copies; the other three are
  identical.
- `CompanionShellBackend.kt:357` → `INTERFACE_VERSION = 2`;
  `:301` → `info.interfaceVersion != INTERFACE_VERSION`.
- `grep -rln 'offerRuntime\|installRuntime\|runtimeReady' Gotcha/app/src/main/`
  → nothing.

So Gotcha is **three** interface versions behind, not one: it never took v3
(`openSessionHandle`, `resizeSession`, `closeSession`, `SessionHandle`,
`sessionCount`, `maxSessions`) and has not seen v4 or v5.

**What breaks if one ships without the other.**

- *Companion 0.2.0 alone:* `ready()` hits `5 != 2` and every shell tool
  returns `versionMismatch`. The shell is dead for every user, with no
  degradation path. `LinuxShellScreen.kt:262-264` additionally renders
  "too new" and `:189-191` hides the "ready" banner, so Settings tells the
  user the companion is wrong. This is risk R1 and it is certain.
- *Gotcha updated alone (to pin 5):* an installed companion 0.1.2 reports 3,
  and with the recommended `<` check it is refused as "older than Gotcha
  expects" — which is the correct and intended behaviour, but it still turns
  the shell off until the companion updates. Either order needs a paired
  release.

**Is `!=` → `<` sufficient?** It is necessary, and it is *not* sufficient —
for two separate reasons, one structural and one specific to this change.

1. Gotcha is at 2 and would be re-pinned to 5. Jumping three versions means
   Gotcha must also take the v3 additions it skipped; `ShellInterfacePinTest`
   will not pass on a partial copy, and `SessionHandle.aidl` has to be added
   as a new file, not just updated. The `<` change makes the *check* forward
   compatible; it does not copy the interface.
2. More importantly, the runtime is **unreachable without new Gotcha code**.
   While `gotcha-proot-dist` is private, the only working source of a URL is
   `offerRuntime`, which Gotcha does not call. The companion's fallback
   (`ShellService.kt:48-49`) targets
   `https://api.samosa-ai.com/gotcha/shell/runtime/latest` with no
   `Authorization` header; that endpoint does not exist, and the documented
   runtime endpoint is session-gated, so the fallback returns a non-200 and
   `ensureRuntime` throws "Could not install the Linux runtime: …". Making the
   version check tolerant therefore converts a clear version-mismatch message
   into an install failure on every shell call. That is arguably worse.

**Minimum work in Gotcha before real users can use the shell:**

1. Copy all seven `.aidl` files; add `SessionHandle.aidl`; recompute and
   update the three values in `app/shell-interface.lock`; set
   `INTERFACE_VERSION = 5`. Verify with
   `./gradlew testDebugUnitTest --tests '*ShellInterfacePinTest*'`.
2. Change `CompanionShellBackend.kt:301` to `<` and reword
   `CompanionMessages.versionMismatch` to "older than Gotcha expects".
   Relax `LinuxShellScreen.kt:191` from `==` to `>=` so a newer companion is
   not shown as broken.
3. Add the backend call for `GET /gotcha/shell/runtime/latest` (session-authed,
   alongside the existing `GET /gotcha/shell/release` client; see
   `docs/backend-download-spec.md` for the canonical route family) and call
   `offerRuntime(version, url, sha256)` **before** the first shell call and
   before `install`/`installRuntime`.
4. Add `installRuntime(callback)` to `CompanionShellManager` and surface the
   three `*-runtime` phases in `LinuxShellScreen`; call `installRuntime`
   before `install` so progress is honest.
5. Handle `!info.runtimeReady` in `ready()` and the `"Linux runtime"` string in
   `guarded()`'s `IllegalStateException` branch (next to the existing
   `"No rootfs"` branch), add a `CompanionMessages.runtimeMissing`, and add a
   `CompanionStatus.line` branch so the model is told the truth.
6. Add the runtime's three licences and the companion's own (Mobile-Harness
   MIT, Commons Compress + NOTICE) to Gotcha's licences screen.
7. Record all of it in Gotcha's `CHANGELOG.md`.

Note for whoever does step 3: if blocker 1 is fixed first, Gotcha passing a
`sha256` becomes a convenience rather than a trust input, which is the whole
point. Do blocker 1 first.

## AIR contract gaps

`docs/air-backend-requirement.md` is unusually good for a backend hand-off —
auth, tier, rate limit, headers, both URL shapes, an error table with codes,
logging rules, and an explicit statement of what the client guarantees so the
backend does not assume it away. The decision that **Gotcha**, not the
companion, obtains the URL is right and is correctly justified: Gotcha holds
the session, the companion must stay credential-free (`AGENTS.md`: one-way
interface), and a private release asset cannot be fetched by an anonymous
client. Keep it.

That said, a backend developer implementing it against the code as written
would hit the following, in rough order of how much time each would waste.

1. **The documented 200 body cannot be parsed by the companion.** The doc's
   example returns `version`, `sha256`, `size_bytes`, `download_url`,
   `expires_in_seconds`. The companion's parser requires the keys `version`,
   `url`, `sha256` (`RuntimeSource.kt:189-191`) and **refuses any non-string
   value** — `JsonStrings` fails with `Field "size_bytes" is not a string`
   when it meets a JSON number (`JsonStrings.kt:39`). So the body as specified
   fails twice: wrong key name for the URL, and integers it cannot represent.
   Either the doc must present the companion-facing shape, or (better, since
   Gotcha is the real consumer) the doc must say plainly that this body is
   **Gotcha's** contract and that Gotcha re-shapes it into
   `offerRuntime(version, url, sha256)`.
2. **The endpoint path disagrees with the code.** *(Resolved by PR #4: the
   canonical family is now `/gotcha/shell/*` with no `/v1`, matching the
   compiled path.)* The doc said
   `GET /v1/gotcha/shell/runtime`; the companion compiles
   `https://api.samosa-ai.com` + `/gotcha/shell/runtime/latest`
   (`RuntimeSource.kt:77-80`) — no `/v1`, plus a `/latest` suffix. One of the
   two was wrong and nothing in CI compares them.
3. **The doc says the companion never calls the backend; the code says it
   does.** `air-backend-requirement.md` ("The companion never calls the
   backend and holds nothing but the URL") versus `ShellService.kt:48-49`,
   which wires `BackendRuntimeSource` as the standing fallback. And because
   that fallback sends no `Authorization` header, it cannot satisfy the
   doc's own auth requirement — it would get a 401 on a correctly implemented
   endpoint. Decide: either drop the fallback from the release build (and keep
   it for debug/`-PbackendBaseUrl`), or specify an unauthenticated companion
   endpoint. As it stands the two documents and the code describe three
   designs.
4. **`sha256` semantics are stated correctly and are not implemented.** The
   doc's strongest and most valuable sentence — "It must equal the pin
   compiled into the companion APK, or the companion refuses the download" —
   is currently false (blocker 1). A backend developer reading it will
   reasonably assume a pin mismatch is detectable on the phone and that
   serving a new bundle revision therefore needs a coordinated APK release.
   That assumption is sound; the client just does not enforce it yet. Fix the
   client, not the doc.
5. **`size_bytes` is specified but unused.** The companion has no size field
   in its contract and enforces only its own 4 MiB cap
   (`ProotInstaller.kt:203`). Say whether the client is expected to compare,
   or drop the field from the client-facing shape.
6. **`expires_in_seconds` has no client behaviour.** Nothing on the phone
   tracks it — see correctness risk 4, where a stale pushed URL is retried
   forever. The contract should state who is responsible for re-minting, and
   Gotcha should re-offer before each install attempt.
7. **Version-skew policy is undefined.** `/latest` implies the server picks.
   The doc rules out a `version` parameter ("A future `version` parameter
   would need a defined answer for an unknown version") but then does not say
   what happens when a phone's APK expects revision 1 and the server has moved
   to 2. With a compiled pin, that is a hard failure on every install until an
   APK ships — which is the intended trade-off (plan R3) but should be written
   down as the backend's operational rule: **never replace an asset in place,
   and keep old revisions resolvable**.
8. **No cache/`ETag`/`If-None-Match` and no idempotency guidance** for the
   metadata call, against a 12/hour/user rate limit. One install is one
   lookup plus one download today, but a retry loop on a flaky network burns
   the budget fast; the client does not cache the answer
   (`implementation-notes.md` notes this).
9. **Content-type and `Content-Length` are required of the serve endpoint but
   not checked by the client.** `Download.fetch` ignores `Content-Type`
   entirely and treats a missing `Content-Length` as "unknown"
   (`Download.kt:41`). Harmless, but the doc should not imply the client
   validates them.
10. **Inconsistent with its sibling contract.** *(Resolved by PR #4: both
    contracts now use one `/gotcha/shell` family.)* `backend-download-spec.md` and
    `docs/shell-download-plan.md` used a *relative* `download_path`
    (`/gotcha/shell/download/{token}`) resolved against a configured
    origin, with a documented client-side regex; the runtime contract requires
    an *absolute* `download_url`. Both choices are defensible, but one backend
    implementing two adjacent endpoints two different ways is a smell worth a
    sentence of justification (the runtime one is deliberate — the companion
    must never build a URL from server input, `RuntimeSource.kt:49`).
11. **GPL timing is stated but has no owner or gate.** "No build that
    downloads the bundle may leave the organisation, testers included, until
    the repository is public" (`licensing.md`, repeated here). Nothing
    enforces it — the release workflow checks repo visibility of
    *Gotcha-Shell*, not of `gotcha-proot-dist`. Consider a release-time check
    that `gotcha-proot-dist` is public, which would be the one automated
    guard the licence story is missing.
12. **Minor:** the 403 `SHELL_NOT_IN_PLAN` path produces a dead shell with no
    actionable message on the phone, because the companion's fallback has no
    notion of entitlement; and the doc does not say whether a tier downgrade
    should invalidate already-minted tokens (it says the tier check happens on
    serve, which implies yes — worth stating outright).

## Final checklist

### Shell-only — can be done now, in this order

1. Add the compiled-in runtime pin (`PINNED_SHA256`, and a pinned version) and
   require the resolved bundle's checksum to equal it before any fetch; add a
   unit test that a disagreeing answer is refused. *Blocker 1 / F1.*
2. Extend `Proot.REQUIRED` to all four names. *F3.*
3. Reinstall when the resolved/pinned version differs from the marker, instead
   of returning early. *F4.*
4. Clear or expire a pushed bundle (deadline, or drop on download failure).
5. Add `ensureRuntime()` to `exportFile`.
6. Add a `runtimeInstalling` field to `ShellInfo` (additive) and feed it from
   `ProotInstaller.isInstalling`; raise `INTERFACE_VERSION` to 6 **before**
   Gotcha pins 5, or accept the gap knowingly.
7. Bound the whole download with a deadline. *F5.*
8. Fix `offerRuntime`'s documented exception type (or use `require()`).
9. Gate the loopback-HTTP exception on `BuildConfig.DEBUG`.
10. Reconcile the backend origin: one source of truth, and make the CI release
    note read the value actually compiled in.
11. Licence assets: remove the three movers, add
    `commons-compress-Apache-2.0.txt` and `commons-compress-NOTICE.txt`.
12. `README.md`: description plus a licence section.
13. Rewrite `docs/licensing.md`'s "Where this stands"; update
    `third_party/README.md`; delete or supersede `docs/HANDOFF.md` and
    `docs/release-handoff.md`; refresh `docs/gotcha-handoff.md`.
14. `docs/interface.md`: rows for `installRuntime` and `offerRuntime`, the
    `"No Linux runtime installed"` error, and the fact that most calls may
    now perform a network install.
15. Addendum to `docs/security-audit.md` (F2 fixed; F3/F4/F5 open or fixed as
    the case may be) and to `docs/implementation-notes.md` (interface 5,
    `offerRuntime`, 91 tests).
16. `CHANGELOG.md`: a `0.2.0 (versionCode 5)` section covering the licence
    change, interface 4 **and** 5, and the first-use network requirement.
17. `versionCode = 5`, `versionName = "0.2.0"`.
18. Re-run `./gradlew detekt lintDebug testDebugUnitTest :app:assembleRelease`
    and confirm `checkReleaseApkLicences` prints its message.
19. On a real arm64 phone, the five step-7.4 checks still open:
    `apt-get install -y python3`, an interactive `vim`/`htop`/resize session,
    `ipcs`/`shmget`, airplane mode on a fresh install, and the tampered-bundle
    refusal. Also the update-from-0.1.2-with-an-existing-rootfs path.

### AIR-dependent

20. Agree the runtime endpoint with the backend owner: final path (`/v1/…`
    versus `/latest`), the exact JSON shape Gotcha consumes, whether the
    companion keeps an unauthenticated fallback at all, and the
    never-replace-an-asset operational rule.
21. Implement `GET /gotcha/shell/runtime/latest` plus the serve endpoint
    (route family settled in PR #4).
22. Gotcha: the seven-item list in [the Gotcha-side gap](#the-gotcha-side-gap)
    — AIDL copy, lock, `<` check, backend client, `offerRuntime`,
    `installRuntime` UX, runtime-missing messages, licences screen, changelog.
23. Make `gotcha-proot-dist` public (and ideally assert it in CI) **before**
    any build that downloads the bundle leaves the organisation.
24. Release Gotcha and the companion together; tag `v0.2.0` on `main`.
25. Only then revisit the plan's open questions 1 (legal review of `LICENSE`),
    3 (serve the bundle through the Samosa proxy) and 4 (pin rotation as a
    product feature, which item 1 above makes safe rather than dangerous).

## Checks run for this review

On this workstation, `ANDROID_HOME=$HOME/Android/Sdk`, offline Gradle:

| Command | Result |
|---|---|
| `./gradlew :app:testDebugUnitTest --rerun-tasks` | **91 tests, 0 failures, 0 errors, 0 skipped** (aggregated from `app/build/test-results/testDebugUnitTest/*.xml`) |
| `./gradlew detekt --rerun-tasks` | **BUILD SUCCESSFUL**, no findings, `:app` and `:testclient` |
| `./gradlew :app:lintDebug` | **BUILD SUCCESSFUL** |
| `cat $(ls *.aidl \| LC_ALL=C sort) \| sha256sum` in both repos | shell `8eb4c577…fbbb`, Gotcha `b87f8310…82fe` (equals Gotcha's lock, i.e. Gotcha's copy is self-consistent at interface 2 and three versions behind) |
| `grep -ci affero LICENSE` | `0` |
| `ls app/src/main/assets/licenses/` | four files, none of them the two Commons Compress ones (plan V3 expects three different files) |
| `find . -name '*baseline*' -not -path './.git/*'` | nothing |
| `grep -rn '[0-9a-f]{64}' app/src/main/java` | one pin only, the rootfs one at `RootfsInstaller.kt:133` |

Not run, and not claimed: `assembleDebug`/`assembleRelease` (they need the
NDK/CMake arrangement `implementation-notes.md` describes, and the artefact
checks were already exercised there), anything on a phone, and anything that
starts PRoot. The on-phone results quoted in this document come from
`docs/security-audit.md`'s "Verification on a real device" section and were
not re-run.
