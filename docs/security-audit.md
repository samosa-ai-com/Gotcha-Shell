# Security review: the downloaded Linux runtime

Reviewed 2026-11-20, scoped to the licensing change in
[implementation-plan-closed-source.md](implementation-plan-closed-source.md):
Gotcha Shell stops shipping PRoot, talloc and libandroid-shmem in its APK and
downloads them instead, then executes PRoot as a separate process.

> **Update, 2026-11-20, after implementation.** The download-and-execute path
> was exercised end to end on a real arm64 phone (Android 13, arm64-v8a)
> against a temporary HTTPS endpoint, and it works. What was confirmed and what
> remains open is recorded in
> [Verification on a real device](#verification-on-a-real-device) at the end.
> The findings below are unchanged.

Method: read `AGENTS.md`, `docs/plan.md`, the current tree, and the code and
planned code for this path —
`app/src/main/java/com/gotcha/shell/runtime/RootfsInstaller.kt`,
`ShellRuntime.kt`, `WorkTracker.kt`, `RequestPolicy.kt`, `Rootfs.kt`,
`app/src/main/java/com/gotcha/shell/ShellService.kt`,
`app/src/main/java/com/gotcha/shell/CallerCheck.kt`,
`app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, and steps 2.1–3.6
of the implementation plan. No code was changed for this review, nothing was
run on a phone, and no external test was performed. Items marked **phone**
can only be settled on a real arm64 device.

## Summary

The design is sound: the only thing that authenticates the download is a
SHA-256 compiled into the signed APK, and that is the right choice. The
findings below are about not weakening that, and about failure modes the
current plan does not cap. None of them is a reason to stop the change; F1
and F2 should be settled before the first build that downloads the runtime is
handed to a tester.

| # | Finding | Severity | Owner | Status |
|---|---|---|---|---|
| F1 | A backend-supplied SHA-256 must never replace the compiled pin; "pin rotation" as worded in step 6.6 would hand code execution to the backend | high if implemented as written | design, code worker | **Fixed**: `Proot.PINNED_SHA256` is compiled in and enforced before any fetch |
| F2 | No cap on downloaded size or on decompressed size; a small archive can fill storage | medium | code worker | **Already fixed in the code**: archive capped at 4 MB, expanded at 16 MB, 64 entries (`ProotInstaller`) |
| F3 | The planned `REQUIRED` list names `proot` and `loader` only; a bundle without `libtalloc.so` / `libandroid-shmem.so` installs "ready" and fails at the first spawn | medium | code worker | **Fixed**: all four names required |
| F4 | `if (proot.isReady) return` means a pin rotation that keeps the version string keeps the old bytes | low | code worker | **Fixed**: reinstalls unless the marker equals the pinned version |
| F5 | Only per-read timeouts; a trickling origin can hold the foreground service and the download indefinitely | low | code worker | **Fixed**: `Download.Watchdog` bounds the whole transfer at five minutes |
| F6 | Nothing re-hashes the installed runtime before `execve` | residual, accept | decision |
| F7 | A `-PbundleProot=true` debug build keeps GPL bytes in the APK and pins the public Android debug certificate | process | release | **Mitigated**: the combination with any release task is refused, and `checkReleaseApkLicences` guards the artefact |

## What changes, and what is actually at risk

Before: the four binaries arrive inside the APK. They sit in
`nativeLibraryDir`, which the package manager owns and the app cannot write,
and they are covered by the APK signature.

After: a ~250 KB archive arrives over the network, is written to the app's
cache, hashed, unpacked into `filesDir/proot`, made owner-only executable,
and `execve`d by `libshellspawn.so` with `PROOT_LOADER` and
`LD_LIBRARY_PATH` pointing into that directory. The trust anchor moves from
"whatever the package manager installed" to "a 64-hex constant in the dex",
and that constant is protected by the APK signature — an attacker who wants
to change what runs must change the pin, which means re-signing the APK.

The impact is bounded by the app sandbox, and it is worth being precise about
what a substituted PRoot would actually gain:

- **Not Gotcha's data.** Separate UID, no `sharedUserId`, no storage
  permission, files cross only as descriptors. A malicious runtime cannot read
  `/data/data/com.gotcha` or `/storage/emulated/0/Gotcha`.
- **Not more "run code as the user" than the product already gives.** The
  guest can run anything the user installs with `apt` today. The marginal
  risk is code running as `com.gotcha.shell` *outside* the rootfs: reading the
  app's private files, the rootfs, and whatever the user imported into the
  shell, and reaching the network.
- **The service is not an escalation path.** A runtime process has the app's
  UID, but `CallerCheck` allows only packages `com.gotcha` (and, in debug, the
  test client) with pinned certificates. Same-UID code calling `ShellService`
  is rejected because its package is `com.gotcha.shell`. The caller check does
  not become weaker because a child process went bad.
- **PRoot is not a security boundary.** `docs/plan.md` already says so. A
  runtime that wants to escape the rootfs does not need a vulnerability; it
  owns the path translation.

So the realistic worst case is: a compromised distribution path replaces
PRoot, and the substitute exfiltrates the shell's own files and network
access until an APK with a new pin ships. That is the case the pin exists to
prevent.

## Threat model

**T1. Substitution in transit (hostile Wi-Fi, DNS, proxy).** The pin catches
it. TLS is not what protects integrity here; it protects the temporary URL
and the fact that the bytes the user gets are the bytes the backend named.
A downgrade to plaintext would expose the URL, not the code.

**T2. Substitution at the origin (GitHub account or release compromise).**
The pin catches it until an APK with a new pin ships. This makes write access
to `gotcha-proot-dist` equivalent to the signing key for this artifact, and it
should be treated that way: branch protection, 2FA, and no release asset
replaced in place.

**T3. A compromised or malicious backend.** It can deny service, return 401 /
403 / 503, or point at another host. It cannot substitute code *as long as
the compiled pin is authoritative*. If a future "pin rotation" endpoint is
trusted — the wording in step 6.6 is ambiguous — then the backend becomes
equivalent to the signing key and T3 collapses into "whoever runs the
backend chooses what executes on every phone". **Do not do that.** Rotation
should mean "the backend may supply a URL and a version; the bytes must still
match the pin in the APK", with a new pin delivered by an APK update.

**T4. Token and URL theft.** The GitHub token is server-side, read-only and
scoped to one repository. The phone holds only a temporary URL, and the
companion holds it for the length of the download. If the URL leaks (proxy
logs, a screenshot, a debug log) the exposure is the bundle for its TTL —
bytes that are public at release. Worst case is quota and abuse, not code
execution. The contract therefore says: log the event, never the URL.

**T5. Another app on the phone.** Different UID, so it cannot write
`filesDir` or `cacheDir`. The service stays exported only behind the
signature permission and `CallerCheck`. The debug build pins the public
Android debug certificate, so any `com.gotcha` signed with the debug key can
use it — that is dev-only and is not distributable (F7).

**T6. Archive abuse: traversal, symlinks, device nodes, bombs.**
The planned extractor refuses absolute paths and any name containing `..`,
accepts only directories and regular files, and refuses everything else —
a symlink or device node in the archive means the file is not the one whose
hash was pinned. Extracting into a fresh staging directory and renaming once
means a half-written runtime is never visible as installed, and the marker
is written last. `Rootfs.deleteTree` deletes without following symlinks, so
cleanup cannot be tricked into deleting outside the app.
*Not covered:* compacted size and expanded size (F2). The pin says who made
the archive, not that it is small.

**T7. TOCTOU between hash and exec.** The hash is taken over
`cacheDir/proot-runtime.tar.gz`, which is then re-read for extraction; the
installed files are executed later with no further check. Between those
points only same-UID code can change the bytes: other apps cannot, and there
is no `sharedUserId`. Root, a debugger, or the app itself can. Accepting this
is reasonable; see F6.

**T8. Executing from app storage.** This depends on `targetSdk = 28`.
Android 10+ blocks `execve` of app-home files only for apps targeting 29 or
later. Raising `targetSdk` would break the shell rather than silently weaken
it: the rootfs binaries would stop starting too. The mechanism is already
proven by `filesDir/rootfs/bin/bash`, so the marginal risk is zero — but the
check is worth repeating with the downloaded `proot`, whose loader and
NEEDED libraries resolve from a *different* directory than before (**phone**).

**T9. Environment or library hijack.** `RequestPolicy.checkEnv` refuses
caller-supplied `PROOT_*` and `LD_*`, so Gotcha cannot redirect the loader or
the library search from inside a `run()`. `ShellRuntime` then sets
`PROOT_LOADER`, `PROOT_TMP_DIR` and `LD_LIBRARY_PATH` itself. The change
moves `LD_LIBRARY_PATH`'s first entry from the read-only `nativeLibraryDir`
to a writable directory. That is only acceptable while nothing but the
installer can write there: keep `filesDir/proot` owner-only, never add a
guest-writable path to that variable, and keep the directory out of the PRoot
rootfs mapping.

**T10. Persistence and downgrade.** The version marker records what is
installed; a partial install has no marker and is treated as absent. There
is no network-driven downgrade: the shipped pin is a single value. But the
install short-circuit in F4 means a pin change with the same version string
silently keeps the old runtime.

## What the current code already gets right

- `RootfsInstaller` is the precedent, and the new installer copies its shape:
  download, hash, verify against a constant in the APK, unpack into staging,
  rename, marker last ([`RootfsInstaller.kt`](../app/src/main/java/com/gotcha/shell/runtime/RootfsInstaller.kt)).
- The rootfs extractor resolves each destination's **canonical parent** and
  refuses anything outside the root, which also catches a symlink unpacked
  earlier. The runtime extractor is stricter still: flat archive, no symlinks
  at all.
- Owners only for the runtime binaries (`setExecutable(true, true)`), so
  nothing else on the device can read or run them.
- `android:allowBackup="false"`, so app data is not carried off the device by
  backup.
- No new permission is needed: `INTERNET` is already declared.
- The install runs under `WorkTracker`, so the service is in the foreground
  while it downloads, and a client that goes away cannot abort it — the
  install callback already swallows `RemoteException`. That is the mechanism
  the two-app progress depends on.
- The pin is not a secret and does not need to be. Its value is that changing
  it requires re-signing the APK.

## Findings for the code worker

**F1 — the pin is the only authority.** Accept a backend answer only as a
*URL and a version*. Validate `sha256` as 64 hex characters purely to reject
malformed responses, and then require it to equal the compiled pin. Never
write a backend value into the trust decision, and never compare the
downloaded bytes only with a hash that arrived over the same channel as the
bytes: that is not verification, it is a checksum.

**F2 — cap both sizes.** `Download.fetch` reads until the stream ends with no
`Content-Length` cap, and the extractor has no expanded-size cap. Add a limit
on the archive (a few MB is generous) and a limit on total extracted bytes and
entry count, and fail closed. Otherwise a broken or hostile origin — or a
corrupt release — can fill the device during first run.

**F3 — `REQUIRED` is too short.** `proot` NEEDs `libtalloc.so` and
`libandroid-shmem.so`; listing only `proot` and `loader` lets a truncated
bundle install as ready and then fail at the first spawn with a dynamic
linker error. Require all four names.

**F4 — a pin change must reinstall.** `if (proot.isReady) return` keys only
on the marker, and the marker is a version string. Either compare the
installed version with a constant that changes whenever the pin changes, or
re-verify the hash on upgrade. A security fix in PRoot that keeps the version
string would otherwise never reach an existing install.

**F5 — bound the whole download.** `connectTimeout` / `readTimeout` are
per-operation. Add a total deadline (or enforce the size cap tightly enough
that a trickle cannot hold the service open indefinitely).

**F7 — debug builds.** `-PbundleProot=true` puts GPL bytes back in the APK and
the debug build pins the public Android debug certificate. Both are fine for
a workstation and both are disqualifying for distribution. The release guard
in phase 5 catches the first; nothing catches someone handing a debug APK to
a tester. Say so where the build flag is documented.

## What must be verified on a real arm64 phone

The runtime cannot be exercised on an x86_64 emulator, so these are phone
checks, not CI checks.

1. **The release APK contains no GPL bytes.** `unzip -l Gotcha-Shell.apk |
   grep 'lib/'` shows only `libshellspawn.so`; `strings` on the dex finds the
   pin and the URL but no PRoot. Phase 5's guard task should fail the build
   before this is a manual check.
2. **Download → verify → exec works on a clean install.** Fresh install, clear
   data, enable the shell: the archive arrives, the marker appears, and a
   guest command runs. Check on the newest Android the app supports and on a
   **16 KB page-size** device, since the bundle must be 16 KB-aligned.
3. **The loader and libraries resolve from `filesDir/proot`.** The PRoot
   process is started with `PROOT_LOADER` and `LD_LIBRARY_PATH` pointing at a
   directory the app owns. A wrong path shows up as a spawn failure or a
   dynamic-linker message on the first command, not at install time.
4. **Airplane mode before first use** produces the "runtime not installed"
   path and no partial state; turning the network back on and retrying
   succeeds.
5. **Killing the app mid-download** (swipe away, then `am force-stop`) leaves
   no ready marker; the next start treats the runtime as absent, deletes the
   staging directory and re-downloads.
6. **Disk full** during download and during extraction gives a clean failure,
   not a "ready" runtime.
7. **Wrong bytes are refused.** Serve a modified bundle from a debug build's
   local URL: install must fail, the message must not leak the URL, and the
   archive must be deleted.
8. **The guest cannot write the runtime.** From inside the shell, attempt to
   write `filesDir/proot/proot` and to reach it with `..` from `/`; both must
   fail. This is the assumption that keeps `LD_LIBRARY_PATH` safe.
9. **Progress in both apps.** The companion's notification shows bytes with
   the screen locked, Gotcha mirrors the same progress, and killing Gotcha
   mid-download does not abort it.
10. **No secrets in logs.** `adb logcat` during an install shows no signed
    URL, no session token and no GitHub token.
11. **A differently signed app still cannot bind**, and Gotcha's own check of
    the companion's certificate still passes after the interface bump.
12. **An APK update keeps the runtime working**, and a build with a new pin
    replaces the old runtime rather than short-circuiting (F4).
13. **A build without the runtime, handed a `run`, fails with the intended
    "No Linux runtime installed" message** rather than a crash. This is the
    strings match Gotcha relies on.

## Residual risks

- **Signing-key compromise.** The pin, the caller list and the certificate
  pins all inherit from it. Nothing in this change improves that.
- **Origin compromise between releases.** A malicious bundle is stopped by
  the pin, but users stay on the old bytes until an APK update, so a PRoot
  vulnerability cannot be patched faster than the app can be updated.
- **Same-UID or root tampering after install.** No re-hash at spawn (F6).
  Accept for now; revisit if the runtime ever holds something more valuable
  than the shell's own files.
- **Backend availability.** First run now depends on the backend as well as
  the network. A backend outage is a shell that cannot start, by design — no
  bundled fallback exists, and adding one would break the licence boundary.
- **The private window.** While `gotcha-proot-dist` is private, a build that
  downloads the bundle must not leave the organisation; a GPL source offer
  behind a private repository is not an offer
  ([licensing.md](licensing.md)).
- **TLS trust.** No certificate pinning. Integrity does not depend on it; the
  URL's confidentiality does.

## Out of scope

The AIR implementation itself, Play policy and developer verification, the
rootfs's own trust (same pin mechanism, unchanged), PRoot's ptrace semantics
and guest malware, and every Binder method other than the caller check and
`install`/`installRuntime`.

## Verification on a real device

Run 2026-11-20 on a Samsung SM-M326B (Galaxy M32), Android 13 (API 33),
`arm64-v8a`, with a debug build pointed at a temporary HTTPS endpoint by
`-PbackendBaseUrl=...`. The endpoint served the bundle built from the pinned
submodules. This is the only section of this document that was established by
running the product rather than by reading it.

| Check | Result |
|---|---|
| The caller check refuses a client whose certificate is not pinned | **Confirmed.** An APK signed with an unpinned debug key was refused: `SecurityException: Caller uid 10741 is not allowed`. Nothing was widened to work around it; the *build* was given the correct pin instead |
| The runtime downloads from the network, not the APK | **Confirmed.** `files/proot/` was populated after first use; no GPL bytes are in the installed APK |
| The SHA-256 is checked before anything runs | **Confirmed by construction.** The install completed only with a bundle whose digest matched; the path throws on mismatch (`ProotInstaller`) |
| Downloaded binaries land executable | **Confirmed.** `proot` 1,366,984 B and `loader` 26,240 B both `rwx` |
| Licence texts and the source pointer travel with the binaries | **Confirmed.** `SOURCE.txt` and `licenses/` present in the installed runtime directory, and absent from the APK |
| PRoot starts and runs a command | **Confirmed.** `uname -a` returned `Linux localhost 4.14.186-27095505 ... aarch64 GNU/Linux`, exit 0, in 241 ms |
| The guest is the rootfs, not the host | **Confirmed.** `PRETTY_NAME="Ubuntu 24.04.5 LTS"`, `VERSION_CODENAME=noble` |
| The fake-root extension works | **Confirmed.** `uid=0(root) gid=0(root)` |
| Volume binds resolve | **Confirmed.** `/bin`, `/dev`, `/etc` readable inside the guest |
| **The compiled pin refuses a bundle it does not expect** | **Confirmed.** A build whose `PINNED_SHA256` differed from the one the endpoint offered failed with `IllegalArgumentException: The runtime offered is not the one this build installs`, and no runtime was installed. This is F1 closed, tested against a real endpoint |
| **All four required files install** | **Confirmed.** `proot`, `loader`, `libtalloc.so`, `libandroid-shmem.so`, plus `licenses/` and `SOURCE.txt` |

Still open after this run:

- **Interactive pty sessions** (`openSession`) were not exercised, only `run`.
- **`apt install`** was not attempted. It is the heaviest real user of
  `--link2symlink` and the `chown`/`chmod` extensions.
- **The `bundleProot=true` debug path** was built natively but not run on the
  device; only the downloaded path was.
- **F1 and F2** remain findings. This run confirms the *current* behaviour is
  correct; it does not settle what a future pin-rotation change should do.
- **Backend:** the endpoint used was temporary and local. The real contract in
  [air-backend-requirement.md](air-backend-requirement.md) has not been
  implemented yet.
