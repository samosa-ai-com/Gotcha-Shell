# Code Review: GitHub PR #3 (samosa-ai-com/Gotcha-Shell)

**Branch:** `docs/shell-download-plan -> development`  
**Commits:** `83c087e` .. `8518783` (8 commits, +7288 -1172 lines, 42 files)  
**Review Type:** Read-only independent code review  

---

## Verdict

**Merge after fixes.** The core architecture correctly achieves its licensing objective: GPL-2.0/LGPL-3.0 binaries (`proot`, `loader`, `libtalloc.so`, `libandroid-shmem.so`) are completely excised from the release APK, leaving only `libshellspawn.so`, and this invariant is guarded both by Gradle (`checkReleaseApkLicences`) and CI. Furthermore, the compiled constants `Proot.PINNED_SHA256` and `Proot.PINNED_VERSION` strictly anchor bundle verification before and after network download, eliminating server-side code substitution. However, there are two major functional bugs in error handling and cache invalidation: `ProotInstaller` throws `IllegalArgumentException` on pin validation, which escapes uncaught across Binder in `ShellService.installRuntime` and bypasses error wrapping in `ensureRuntime`, and `ProotInstaller` fails to clear expired pushed URLs when downloads fail with HTTP errors (such as 403 or 404). These bugs, along with a hardcoded version constant in `ProotInstaller`, a gap in the Gradle `bundleProot` guard, and outdated documentation, must be resolved before merging.

---

## Findings Table

