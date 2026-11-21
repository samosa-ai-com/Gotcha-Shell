> **Historical.** Written before the closed-source conversion of 2026-11-20.
> Licensing and runtime questions below are settled; see `docs/licensing.md`.

# Handoff: first signed release of Gotcha Shell

Written 2026-11-13 by the Claude session working in `../Gotcha`, for the
session working in this repository. Read `AGENTS.md` first; its rules apply
to everything below. `docs/plan.md` has a new "Distribution" section that
records the decisions this note relies on.

> Update 2026-11-14: two decisions below have changed. Gotcha will download
> and install the companion for Pro users, and Gotcha does the Pro check.
> The companion still gets no licence or entitlement code. See "Pro access"
> and "Distribution" in `docs/plan.md`.

## What is wanted

A properly signed release build of Gotcha Shell, version `0.1.0`, kept
private, that testers install by hand.

Decisions the user has made:

- **The companion stays private.** This repository is private and stays so.
  The APK is not published anywhere public and is not bundled into Gotcha.
- **Testers install the APK manually** for now. Gotcha does not download or
  install it. Gotcha only looks for the installed app `com.gotcha.shell` on
  the phone, checks its certificate, and uses it when it is there.
- **A Pro subscription will gate the download later.** Gotcha has no
  subscription system yet, so nothing for it is built now. Do not add
  licence checks, entitlement calls or download code to the companion.
- **Same signing key as Gotcha.**
- **First version: `0.1.0`.**

So there is no `update.json` entry and no public URL to produce. The output
of this task is a signed APK on a private release, plus the facts listed
under "What to report back".

## Where the Gotcha side stands

Branch `feat/companion-shell` in `../Gotcha`, committed, not pushed:

- `CompanionShellBackend` runs commands through `startJob` / `pollJob` /
  `killJob`, with `run` for short internal calls and `exportFile` for
  `pull_from_shell`. It uses interface version 2 and refuses any other.
- Gotcha carries a copy of the six AIDL files from this repository at
  `eb3fd14`, pinned by hash in `app/shell-interface.lock`.
- Before each bind, Gotcha checks that `com.gotcha.shell` is signed with the
  same certificate as Gotcha itself (`PackageManager.checkSignatures`).
- Settings → Linux shell shows status and disk use and offers Install the
  Linux system, Repair, Reset and Uninstall. When the companion is absent
  it says the app is in private testing and is installed separately.
- The tools are `run_shell` and `pull_from_shell`. Shell output is labelled
  as untrusted before Gotcha's model reads it.

Checked on one arm64 phone with a release-signed Gotcha and a release-signed
companion: the bind succeeds without any Autostart setting, the page reports
`ubuntu-24.04.5` installed, `cat /etc/os-release` returns Ubuntu, and
`apt-get install cowsay` followed by running it works. The companion APK
used there was a release build of `eb3fd14` that was zipaligned and signed
by hand with Gotcha's keystore, because this repository has no release
signing yet.

Not yet checked on a phone: file export, timeouts, cancellation, stdin,
Repair and Reset.

## The signing key: use Gotcha's

Gotcha Shell is signed with the same release keystore as Gotcha. This is
required, not a preference: the signature permission
`com.gotcha.permission.SHELL`, the companion's caller check and Gotcha's
check before binding all depend on the two certificates being identical.

- Release certificate SHA-256:
  `995ce4ebded0512b93bb558aa89ad0ee37e2220adbc82c8d1a1b26762482063b`.
  It is already the pinned value in `app/build.gradle.kts`.
- On this machine, the keystore path, passwords and alias are in
  `../Gotcha/local.properties` under `RELEASE_STORE_FILE`,
  `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`.
  Use the same four property names in this repository's `local.properties`
  (gitignored). Read them in Gradle; never print them, copy them into a
  tracked file, or put them on a command line that ends up in a log.
- In CI, Gotcha's `.github/workflows/release.yml` takes the keystore from
  the secrets `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`,
  `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`, and compares the built
  APK's certificate with the repository variable `RELEASE_CERT_SHA256`.
  The user has agreed to add the same secrets and variable to this
  repository. Ask them to do it when the workflow is ready; do not try to
  read the values out of Gotcha's CI.
- Never commit the keystore.

## What to build

