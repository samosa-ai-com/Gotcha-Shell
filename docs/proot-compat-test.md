# Compatibility test: built-in PRoot (Shell versionCode 6)

Run this before releasing the first Gotcha Shell that carries PRoot. It covers
the four Gotcha × Shell combinations and an update over a Linux system that is
already in use.

## The builds

| Name      | What it is |
|-----------|------------|
| old Shell | 0.2.0, versionCode 5: downloads PRoot through `offerRuntime` |
| new Shell | the `feat/builtin-proot` build with **versionCode 6**. The source still says 5 until the release bump, and Gotcha tells the two apart only by versionCode, so bump it first or the "new Shell" cases test the old path. |
| old Gotcha | the latest Gotcha release from GitHub: it always calls `offerRuntime` before install and repair, and before a command whenever `runtimeReady` is false |
| new Gotcha | Gotcha with "skip the runtime fetch for a Gotcha Shell that carries PRoot": for Shell 6 or later it fetches no runtime source and hides the Linux runtime row |

Both apps must be signed with the same key (release with release, debug with
debug), or Gotcha refuses the companion before any of this matters. Use a
Pro account. Install each build over the previous one and never uninstall
either app.

## The matrix

For each case, check the same three things: a command from chat
(`uname -a`), the terminal (open it, run `ls /`), and Settings ▸ Shell ▸
Gotcha Shell.

| # | Gotcha | Shell | Expected |
|---|--------|-------|----------|
| 1 | old | old | As today: on first use the runtime downloads, then commands and the terminal work. The settings page shows a "Linux runtime" row. |
| 2 | old | new | Commands and the terminal work at once with no runtime download (Shell reports `runtimeReady` true, so old Gotcha never offers a source before a command). Install and Repair still call `offerRuntime` first; Shell ignores the call and the action goes on. The "Linux runtime" row shows "Installed and verified." |
| 3 | new | old | Same as case 1: Gotcha sees versionCode 5 and offers the runtime source as before. |
| 4 | new | new | Commands and the terminal work. Gotcha sends no runtime source request (check the backend log or a proxy: no call to the runtime route). There is no "Linux runtime" row. |

## Update over an existing Linux system

1. Start from old Gotcha and old Shell with the Linux system installed and in
   use. Install a package (`apt install -y cowsay`), and create a file in the
   home directory (`echo kept > ~/marker`).
2. Note the data size shown in Settings ▸ Shell ▸ Gotcha Shell.
3. Install the new Shell over it (from the Pro download in Gotcha, the way
   users will get it).
4. Check that:
   - `cat ~/marker` prints `kept`, and `cowsay hi` works: the Linux system and
     its files were left alone;
   - the data size went down a little, not to zero: the old PRoot download
     (`proot/`, `proot-staging/` and `proot-version`) is removed on start,
     and nothing else is;
   - no Repair or reinstall was needed.
5. Then update Gotcha to the new build and run case 4's checks again.

## What runs without a phone

These were run on a computer and passed:

- Shell, `./gradlew testDebugUnitTest detekt lintDebug assembleDebug`. It
  includes `ProotTest`:
  - "removeDownloadedCopy removes the old download and nothing else": the
    update step above, with a fake rootfs next to the old download;
  - "removeDownloadedCopy does not follow a symlink into the rootfs";
  - "removeDownloadedCopy tolerates an absent download";
  - readiness of the built-in binary.
- Gotcha, `./gradlew :app:detekt :app:testDebugUnitTest :app:lintDebug
  :app:assembleDebug`, and the `-Pfdroid` build. It includes these tests in
  `CompanionShellBackendTest`:
  - "a Shell that carries PRoot is not fetched a runtime source" (case 4);
  - "a Shell older than the built-in PRoot is still offered a source"
    (case 3);
  - "only Shell 6 and later count as carrying PRoot";
  - the existing runtime-offer tests (case 1's behaviour, unchanged).
- Case 2 needs no Gotcha change. It rests on two facts:
  - new Shell's `offerRuntime` returns after its caller check without doing
    anything, and `installRuntime` returns null when the built-in PRoot is
    ready;
  - old Gotcha only calls `offerRuntime` before a command or terminal session
    when `runtimeReady` is false, which new Shell never reports.

  Both were checked by reading the code. Only a phone can show it end to end.
- Both release APKs build reproducibly from two different checkout paths.

## Results on a phone (2026-12-13)

One arm64 phone on Android 12 with a Pro account. It started with Gotcha
2.0.1 and Shell 0.2.0, with a Linux system (Ubuntu 24.04.5, 565.9 MB)
holding the user's own files and packages. Both apps were updated in place
and never uninstalled.

| Case | Result |
|---|---|
| Update over an existing Linux system | **Pass.** Installed Shell 0.3.0 (versionCode 6, release-signed) over 0.2.0. The Linux system was still installed, with the user's files in `/root` and the installed vim and perl. No Repair or reinstall was needed. The built-in PRoot also runs from `adb shell` (`--version` prints 5.1.107.91; `-0` gives fake root through `libprootloader.so`). |
| 2. old Gotcha, new Shell | **Pass.** With Gotcha 2.0.1, the settings page shows the "Linux runtime" row as "Installed and verified." The terminal opens into the existing system. A chat command (`uname -m`, `ls /root`) exits 0 with the right output. Repair finishes without an error. |
| 4. new Gotcha, new Shell | **Pass.** With Gotcha from `feat/fdroid-build` (GitHub build), there is no "Linux runtime" row. The terminal, a chat command and Repair work as in case 2. |
| 1. old Gotcha, old Shell | Not run. Shell 0.2.0's runtime download needs a backend route that is not live, so this case could not work before the change either. |
| 3. new Gotcha, old Shell | Not run. Once 0.3.0 is installed, a release Shell cannot be downgraded without an uninstall, which would delete the Linux system. Covered by Gotcha's unit tests. |

Not checked: whether the old PRoot download was removed from `filesDir`. A
release build cannot be inspected from adb, so this rests on `ProotTest`.