| ID | Severity | File:Line | What is wrong | Why it matters |
|---|---|---|---|---|
| F-01 | Major | [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:57-61`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L57-L61) | `ProotInstaller` uses `require()` instead of `check()` for pin verification, throwing `IllegalArgumentException`. | `ShellService.installRuntime` and `ensureRuntime` only catch `IOException` and `IllegalStateException`. `IllegalArgumentException` escapes uncaught across Binder instead of returning an error string, and bypasses error wrapping in `ensureRuntime`. |
| F-02 | Major | [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:70-75`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L70-L75) | `ProotInstaller` only catches `IOException` when attempting to clear a failed pushed URL; `Download.fetch` throws `IllegalStateException` on HTTP errors (e.g. 403, 404). | When a temporary or signed URL expires or fails with an HTTP error, `clear()` is never executed. The dead URL remains cached for up to 10 minutes, causing all subsequent install attempts to fail repeatedly. |
| F-03 | Minor | [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:60`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L60) | Line 60 hardcodes `Proot.PINNED_VERSION` instead of referencing the constructor property `pinnedVersion`. | Breaks modularity and testability. Any caller or test supplying a custom `pinnedVersion` will fail validation with `IllegalArgumentException`. Unit tests passed only because the test constant equaled `"5.1.107.91-1"`. |
| F-04 | Minor | [`app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt:148-152`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt#L148-L152) | `PushedRuntimeSource.resolve()` holds its synchronized monitor lock while executing blocking network I/O in `fallback.resolve()`. | Gotcha's Binder calls to `offerRuntime()` block on the same monitor for up to 30 seconds if the fallback backend connection hangs or times out. |
| F-05 | Minor | [`app/build.gradle.kts:43-49`](file:///home/rishabh/github_projects/Gotcha-Shell/app/build.gradle.kts#L43-L49) | `bundleProot` release refusal check only inspects `taskNames.filter { it.contains("elease") }`. | Running `./gradlew assemble -PbundleProot=true` or `./gradlew build -PbundleProot=true` bypasses the configuration-time check because composite task names do not contain `"elease"`. |
| F-06 | Minor | [`docs/interface.md:5,28-44`](file:///home/rishabh/github_projects/Gotcha-Shell/docs/interface.md#L5) | `docs/interface.md` header states `Interface version: 2`, and the calls table omits `installRuntime` and `offerRuntime`. | Outdated documentation misleads downstream developers integrating Gotcha with the companion service. |
| F-07 | Nit | [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:73`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L73) | Direct typecast `(source as? PushedRuntimeSource)?.clear()` in `ProotInstaller` leaks implementation details. | Violates interface abstraction. If `source` is wrapped by a decorator, logging, or delegation wrapper, `clear()` silently no-ops. |
| F-08 | Nit | [`app/src/main/java/com/gotcha/shell/runtime/Download.kt:117,132`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/Download.kt#L117) | `Watchdog` field `fired` is only set to `true` by `cancel()`, never when the deadline actually triggers. | Misleading naming: `fired` represents `cancelled`. When the deadline fires, `fired` remains `false`. |

---

## Detailed Findings

### Confirmed Bugs

#### F-01: `ProotInstaller` pin validation throws `IllegalArgumentException`, escaping Binder handling
- **File & Line:** [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:57-61`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L57-L61)
- **Code:**
  ```kotlin
  require(bundle.sha256 == pinnedSha256) {
      "The runtime offered is not the one this build installs"
  }
  require(bundle.version == Proot.PINNED_VERSION) {
      "The runtime offered is version ${bundle.version}, not ${Proot.PINNED_VERSION}"
  }
  ```
- **Context:**
  In [`app/src/main/java/com/gotcha/shell/ShellService.kt:244-248`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/ShellService.kt#L244-L248) (`installRuntime`):
  ```kotlin
  } catch (e: IOException) {
      "Runtime install failed: ${e.message}"
  } catch (e: IllegalStateException) {
      "Runtime install failed: ${e.message}"
  }
  ```
  In [`app/src/main/java/com/gotcha/shell/ShellService.kt:309-313`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/ShellService.kt#L309-L313) (`ensureRuntime`):
  ```kotlin
  } catch (e: IOException) {
      error("Could not install the Linux runtime: ${e.message}")
  } catch (e: IllegalStateException) {
      error("Could not install the Linux runtime: ${e.message}")
  }
  ```
- **Failure Scenario:**
  Kotlin `require()` throws `IllegalArgumentException`. When a backend or Gotcha pushes an invalid checksum or version, `ProotInstaller.install` throws `IllegalArgumentException`.
  1. For `installRuntime()`, AIDL defines `@nullable String installRuntime(...)` returning an error message on failure. Because `IllegalArgumentException` is uncaught, it is rethrown across Binder rather than returning an error string.
  2. For `ensureRuntime()`, the contract in [`docs/interface.md:135`](file:///home/rishabh/github_projects/Gotcha-Shell/docs/interface.md#L135) and [`docs/gotcha-changes.md:95`](file:///home/rishabh/github_projects/Gotcha-Shell/docs/gotcha-changes.md#L95) promises `IllegalStateException("Could not install the Linux runtime: ...")`. Because `ensureRuntime` only catches `IOException` and `IllegalStateException`, an unwrapped `IllegalArgumentException` is propagated across Binder, breaking Gotcha's error-matching logic.
- **Fix:**
  Replace `require(...)` with `check(...)` in `ProotInstaller.kt:57, 60`, or expand the catch blocks in `ShellService.kt` to also catch `IllegalArgumentException`.

---

#### F-02: Expired/failed pushed URLs are never cleared on HTTP errors
- **File & Line:** [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:70-75`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L70-L75)
- **Code:**
  ```kotlin
  try {
      Download.fetch(bundle.url, archive, PHASE_DOWNLOAD, progress, MAX_ARCHIVE_BYTES)
  } catch (e: java.io.IOException) {
      // A pushed URL that no longer works must not be retried
      // forever; drop it so the next attempt asks afresh.
      (source as? PushedRuntimeSource)?.clear()
      throw e
  }
  ```