1. **Release signing in Gradle.** A `release` signing config in
   `app/build.gradle.kts`, wired up only when the four properties are
   present, as Gotcha does (`../Gotcha/app/build.gradle.kts`, the
   `signingConfigs` block and the `release` build type). A release build
   without a keystore must fail or stay unsigned; it must never fall back
   to the debug key silently.
2. **Release build check.** After `assembleRelease`, verify with
   `apksigner verify --print-certs` that the certificate is the one above.
   Confirm the release build's `ALLOWED_CALLERS` is only `com.gotcha` and
   its `PINNED_CERT_SHA256` is only the release certificate, and that the
   test client is refused.
3. **Version.** Set `versionName` to `0.1.0` and `versionCode` to 2. Add
   `CHANGELOG.md` if it is still missing and record interface version 2
   in it.
4. **Release workflow.** A GitHub Actions workflow that, on a version tag,
   builds the release APK (NDK 28.2.13676358, CMake 3.22.1, arm64-v8a),
   signs it, checks the certificate, and attaches it to a release in this
   private repository as `Gotcha-Shell.apk`, together with its SHA-256.
   Gotcha's `release.yml` is a model for the signing and certificate
   steps; leave out everything about `update.json`. Nothing in the
   workflow may publish the APK outside this repository.
5. **Source for the GPL parts.** Whoever receives the APK, testers
   included, is entitled to the source of PRoot (GPL-2.0) and talloc
   (LGPL-3.0) as built, with local changes. Make sure a release can be
   matched to the exact third-party sources and build scripts
   (`third_party/`, the CMake files), and propose to the user how that
   source is offered to recipients. Do not make anything public yourself.
6. **Branch and tag.** Work on a branch off `development`, merge to
   `development`, then to `main`, and tag `v0.1.0` on `main`. Commit or
   push only when the user asks.

## Questions to raise with the user

- **The `LICENSE` file.** Settled 2026-11-20: it is proprietary, and no GPL
  binary ships in the APK (see `docs/licensing.md`). The three GPL/LGPL texts under
  `app/src/main/assets/licenses/` were replaced by the Apache Commons Compress
  licence and NOTICE, which are the only third-party terms that still travel in
  the APK. The downloaded runtime carries its own notices.
- **Rootfs source.** `RootfsInstaller.kt` downloads the Ubuntu base archive
  from `cdimage.ubuntu.com` and checks it against a SHA-256 pinned in the
  app. If Ubuntu replaces or removes that point release, new installs fail
  until a companion update ships. Ask whether that is acceptable or
  whether the archive should be mirrored somewhere private.
- **Background processes.** Gotcha tells its model not to rely on a process
  started with `&` or `nohup` surviving after a command returns. State
  what actually happens when a job's main process exits while a child is
  still running, and add it to `docs/interface.md`.

## What to report back

| Item | Example |
|---|---|
| Where the signed APK is | the private release `v0.1.0`, asset `Gotcha-Shell.apk` |
| `versionName` and `versionCode` | `0.1.0`, `2` |
| SHA-256 of the APK file | 64 hex characters |
| Certificate SHA-256 of the APK | must be `995ce4eb…482063b` |
| Interface version from `getInfo()` | `2` |
| Commit the release was built from | short hash |
| Whether any AIDL file changed since `eb3fd14` | yes or no |

If an AIDL file changed, say so before releasing. Gotcha pins its copy by
hash and refuses an interface version it does not know, so both sides have
to move together.

## Later, not now

When Gotcha gets a Pro subscription, the companion will be downloaded
through Gotcha's backend by entitled users only, and Gotcha will check the
entitlement before binding. A stronger form, in which the backend issues a
signed licence that the companion verifies itself, would need an additive
change to the Binder interface. None of this is to be built yet; it is
here so that nothing in the release work closes it off.

## Rules that still apply

- Do not weaken the caller check, add permissions, add exported components
  or raise `targetSdk` to make a release tool or lint check pass.
- The test client stays debug-only and must not be accepted by a release
  build.
- Anything that starts PRoot is verified on a real arm64 phone. When
  installing on the user's phone, install over existing builds, never
  uninstall Gotcha, and do not inject input while the user may be using
  it. The phone currently has a release-signed companion `0.0.1`; a
  debug-signed build cannot be installed over it, but the signed `0.1.0`
  can.
- No attribution lines in commits or pull requests; pull request text does
  not name phone models; push with
  `GIT_SSH_COMMAND="ssh -o BatchMode=yes" git push ...`.