- **Context:**
  In [`app/src/main/java/com/gotcha/shell/runtime/Download.kt:42`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/Download.kt#L42):
  ```kotlin
  val code = connection.responseCode
  check(code == HttpURLConnection.HTTP_OK) { "Download failed: HTTP $code" }
  ```
- **Failure Scenario:**
  The PR claims: *"A pushed URL expires (10 min) and is cleared when a download fails."*
  However, when an opaque or signed URL expires or is revoked, the HTTP server responds with HTTP 403 Forbidden, 404 Not Found, or 410 Gone. `Download.fetch` handles this with `check(code == HttpURLConnection.HTTP_OK)`, which throws `IllegalStateException`.
  Because `ProotInstaller.kt:70` catches only `java.io.IOException`, the `catch` block is completely bypassed when an HTTP error occurs. `(source as? PushedRuntimeSource)?.clear()` is never invoked.
  As a result, the dead URL remains stored in `PushedRuntimeSource.pushed` for up to 10 minutes (`DEFAULT_TTL_MS`). Any subsequent call to `run`, `installRuntime`, or `openSession` during those 10 minutes continues attempting the dead URL and failing immediately, without falling back to the backend or giving Gotcha a chance to provide a fresh URL.
- **Fix:**
  Catch `Exception` in `ProotInstaller.kt:70`:
  ```kotlin
  } catch (e: Exception) {
      (source as? PushedRuntimeSource)?.clear()
      throw e
  }
  ```

---

#### F-03: `ProotInstaller` hardcodes `Proot.PINNED_VERSION` ignoring constructor parameter
- **File & Line:** [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:60`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L60)
- **Code:**
  ```kotlin
  require(bundle.version == Proot.PINNED_VERSION) {
      "The runtime offered is version ${bundle.version}, not ${Proot.PINNED_VERSION}"
  }
  ```
- **Context:**
  Constructor at [`app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt:32`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/ProotInstaller.kt#L32):
  ```kotlin
  class ProotInstaller(
      private val proot: Proot,
      private val cacheDir: File,
      private val source: RuntimeSource = RuntimeSource.backend(),
      private val pinnedVersion: String = Proot.PINNED_VERSION,
      private val pinnedSha256: String = Proot.PINNED_SHA256,
  )
  ```
- **Failure Scenario:**
  The constructor parameter `pinnedVersion` was added specifically so tests could supply synthetic bundle versions. Lines 51 and 82 properly use `pinnedVersion`, and line 57 uses `pinnedSha256`. However, line 60 checks `bundle.version == Proot.PINNED_VERSION`.
  If a caller initializes `ProotInstaller` with `pinnedVersion = "custom-1.0"`, validation fails. In `ProotInstallerTest.kt`, the tests passed only because `private const val VERSION = "5.1.107.91-1"` happened to be identical to `Proot.PINNED_VERSION`.
- **Fix:**
  Change line 60 to:
  ```kotlin
  check(bundle.version == pinnedVersion) {
      "The runtime offered is version ${bundle.version}, not $pinnedVersion"
  }
  ```

---

#### F-04: Blocking network I/O under synchronized monitor lock in `PushedRuntimeSource`
- **File & Line:** [`app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt:148-152`](file:///home/rishabh/github_projects/Gotcha-Shell/app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt#L148-L152)
- **Code:**
  ```kotlin
  @Synchronized
  override fun resolve(): RuntimeBundle {
      val current = pushed
      return if (current != null && clock() < expiresAt) current else fallback.resolve()
  }
  ```
- **Failure Scenario:**
  Both `offer(...)` and `resolve()` are synchronized on the `PushedRuntimeSource` instance. When no bundle is pushed (or the pushed bundle has expired), `resolve()` invokes `fallback.resolve()`.
  `BackendRuntimeSource.resolve()` initiates an HTTP request with a 15-second connect timeout and a 15-second read timeout.
  While this network I/O is blocked, the lock on `PushedRuntimeSource` is held. If Gotcha attempts to call `offerRuntime(...)` to provide a signed URL, Gotcha's Binder thread is blocked for up to 30 seconds waiting for the monitor.
- **Fix:**
  Do not hold the instance lock across `fallback.resolve()`:
  ```kotlin
  override fun resolve(): RuntimeBundle {
      val current = synchronized(this) {
          pushed?.takeIf { clock() < expiresAt }
      }
      return current ?: fallback.resolve()
  }
  ```

---

#### F-05: Gradle `bundleProot` release refusal check misses composite tasks
- **File & Line:** [`app/build.gradle.kts:43-49`](file:///home/rishabh/github_projects/Gotcha-Shell/app/build.gradle.kts#L43-L49)
- **Code:**
  ```kotlin
  if (bundleProot) {
      val releaseTasks = gradle.startParameter.taskNames.filter { it.contains("elease") }
      check(releaseTasks.isEmpty()) {
          "bundleProot=true cannot be combined with a release task (${releaseTasks.joinToString()}). " +
              "PRoot is GPL-2.0 and must never ship in a released APK; see docs/licensing.md."
      }
  }
  ```
- **Failure Scenario:**
  Executing `./gradlew assemble -PbundleProot=true --dry-run` succeeds without failing configuration. Because `gradle.startParameter.taskNames` is `["assemble"]` (which does not contain `"elease"`), the configuration check is bypassed.
  When executed, `assemble` includes `:app:assembleRelease`. While the post-build task `checkReleaseApkLicences` will catch the forbidden libraries after compilation, the intended configuration-time refusal is bypassed for standard composite tasks (`assemble`, `build`).
- **Fix:**
  Check `taskNames` for `assemble` or `build`, or attach the check to `gradle.taskGraph.whenReady`:
  ```kotlin
  gradle.taskGraph.whenReady {
      if (bundleProot && allTasks.any { it.name.contains("Release") }) {
          throw GradleException("bundleProot=true cannot be combined with a release build.")
      }
  }
  ```

---

#### F-06: Outdated interface version in `docs/interface.md`
- **File & Line:** [`docs/interface.md:5,28-44`](file:///home/rishabh/github_projects/Gotcha-Shell/docs/interface.md#L5)
- **Code:**
  ```markdown
  Interface version: 2.
  ```
- **Failure Scenario:**
  `ShellService.INTERFACE_VERSION` is 6, and AIDL defines methods through interface version 6. While lines 108–138 of `docs/interface.md` explain interface versions 4 through 6, line 5 still states `Interface version: 2`, and the calls table (lines 28–44) omits `installRuntime` and `offerRuntime`.
- **Fix:**
  Update line 5 to `Interface version: 6` and add `installRuntime` and `offerRuntime` to the calls table.

---

### Suspicions Evaluated and Cleared

1. **Deadlock between Binder threads and `WorkTracker`:**
   - *Concern:* Multiple threads entering `ensureRuntime()` while `work.around` is active could deadlock with `ProotInstaller.install`.
   - *Finding:* Not a bug. `WorkTracker.around` only synchronizes during `begin()` and `end()` to increment/decrement a counter. It does not hold any lock during the execution of the user block. There is no lock nesting between `WorkTracker` and `ProotInstaller`.
2. **Leaked threads in `Download.Watchdog`:**
   - *Concern:* Spawning a raw `Thread` per download could leak threads under high load or network failure.
   - *Finding:* Not a bug. The thread is marked `isDaemon = true`. In `Download.fetch`, the `finally` block guarantees `watchdog.cancel()`, which sets `fired = true` and calls `thread.interrupt()`. Sleeping threads immediately wake and terminate.
3. **Loopback HTTP leak in Release APK:**
   - *Concern:* `Download.requireSecure` allows plain HTTP for loopback hosts.
   - *Finding:* Not a bug. The check is gated by `BuildConfig.DEBUG && parsed.host in LOOPBACK_HOSTS`. In release builds, `BuildConfig.DEBUG` is compiled as `public static final boolean DEBUG = false`, allowing R8/D8 to dead-code eliminate the branch entirely.
4. **Symlink / Directory Traversal attacks in `ProotInstaller`:**
   - *Concern:* Tar extraction could be vulnerable to Zip Slip or symlink overwrite.
   - *Finding:* Fully protected. `extractEntry` explicitly rejects symlinks and hardlinks (`check(!entry.isSymbolicLink && !entry.isLink)`), canonicalizes paths to verify they stay within staging (`check(dest.canonicalPath.startsWith(...))`), and validates component names (`safeName`).
5. **Caller Check bypass on new AIDL methods:**
   - *Concern:* New AIDL methods (`installRuntime`, `offerRuntime`) might bypass `enforceCaller()`.
   - *Finding:* Fully protected. Both methods call `enforceCaller()` at entry. `CallerCheckCoverageTest` uses reflection over `IShellService` to ensure every method starts with `enforceCaller()`, and passes.

---

## Claims I Could Not Verify

1. **Real-device runtime execution on arm64 hardware:**
   - Verification was conducted on a Linux x86_64 workstation. Native PRoot execution, ptrace emulation, and SEAndroid 16 KB page-size handling cannot be executed on x86_64 host without an attached arm64 physical device. (The repo audit records verification on a Galaxy M32, Android 13).
2. **End-to-end integration with live Samosa AIR backend:**
   - The production endpoint `https://api.samosa-ai.com/gotcha/shell/runtime/latest` does not yet exist on the live backend, as noted in `docs/air-backend-requirement.md`. Verification of `BackendRuntimeSource` was conducted against local mock servers (`TestHttpServer`).
3. **Offline execution of bundled PRoot (`-PbundleProot=true`):**
   - Submodules `third_party/proot` and `third_party/libandroid-shmem` are git submodules whose offline bundle execution path was not run on a physical device.

---

## Ordered List of Changes Required Before Merge

1. **Fix exception types in `ProotInstaller.kt:57,60`:** Replace `require(...)` with `check(...)` so pin validation failures throw `IllegalStateException`, matching what `ShellService.installRuntime` and `ensureRuntime` catch.
2. **Fix failure invalidation in `ProotInstaller.kt:70`:** Change `catch (e: java.io.IOException)` to `catch (e: Exception)` so that HTTP 4xx/5xx errors or checksum mismatches clear the dead pushed URL from `PushedRuntimeSource`.
3. **Use constructor parameter in `ProotInstaller.kt:60`:** Replace `Proot.PINNED_VERSION` with `pinnedVersion`.
4. **Refactor `PushedRuntimeSource.resolve()` to avoid holding lock during network I/O:** Call `fallback.resolve()` outside the synchronized block.
5. **Tighten `app/build.gradle.kts` release task filter:** Hook the `bundleProot` check into `gradle.taskGraph.whenReady` so composite tasks like `assemble` and `build` cannot run with `bundleProot=true`.
6. **Update `docs/interface.md`:** Bump header to `Interface version: 6` and add `installRuntime` and `offerRuntime` to the calls table.
7. **Add missing unit tests:**
   - Test `PushedRuntimeSource` TTL expiration (`clock() >= expiresAt`) and `clear()`.
   - Test that an HTTP error (e.g. 404/403) during download clears `PushedRuntimeSource`.
   - Test `Download.Watchdog` timeout and cancellation.
   - Test `ShellService.installRuntime` returns an error string on pin mismatch.

## Resolution

All six findings were fixed after this review. Verified: 97 unit tests, detekt, lint, and `assembleRelease` passing the licence guard.

| id | Status |
|---|---|
| F-01 (require vs check) | **Fixed.** Both pin refusals use `check()`, so they raise `IllegalStateException` and `ShellService` turns them into an error message. Tests now assert the exception *type*, not just the message. |
| F-02 (dead URL retained) | **Fixed.** The pushed URL is cleared on any failure of `Download.fetch`, which reports a 403/410 as `IllegalStateException`, not `IOException`. |
| F-03 (hardcoded version) | **Fixed.** The version comparison and marker use `pinnedVersion`. |
| F-04 (lock held during I/O) | **Fixed.** `resolve()` reads the pushed answer under the lock and calls the fallback outside it. |
| F-05 (composite task bypass) | **Fixed and verified.** `assemble -PbundleProot=true` is now refused; `assembleDebug -PbundleProot=true` still builds. |
| F-06 (`docs/interface.md` stale) | **Fixed.** States version 6, with rows for `installRuntime` and `offerRuntime`. |
