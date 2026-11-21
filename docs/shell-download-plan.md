# Gotcha Shell download implementation plan

Planning snapshot: 2026-11-20. No production implementation is included.
The companion repository owns this document and the
[backend contract](backend-download-spec.md). Paths prefixed `AIR/` mean
`/home/rishabh/github_projects/AIR-Gotcha/`; paths prefixed `Gotcha/` mean
`/home/rishabh/github_projects/Gotcha/`. Other paths are in Gotcha-Shell.
Future implementation commands below are instructions, not checks already run.
Do not run deployment commands or access private secrets to implement this plan.

## Goal

Let an eligible Gotcha user download the signed companion through AIR, with
GitHub as the private origin and a verified VPS disk cache. Make authorization,
retry behavior, version binding and failure handling deterministic. Implement
no runtime licence, no companion entitlement code and no Binder change: v3 stays.

## Decisions

1. AIR issues a cryptographically random opaque token, not a JWT, using
   `secrets.token_urlsafe(32)` (256 bits). Store only its hash as a Redis key.
   Lifetime is exactly 3,600 seconds, never sliding.
2. Both public endpoints use the Samosa session JWT dependency in
   **auth-manager**, not gateway API-key authentication. The serve endpoint
   additionally requires the download token bound to that session's user id.
3. Eligible tiers default to `pro,influencer`, configurable by
   `SHELL_ALLOWED_TIERS`. Re-read account/tier at issue and each serve request.
   Never trust a tier in the client, a JWT claim or the token record.
4. A token permits repeated GETs for retries until expiry. It pins release id,
   asset id, version, digest and size. Superseding latest does not revoke it.
   HEAD/other methods are 405. Range/If-Range are 416; restart at byte zero.
5. AIR sends bytes, never a redirect or a GitHub URL. Cache fills finish and
   verify before response headers. Cached bytes may survive GitHub outages.
6. No runtime licence. Download gating cannot prevent a recipient sharing an
   APK or rebuilding both apps. This is accepted. The companion continues its
   signature permission and per-call package/certificate checks unchanged.
7. This plan chooses conservative defaults for retry limits/cache capacity;
   these are implementation choices, not claims about current production.
8. Existing runtime gating conflicts with the new decision; OQ3 is a migration
   question, not permission to redesign the accepted distribution architecture.

## Current state (with file:line citations)

| Evidence | What it establishes |
|---|---|
| `AGENTS.md:20` onward | Signature permission, caller checks, no shared UID/storage permission/new entry points, targetSdk 28 are hard constraints. |
| `docs/plan.md:162`, `:171`, `:180`, `:195` | Earlier design put tier/offline gating in Gotcha and private APK distribution in the backend; no companion licence. Runtime policy predates this decision. |
| `app/build.gradle.kts:36`, `:37`, `:38`, `:39` | targetSdk 28, versionCode 4, versionName 0.1.2, arm64 only. |
| `app/src/main/java/com/gotcha/shell/ShellService.kt:246` | Actual interface version is 3; the historical v1 heading in plan.md is not authority to change it. |
| `.github/workflows/release.yml:37`, `:149`, `:177`, `:205`, `:226` | Release verifies signing/package/version, publishes `Gotcha-Shell.apk` and its SHA-256 file on version tags; manual dispatch only retains a short-lived artifact. |
| `AIR/server/api/router.py:12`, `AIR/server/api/v1/router.py:11`, `AIR/server/api/v1/me.py:29` | Gateway route is `/v1/me`, not `/me`; its dependency is `user_api_key_auth`. |
| `AIR/server/core/auth.py:574` and `:576` | Gateway bearer must start `sk-air-`; a session JWT is rejected. Its user record is not the hub's tier authority. |
| `AIR/server/core/rate_limiter.py` (`_incr_with_ttl`, `check_rpm`) | Atomic counters exist; despite stale fail-open prose, production Redis failure in `check_rpm` raises 503. Do not reuse gateway billing RPM for shell downloads. |
| `AIR/air-auth-manager/dependencies.py:51`, `:110`, `:114`, `:116`, `:118` | Session JWT verification, revocation, DB user load, erased/banned/disabled handling. |
| `AIR/air-auth-manager/models.py:84`; `routes/user_routes.py:59`, `:127` | Hub user has string `tier`; `/me` resolves it into `user.tier.id` and uses `get_current_user`. |
| `AIR/air-auth-manager/main.py:519`, `:530`, `:536` | `/me` and named Gotcha routes precede the generic proxy. New shell routes belong here before that proxy. |
| `AIR/air-auth-manager/routes/proxy_routes.py:563`, `:577`, `:645` | Hub generic `/v1/*` handler authenticates session then replaces bearer with the user's decrypted API key for the gateway. Direction is hub → gateway. |
| `AIR/compose.vps.yml:61`, `:99`, `:110`, `:212` | Both host ports are tailnet-bound; cloudflared shares `air_net`. Auth-manager can reach air-proxy internally. Compose uses remotely managed tunnel credentials, not a checked-in ingress rule. |
| `AIR/compose.vps.yml:79`, `:113`, `:121`, `:149`, `:187`, `:207` | Shared parent disk mount; separate gateway/auth Postgres and Redis services, bounded Redis with noeviction. Use auth Redis via existing connection. |
| `AIR/VPS_MIGRATION_PLAN.md:222` through `:225` | Documented public ingress is auth-manager:11734; gateway:11732 is internal. This contradicts the supplied topology assertion. |
| `Gotcha/app/src/main/java/com/gotcha/auth/SamosaAuthApi.kt:129`, `:143`, `:155` | `/me` uses bearer session at BuildConfig origin; debug BASIC logging includes URLs. It must not log token paths. |
| `Gotcha/app/src/main/java/com/gotcha/tools/ShellEntitlement.kt:58`, `:59`, `:164`, `:170` | Pro/influencer, 72h runtime grace and session-authenticated `/me` exist already. |
| `Gotcha/app/build.gradle.kts:48` | `SAMOSA_API_URL` is build-configurable, default `https://api.samosa-ai.example`; source cannot prove a release's configured origin. |

**Defects A and B resolved as far as source permits:** public `/me` is intended
to reach auth-manager directly through cloudflared. No session path from
air-proxy to auth-manager was found in `server/main.py` or the gateway routers.
It is incorrect to assert such a bridge exists. The new endpoints explicitly
use the hub's session dependency. The live ingress remains **OQ1**, a blocking
verification, because Compose does not contain the remote tunnel rules.
If live traffic actually goes only to air-proxy, implementation must stop at
Task 1: neither installing a JWT endpoint there nor opening a host port is an
acceptable inferred fix.

## Target architecture

```text
Gotcha session + GET /v1/gotcha/shell/release
  -> existing public /me ingress (verify OQ1)
  -> air-auth-manager shell_routes (before generic /v1 proxy)
  -> get_current_user + current DB tier + issue limiter
  -> GitHub metadata/checksum (Redis metadata TTL 600)
  -> opaque token record (auth Redis TTL 3600)

Gotcha same session + GET returned download_path
  -> same hub -> validate user/token + current tier + serve limiter
  -> verified disk hit OR bounded GitHub fill + digest/size check + atomic rename
  -> stream local bytes to Gotcha -> local verification -> Android confirmation
```

Exact request/response/error shapes are in the backend spec; they are normative.
No request body or query parameter is accepted for version, user id, tier, URL
or asset id. Unknown query parameters are ignored, never used as authority.
No public absolute URL is constructed from an untrusted Host/Forwarded header.

| Resource | Exact name / schema |
|---|---|
| Token | `shell:download:v1:<lowercase SHA-256 of ASCII token>`; JSON `{user_id: string, version: string, release_id: int, asset_id: int, sha256: 64-hex string, size_bytes: int, issued_at: int}`; TTL 3600 |
| Metadata | `shell:release:v1:latest`; JSON `{version, release_id, asset_id, sha256, size_bytes}`; TTL 600 |
| Issue limiter | `shell:rate:v1:issue:<hub-user-uuid>`; integer, first increment sets TTL 3600 |
| Serve limiter | `shell:rate:v1:serve:<hub-user-uuid>`; integer, first increment sets TTL 3600 |
| Disk files | `${SHELL_CACHE_DIR}/<sha256>.apk`, `.<sha256>.<random>.part`, `<sha256>.lock`, `.cache.lock` |
| Host directory | `/srv/samosa/data/air-gotcha/app-var/shell-apks` via existing parent mount |

Settings and defaults: `GOTCHA_SHELL_GITHUB_TOKEN` unset; `SHELL_DOWNLOAD_ENABLED=false`;
`SHELL_ALLOWED_TIERS=pro,influencer`; `SHELL_CACHE_DIR=/var/lib/air-gotcha/shell-apks`;
`SHELL_CACHE_MAX_BYTES=2147483648`; `SHELL_MAX_APK_BYTES=268435456`;
`SHELL_ISSUE_LIMIT_PER_HOUR=6`; `SHELL_SERVE_LIMIT_PER_HOUR=20`.
Use existing `AUTH_MANAGER_REDIS_URL`. Parse tier list with trim/lowercase;
empty explicit list means deny all. Reject invalid booleans/negative limits at
startup. TTLs 3600/600, lock wait 60s and chunk size 64 KiB are constants.
GitHub connect timeout 10s, per-read timeout 30s, whole fill deadline 300s.

## Task list (numbered)

Each task is a future implementation task, one dependency-ordered outcome.
Run commands from the named repository in an isolated approved development
checkout; tests must use fake upstreams/temp directories, never production data.
No task authorizes deployment, messaging, secret-file edits or a live restart.

### 1. Establish the public session route

**Change:** record verified ingress evidence beside OQ1 in this document before
changing any backend route. Read `AIR/air-auth-manager/main.py`,
`AIR/server/main.py`, and the Cloudflare dashboard's sanitized ingress rule
for `api.samosa-ai.com` (hostname, path expression and service only).
**Why:** prevents implementing a working private endpoint unreachable by Gotcha.
**Acceptance:** identify the service reached by `/me` and both shell paths;
prove `/me` is hub session auth. If conflicting, leave OQ1 open and block rollout
and routing-dependent implementation; do not invent an adapter.
**Verify:** from AIR, `rg -n 'include_router|user_routes|proxy_routes' air-auth-manager/main.py server/main.py`;
`curl --silent --output /dev/null --write-out '%{http_code}\n' https://api.samosa-ai.com/me`
(no credentials; status alone is not proof of origin). Operator reads Cloudflare
Zero Trust → Networks → Tunnels → deployed tunnel → Public Hostnames and supplies
only the matching routing fields. No token export or secrets inspection.
**DO NOT:** equate a tailnet host bind with container inaccessibility; treat
`/v1/me` as `/me`; add JWT handling to `server/core/auth.py`; reroute production.

### 2. Define typed shell settings and payloads

**Change:** `AIR/air-auth-manager/settings.py` gets the exact settings above;
new `AIR/air-auth-manager/shell_download.py` defines immutable `ReleasePin`
(`version: str, release_id: int, asset_id: int, sha256: str, size_bytes: int`)
and `DownloadGrant` (pin plus `user_id: str, issued_at: int`). New
`AIR/air-auth-manager/schemas/shell.py` is NOT required: keep response models
`ShellReleaseResponse` in the new route module to avoid assuming a schemas package.
**Why:** one schema prevents silently switching assets on retries.
**Acceptance:** reject unsafe paths/digests, nonpositive ids/sizes, APKs > cap;
default deny when disabled/missing GitHub credential, even warm cache.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_config.py -q` from AIR.
**DO NOT:** add secrets to sample files; infer versionCode from semver; turn an
empty configured tier list back into defaults; add permissions or Binder fields.

### 3. Implement grant storage and limits

**Change:** `AIR/air-auth-manager/shell_download.py` adds
`async def mint_download_token(user_id: str, pin: ReleasePin) -> str`,
`async def validate_download_token(token: str, user_id: str) -> DownloadGrant`,
`async def enforce_shell_limit(kind: str, user_id: str) -> None` using
`rate_limit.redis_client`. Use the key schemas above, collision retry (3 tries),
strict JSON parsing and Lua atomic counters with first-write expiry.
**Why:** one-hour server-owned capabilities and bounded retries across workers.
**Acceptance:** reuse allowed without TTL extension; unknown/expired/malformed/
wrong-user all 404; Redis unavailable/full/malformed record 503 (malformed token
syntax still 404); counters 7/21 yield 429 with actual remaining TTL Retry-After.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_tokens.py -q`.
**DO NOT:** use JWT/HMAC URL tokens, GETDEL, plaintext-token Redis keys, a
process-local limiter, client ids, gateway Redis or fail-open Redis behavior.

### 4. Implement private origin metadata resolution

**Change:** new `AIR/air-auth-manager/shell_origin.py` provides
`async def latest_release() -> ReleasePin` and
`def open_asset(asset_id: int) -> ContextManager[httpx.Response]` for cache
workers. Use fixed repository API URLs, read-only env credential and validated
metadata cache. Check exactly one APK and one checksum asset, release tag
`v` + numeric `major.minor.patch`, non-draft/non-prerelease; checksum body <=4 KiB.
**Why:** GitHub remains authoritative; returned identity matches CI artifacts.
**Acceptance:** metadata expires at 600s; no stale extension; direct asset 200
and internal HTTPS redirects both work; malformed metadata/upstream failure 503.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_origin.py -q`.
**DO NOT:** return Location to Gotcha; reject a valid direct GitHub 200;
forward Authorization cross-host; trust client asset ids; fetch browser URLs;
log upstream response bodies/URLs/exceptions. Redirect allowlist is exact
`api.github.com`, `release-assets.githubusercontent.com`,
`objects.githubusercontent.com`; reject userinfo, ports other than 443 and
HTTP. If GitHub needs another host, validate it explicitly before adding it.

### 5. Implement the verified disk cache

**Change:** new `AIR/air-auth-manager/shell_cache.py` provides
`def acquire_verified_file(pin: ReleasePin) -> BinaryIO` (blocking, run in a
worker), plus `def prune_cache(required_bytes: int) -> None` under `.cache.lock`.
Use Linux `fcntl.flock` per digest; full-cache quota reservation/eviction is
serialized by `.cache.lock`, held during fill in the initial implementation
(simpler global serialization is acceptable at this scale). Lock deadline 60s.
**Why:** cross-process correctness without a Redis lease expiring mid-download.
**Acceptance:** one fill per digest, unique partials, bounded streaming, verified
size/hash before rename, fsync file/directory, no symlink following, 503 on ENOSPC.
Rehash each hit before opening for response; use a held read fd so eviction
cannot break an active response. Count unlinked active files/reservations toward
quota until fd close; do not evict active files. Touch LRU only after verification.
Startup cleanup removes stale partials only while holding the global lock;
never unlink lockfiles while workers may use them. Bound inode/disk use and
retain only lockfiles for active/cached digests via coordinated maintenance.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_cache.py -q`.
**DO NOT:** buffer whole APK in RAM; stream unverified origin bytes; use version
as a filename; cache signed URLs; rename across filesystems; prune active writers.

### 6. Install safe logging for the new paths

**Change:** `AIR/air-auth-manager/logging_config.py` and the hub's logging setup
in `main.py` must redact the download path to `/v1/gotcha/shell/download/[redacted]`
before formatting access logs, traces or errors. Disable shell response-body
capture. Configure the future ingress/CDN rule to omit raw path/body for these
routes and bypass edge caching; record that rule in rollout evidence.
**Why:** path tokens leak through ordinary access logs even without application logs.
**Acceptance:** sentinel tokens, GitHub credentials and signed URLs absent from
captured Uvicorn/HTTPX/app logs, error traces and intended ingress logging output.
Log event, user id, version, status only; no HTTP client debug wire logging.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_logging.py -q`.
**DO NOT:** log exception repr with upstream URLs; assume Authorization redaction
covers paths; enable token responses before ingress log controls are verified.

### 7. Register the two session-authenticated endpoints

**Change:** new `AIR/air-auth-manager/routes/shell_routes.py` defines
`async def issue_shell_release(request: Request, user: User = Depends(shell_session_user)) -> ShellReleaseResponse`
and `async def serve_shell_apk(token: str, request: Request, user: User = Depends(shell_session_user)) -> StreamingResponse`.
`async def shell_session_user(request: Request) -> User` normalizes missing bearer
to 401 and delegates all verification to `get_current_user`. Add
`async def fresh_shell_user(user_id: str) -> User` to load current DB state,
check erased/banned/disabled, then test `User.tier` at the authorization point.
Register shell router in `AIR/air-auth-manager/main.py` before generic proxy.
**Why:** reuses `/me` identity, avoids catch-all forwarding into billable LLM paths.
**Acceptance:** exact spec statuses/headers; named GETs and explicit method guards
precede proxy for both paths, including HEAD/OPTIONS/POST/PUT/PATCH/DELETE.
Disable gate follows auth and precedes all cache reads; token user binding
precedes serve tier check. After a slow fill revalidate token existence and
fresh account/tier before sending headers. Session remains validated at request
start; no mid-stream revocation promised. DB errors 503, never reuse cached tier.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_routes.py -q`.
**DO NOT:** register under the gateway router, decode JWT separately, use a
capability without the session, add CORS wildcard, change existing `/me` behavior.

### 8. Implement the Gotcha download client

**Change:** add `Gotcha/app/src/main/java/com/gotcha/auth/ShellDownloadApi.kt`
and `Gotcha/app/src/main/java/com/gotcha/tools/ShellApkDownloader.kt`.
Use the code skeleton below, same configured Samosa base origin and stored
session path as `SamosaAuthApi`; reuse existing refresh support if available,
otherwise surface sign-in on 401 (never retry forever). Dedicated HTTP client
has no URL/body logging, redirects off, no cookie jar, bounded timeouts.
**Why:** default debug BASIC logging exposes token-bearing paths.
**Acceptance:** validate all five response fields, exact same-origin path,
size/hash/package/version/signing identity before installation; cancellation
closes streams and removes private partial file. No Range; 404 may reissue once;
401 may refresh once; 403/429/503 show resource-backed messages without loops.
**Verify:** from Gotcha, `./gradlew testDebugUnitTest --tests '*ShellApkDownloaderTest*'`.
**DO NOT:** external browser/DownloadManager; trust server certificate hashes;
store tokens in preferences; accept redirects; skip verification for debug builds.

### 9. Connect the verified file to Gotcha's install flow

**Change:** add the companion APK install/update action to
`Gotcha/app/src/main/java/com/gotcha/ui/LinuxShellScreen.kt`, function
`LinuxShellScreen(onBack: () -> Unit, onOpenTermuxSetup: () -> Unit)` (line 61).
Its existing `manager.install` action installs the rootfs, NOT the APK; keep
those actions distinct. Add `ShellApkInstaller` in
`Gotcha/app/src/main/java/com/gotcha/tools/ShellApkInstaller.kt` with
`fun launch(context: Context, verifiedApk: File): Boolean`, following the
permission and content-URI installer pattern in
`Gotcha/app/src/main/java/com/gotcha/updater/AppUpdateManager.kt:224`.
Use private `context.cacheDir/updates/shell/` already covered by
`Gotcha/app/src/main/res/xml/file_paths.xml`'s `updates/` path. Add messages to
`Gotcha/app/src/main/res/values/strings.xml`. Keep verification in the downloader;
only its successful result can reach `launch`.
**Why:** Android must ask the user to install a verified companion.
**Acceptance:** install receives only a verified `com.gotcha.shell` file, no
silent install, error stays in settings; Reset/Uninstall unaffected. Gotcha already declares `REQUEST_INSTALL_PACKAGES` at
`app/src/main/AndroidManifest.xml:79` and a non-exported FileProvider at `:198`;
reuse these without widening paths or adding companion permissions.
OQ3 blocks changes to runtime entitlement call sites, not downloader unit work.
**Verify:** `rg -n 'ShellEntitlement|ACTION_INSTALL_PACKAGE|REQUEST_INSTALL_PACKAGES|FileProvider' app/src/main`;
`./gradlew testDebugUnitTest detekt lintDebug` from Gotcha. Verify installation,
cancellation and update on a real arm64 phone; record actual results.
**DO NOT:** confuse rootfs install with APK install; change `ShellService`, AIDL v3,
companion permissions/exports/targetSdk; remove existing client runtime gate
silently or expand the 72-hour policy as a new licensing system.

### 10. Package deployment configuration and run integration checks

**Change:** extend `AIR/compose.vps.yml` only if required to expose new non-secret
settings; the parent data mount already covers the cache. Document env names
in AIR's operator docs; inject the GitHub token through existing env-file
provisioning outside this implementation. Prepare staged ingress/log policy and
cache ownership UID 10000. No production restart is part of this task.
**Why:** disabled-by-default service needs explicit, reviewable enablement.
**Acceptance:** isolated staging passes the entire Tests matrix; deployed ingress
reuses verified `/me` path, cache has quota/free space and owner write access;
all old gateway `/v1/me` and hub `/me` tests still pass. No production secrets
in rendered Compose output or git diff.
**Verify:** from AIR, `python -m pytest air-auth-manager/tests/test_shell_*.py air-auth-manager/tests/test_me_credits.py -q`;
`git diff --check`. Render Compose only with fixture env files created inside the
approved checkout, not VPS private files: `GATEWAY_ENV_FILE=tests/fixtures/shell/gateway.env AUTH_ENV_FILE=tests/fixtures/shell/auth.env CLOUDFLARE_ENV_FILE=tests/fixtures/shell/cloudflare.env docker compose -f docker-compose.yml -f compose.vps.yml config --quiet`.
Create those fixtures with fake required values only in the future test task.
**DO NOT:** inspect live container environments, edit `/srv` or systemd, expose
new ports, deploy, push, or claim a phone test ran when it did not.

## Code skeletons

These are interface-level starting points. Implement the explicit helper
contracts and tests above; do not paste undefined helpers and call it complete.
Imports/types use the future modules named in the tasks.

### Grant mint and validation (`shell_download.py`)

```python
import hashlib
import json
import re
import secrets
import time
from dataclasses import asdict
from fastapi import HTTPException
from rate_limit import redis_client

TOKEN_RE = re.compile(r"[A-Za-z0-9_-]{43}\Z")

def shell_error(status: int, code: str) -> HTTPException:
    return HTTPException(status, detail={"code": code, "message": code})

def token_key(token: str) -> str:
    return "shell:download:v1:" + hashlib.sha256(token.encode("ascii")).hexdigest()

async def mint_download_token(user_id: str, pin: ReleasePin) -> str:
    payload = json.dumps({**asdict(pin), "user_id": user_id,
                          "issued_at": int(time.time())})
    try:
        for _ in range(3):
            token = secrets.token_urlsafe(32)
            if await redis_client.set(token_key(token), payload, ex=3600, nx=True):
                return token
    except Exception:
        # No raw exception logging; it may contain a credential or URL.
        raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE") from None
    raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE")

async def validate_download_token(token: str, user_id: str) -> DownloadGrant:
    invalid = shell_error(404, "SHELL_DOWNLOAD_INVALID")
    if not TOKEN_RE.fullmatch(token):
        raise invalid
    try:
        raw = await redis_client.get(token_key(token))
    except Exception:
        raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE") from None
    if raw is None:
        raise invalid
    try:
        grant = DownloadGrant.from_json(raw)  # strict types/fields, pin validation
    except (ValueError, TypeError, KeyError):
        raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE") from None
    if grant.user_id != user_id:
        raise invalid
    return grant  # GET only; do not EXPIRE, GETDEL, or replace metadata
```

Counter Lua returns count and TTL atomically; corrupt counters fail 503 rather
than self-resetting into unlimited traffic:

```lua
local n = redis.call('INCR', KEYS[1])
if n == 1 then redis.call('EXPIRE', KEYS[1], 3600) end
local ttl = redis.call('TTL', KEYS[1])
if ttl < 0 then return redis.error_reply('invalid counter ttl') end
return {n, ttl}
```

### Origin redirect boundary (`shell_origin.py`)

```python
from contextlib import contextmanager
from urllib.parse import urljoin, urlsplit
import httpx

@contextmanager
def open_asset(asset_id: int):
    if type(asset_id) is not int or asset_id <= 0:
        raise ValueError("invalid asset id")
    url = f"https://api.github.com/repos/samosa-ai-com/Gotcha-Shell/releases/assets/{asset_id}"
    headers = {"Authorization": f"Bearer {settings.GOTCHA_SHELL_GITHUB_TOKEN}",
               "Accept": "application/octet-stream", "Accept-Encoding": "identity"}
    with httpx.Client(follow_redirects=False, timeout=httpx.Timeout(30, connect=10)) as client:
        for hop in range(4):
            with client.stream("GET", url, headers=headers) as response:
                if response.status_code == 200:
                    yield response
                    return
                if response.status_code not in (301, 302, 303, 307, 308) or hop == 3:
                    raise OriginUnavailable()  # constant message, no URL/body
                target = urljoin(url, response.headers.get("Location", ""))
                p = urlsplit(target)
                if (p.scheme != "https" or p.username or p.password
                        or p.port not in (None, 443)
                        or p.hostname not in {"api.github.com",
                            "release-assets.githubusercontent.com",
                            "objects.githubusercontent.com"}):
                    raise OriginUnavailable()
                url = target
                # Never carry the repository credential across any redirect.
                headers = {"Accept": "application/octet-stream", "Accept-Encoding": "identity"}
```

Apply the same boundary to checksum downloads with a 4 KiB limit. Metadata
JSON calls use the fixed API host and never accept arbitrary upstream URLs.
HTTPX logging must remain disabled; catch transport exceptions at the route
boundary and translate to the constant 503 without exception text.

### Cache fill core (`shell_cache.py`)

```python
import hashlib
import os
import tempfile
import time
from pathlib import Path

def fill_locked(pin: ReleasePin, cache_dir: Path) -> Path:
    # Caller holds per-digest AND global quota lock, in that order, with
    # nonblocking flock retry/deadline. All callers use this lock order.
    # Caller has pruned/reserved pin.size_bytes, including active file leases.
    final = cache_dir / f"{pin.sha256}.apk"
    fd, temp_name = tempfile.mkstemp(prefix=f".{pin.sha256}.", suffix=".part", dir=cache_dir)
    temp = Path(temp_name)
    try:
        h, count = hashlib.sha256(), 0
        deadline = time.monotonic() + 300
        with os.fdopen(fd, "wb") as output, open_asset(pin.asset_id) as response:
            for chunk in response.iter_bytes(64 * 1024):
                if time.monotonic() > deadline:
                    raise CacheUnavailable()
                count += len(chunk)
                if count > pin.size_bytes:
                    raise CacheUnavailable()
                h.update(chunk)
                output.write(chunk)
            if count != pin.size_bytes or h.hexdigest() != pin.sha256:
                raise CacheUnavailable()
            output.flush()
            os.fsync(output.fileno())
        os.replace(temp, final)
        directory_fd = os.open(cache_dir, os.O_DIRECTORY)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
        return final
    finally:
        temp.unlink(missing_ok=True)
```

`acquire_verified_file` checks hits under lock, rejects symlinks using
`os.open(..., O_NOFOLLOW)`, hashes through the same opened fd, rewinds it and
returns that fd wrapped with a close callback releasing its active-file lease.
Use shared flock on an active file for stream lifetime; pruning takes an
exclusive nonblocking flock and skips busy files. Never unlink an active file.
A crash closes locks/fds; abandoned partials are cleaned under global lock.
If prune cannot free enough space, 503. Keep disk safety reserve at least one
maximum APK in addition to the configured cache bound. No SQLite/new DB needed.

### Route auth and bounded streaming (`routes/shell_routes.py`)

```python
from fastapi import Depends, Request
from fastapi.security import HTTPAuthorizationCredentials
from fastapi.responses import StreamingResponse
from starlette.concurrency import run_in_threadpool

async def shell_session_user(request: Request) -> User:
    scheme, _, value = request.headers.get("Authorization", "").partition(" ")
    if scheme.lower() != "bearer" or not value.strip():
        raise HTTPException(401, detail="Not authenticated")
    return await get_current_user(request, HTTPAuthorizationCredentials(
        scheme="Bearer", credentials=value.strip()))

@router.get("/v1/gotcha/shell/release", response_model=ShellReleaseResponse)
async def issue_shell_release(request: Request, user: User = Depends(shell_session_user)):
    require_enabled()  # bool AND nonblank env token, even if cache warm
    user = await fresh_shell_user(str(user.id))
    require_allowed_tier(user.tier)
    await enforce_shell_limit("issue", str(user.id))
    pin = await latest_release()
    token = await mint_download_token(str(user.id), pin)
    # Set private/no-store and no-referrer on the response via route wrapper.
    return ShellReleaseResponse(version=pin.version, sha256=pin.sha256,
        size_bytes=pin.size_bytes,
        download_path=f"/v1/gotcha/shell/download/{token}", expires_in_seconds=3600)

@router.get("/v1/gotcha/shell/download/{token}")
async def serve_shell_apk(token: str, request: Request,
                          user: User = Depends(shell_session_user)):
    require_enabled()
    grant = await validate_download_token(token, str(user.id))
    user = await fresh_shell_user(str(user.id))
    require_allowed_tier(user.tier)
    await enforce_shell_limit("serve", str(user.id))
    if "range" in request.headers or "if-range" in request.headers:
        raise shell_error(416, "SHELL_RANGE_UNSUPPORTED")
    file = await run_in_threadpool(acquire_verified_file, grant.pin)
    try:
        await validate_download_token(token, str(user.id))
        current = await fresh_shell_user(str(user.id))
        require_allowed_tier(current.tier)
    except BaseException:
        file.close()
        raise
    async def chunks():
        try:
            while True:
                chunk = await run_in_threadpool(file.read, 64 * 1024)
                if not chunk:
                    break
                yield chunk
        finally:
            file.close()  # release active-file lease on completion/cancellation
    return StreamingResponse(chunks(), media_type="application/vnd.android.package-archive",
        headers={"Content-Length": str(grant.size_bytes),
                 "Content-Disposition": 'attachment; filename="Gotcha-Shell.apk"',
                 "Cache-Control": "private, no-store", "Referrer-Policy": "no-referrer",
                 "X-Content-Type-Options": "nosniff", "Accept-Ranges": "none"})
```

Production adaptation must close acquired fds even if cancellation occurs
between thread completion and generator start; use a response-owned cleanup
object with idempotent close in ASGI `finally` (not only generator finalization).
Map origin/cache/DB/Redis exceptions before streaming to the defined 503.
Guard both exact paths against non-GET with early middleware or explicit
all-method routes so the generic `/v1/*` proxy cannot catch POST or HEAD.
Also handle `/download/` without a token as 404, never proxy it upstream.
Attach no-store/no-referrer to errors too; do not put raw token in validation errors.

### Gotcha API and copy loop

```kotlin
@Serializable
data class ShellRelease(
    val version: String,
    val sha256: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    @SerialName("download_path") val downloadPath: String,
    @SerialName("expires_in_seconds") val expiresInSeconds: Int
)
interface ShellDownloadApi {
    @GET("v1/gotcha/shell/release")
    suspend fun release(@Header("Authorization") bearer: String): ShellRelease

    @Streaming
    @GET
    suspend fun apk(@Url url: String, @Header("Authorization") bearer: String): Response<ResponseBody>
}
// Build a dedicated Retrofit client at SamosaAuthApi.AUTH_BASE_URL with the
// existing JSON converter, but NO logging interceptor; both redirect flags false.
// These imports come from retrofit2/http, okhttp3 and kotlinx.serialization.

suspend fun download(session: String, destination: File): File = withContext(Dispatchers.IO) {
    val bearer = "Bearer $session"
    val release = api.release(bearer)
    require(release.sha256.matches(Regex("[0-9a-f]{64}")))
    require(release.version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
    require(release.sizeBytes in 1..268435456L && release.expiresInSeconds == 3600)
    require(release.downloadPath.matches(Regex("/v1/gotcha/shell/download/[A-Za-z0-9_-]{43}")))
    val base = SamosaAuthApi.AUTH_BASE_URL.toHttpUrl()
    val url = requireNotNull(base.resolve(release.downloadPath))
    require(url.isHttps && url.host == base.host && url.port == base.port)
    val part = File.createTempFile("shell-", ".part", destination.parentFile)
    try {
        val response = api.apk(url.toString(), bearer)
        if (response.code() != 200) {
            response.errorBody()?.close()
            throw ShellHttpFailure(response.code()) // status only, no URL
        }
        val body = requireNotNull(response.body())
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        body.use {
            require(it.contentLength() == release.sizeBytes)
            it.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n
                        require(count <= release.sizeBytes)
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                }
            }
        }
        require(count == release.sizeBytes)
        require(digest.digest().joinToString("") { "%02x".format(it) } == release.sha256)
        verifyApkIdentity(part, release.version) // package + signer + versionCode, below
        check(part.renameTo(destination))
        destination
    } finally {
        part.delete()
    }
}
```

`verifyApkIdentity(file: File, expectedVersion: String): Unit` uses Android
PackageManager archive signing info on supported Android versions; reject null,
wrong package, mismatched versionName, wrong release signer and versionCode below
installed companion. Use existing trusted signing comparison/pin helper, not an
unverified archive certificate alone. Support only the existing approved signing
rotation policy; do not broaden trust to any historical/random signer. Serialize
installs per destination. The skeleton assumes destination in private app cache;
installer handoff uses a content URI with temporary grant, never a file URI.
Use a cancellable network call adapter and finite read timeout so cancellation
cannot hang indefinitely in `input.read`. Translate exceptions to constant UI
errors; do not log network exceptions containing token URLs.

## Tests

Create the files named in Tasks 2–8. Test names below are required behaviors;
parameterize variants without reducing coverage. All upstreams and clocks are
controlled; use an isolated Redis instance/fake compatible with Lua semantics.

| File / test name | Expected result |
|---|---|
| `test_shell_config.py::test_disabled_or_missing_token_warm_cache` | 503 on both endpoints for authenticated users; no cache access |
| `test_shell_config.py::test_allowed_tiers_override` | pro/influencer 200; free/premium 403 default; premium 200 when configured; empty list 403 |
| `test_shell_tokens.py::test_token_entropy_and_ttl` | 43 URL-safe chars; Redis hash key, TTL 3600 at insertion, not JWT |
| `test_shell_tokens.py::test_expired_malformed_missing_wrong_user` | 404, same body; no token in errors |
| `test_shell_tokens.py::test_reuse_does_not_extend_ttl` | two 200 transfers; remaining TTL decreases |
| `test_shell_tokens.py::test_collision_retry` | NX collision does not replace another user's grant; bounded failure 503 |
| `test_shell_tokens.py::test_redis_failure_and_corrupt_record` | 503; no fail-open |
| `test_shell_tokens.py::test_issue_and_serve_limits` | issue 7 and serve 21 are 429; Retry-After positive; counter expires |
| `test_shell_origin.py::test_release_assets_and_checksum` | valid metadata 200; missing/duplicate assets, malformed tag/checksum/size 503 |
| `test_shell_origin.py::test_direct_200_and_internal_redirect` | both lead to AIR 200 bytes; no Location/credentials exposed |
| `test_shell_origin.py::test_redirect_boundary` | HTTP/unapproved host/credentials/redirect loop 503; no Authorization after redirect |
| `test_shell_origin.py::test_metadata_ttl` | 600s expiry; expired metadata + GitHub down 503 |
| `test_shell_cache.py::test_concurrent_fill` | concurrent processes fetch once, identical 200 bytes; lock timeout 503 |
| `test_shell_cache.py::test_disk_full_quota_and_partial_origin` | 503 before headers; no partial final file; cleanup; busy leases not evicted |
| `test_shell_cache.py::test_corrupt_cache_and_bad_origin_digest` | no corrupt bytes served; refill succeeds or 503 |
| `test_shell_cache.py::test_warm_cache_github_down` | valid grant + verified hit 200; miss 503 |
| `test_shell_cache.py::test_restart_cleanup_and_lock_order` | stale parts cleaned safely; no concurrent writer deletion/deadlock |
| `test_shell_routes.py::test_session_auth_and_account_states` | missing/expired/revoked/API-key 401; erased 401; banned/disabled existing 403 |
| `test_shell_routes.py::test_downgrade_after_issue_and_during_fill` | 403 before bytes in both cases |
| `test_shell_routes.py::test_superseded_version_stays_pinned` | old token serves old digest/version, 200; deleted origin + miss 503, never latest |
| `test_shell_routes.py::test_methods_cannot_reach_proxy` | HEAD/POST/PUT/PATCH/DELETE/OPTIONS 405; no upstream proxy calls |
| `test_shell_routes.py::test_range_and_if_range` | 416; never 206 |
| `test_shell_routes.py::test_stream_disconnect_and_expiry` | disconnect closes fd/lease; retry 200 within TTL, 404 after; in-flight expiry allowed to finish |
| `test_shell_routes.py::test_stream_headers_and_no_redirect` | 200 with exact length/type/no-store; no Location; failures no-store too |
| `test_shell_logging.py::test_sensitive_values_never_logged` | zero sentinel matches in captured app/access/client/error logs |
| `ShellApkDownloaderTest` / `wrongSize`, `wrongDigest`, `wrongSigner`, `wrongPackage`, `wrongVersion`, `downgrade` | rejected file; installer never invoked |
| `ShellApkDownloaderTest` / `foreignOrigin`, `redirect`, `partialTransfer`, `cancel`, `diskFull` | rejected/cleaned; no URL logging; no installer |
| `ShellApkDownloaderTest` / `retryExpired`, `authRefreshBounded`, `tierDenied`, `rateLimited` | one bounded reissue/refresh where applicable; 403/429 no automatic loop |

Phone tests: install, update, denied install permission, user cancellation,
interrupted network, storage exhaustion, SHA/signature rejection and companion
binding. PRoot can only be exercised on a real arm64 phone; no phone checks were
run for this documentation change. Backend and Android tests above do not exist
yet and were not run as part of planning.

## Rollout

1. Resolve OQ1/OQ2 and log-redaction evidence before enabling issuance. Verify
   the new routes are served by the same hub as `/me`, not forwarded by catch-all.
2. Implement/test on isolated fixtures with `SHELL_DOWNLOAD_ENABLED=false`.
   No live service changes are authorized by this planning task.
3. Future operator provisions repo-scoped read-only token via the existing
   env mechanism; no values in docs, source, tickets or command output.
4. Future operator verifies writable cache directory, quota, existing mount,
   internal auth Redis and nonpublic DBs. No new public port is needed.
5. Stage with fake accounts/releases, then a signed private release; perform
   cold/warm download, retry, downgrade and disable tests. User-facing links
   and network traffic must remain on the configured AIR origin.
6. Resolve OQ3 before advertising download-only runtime behavior. Enable via
   normal approved deployment process, monitor status-only counters, disk usage,
   cache hit rate and upstream failures. Do not collect token-path labels.
7. Only then ship the Gotcha install action. Keep existing manual installation
   available until rollout verification completes; no silent downgrade fallback.

## Rollback

Set `SHELL_DOWNLOAD_ENABLED=false` or unset/blank `GOTCHA_SHELL_GITHUB_TOKEN`
in the future deployment's approved configuration workflow. Settings are read
at process startup: changing an environment file alone does not change a running
process. A normal approved configuration rollout is required; this task neither
performs nor authorizes that restart. Both endpoints must 503 after authentication
even for existing tokens and cached APKs; a stream already begun may complete.

Verify in isolated integration tests with
`python -m pytest air-auth-manager/tests/test_shell_config.py -k disabled_or_missing_token -q`.
The test prewarms metadata/disk/grant, creates a new app with blank credential,
then requests issue and serve and asserts 503 without origin/cache reads.
Revert backend release if needed using normal operator process. Do not delete
Redis globally or remove installed companions/rootfs. Never add a runtime kill
switch. Tokens naturally expire within an hour; cached binaries can remain.

## Assumptions

| Assumption | Required verification |
|---|---|
| Hub is the public session entry point as repository docs describe. | Task 1 / OQ1; live ingress is unverified, rollout blocked. |
| Gotcha release origin is `https://api.samosa-ai.com`. | OQ2: inspect non-secret build config provenance or release binary constant; source default is placeholder. |
| AIR-owned means the AIR stack, including auth-manager, not specifically `server/` gateway. | Evidence table and chosen endpoint ownership; if stakeholder requires gateway process ownership, resolve OQ1 rather than silently changing auth. |
| Single VPS local filesystem, multiple processes at most; flock/atomic rename available. | `python -m pytest air-auth-manager/tests/test_shell_cache.py -q` exercises cross-process locking in staging; multi-host/shared NFS is out of scope. |
| CI artifacts are immutable for a release; recipients get proper source/licence notices. | Inspect `.github/workflows/release.yml` and `third_party/README.md`; future verify release asset names/digests/signature without publishing. Mutation causes integrity failure, never automatic substitution. |
| 256 MiB APK and 2 GiB cache suffice; 6 issue/20 serve requests per hour suffice. | Staging actual signed APK size and load test; raise explicit settings if measured requirement exceeds them. |
| Existing installer pattern can be reused; session refresh may not yet exist. | Task 9 cites AppUpdateManager and existing FileProvider; inspect refresh callers before editing. No refresh implementation is assumed present in the read SamosaAuthApi. |
| Live tier in hub DB reflects completed billing downgrade. | Integration fixture changes `User.tier` between issue/serve; operational billing reconciliation remains authoritative. |
| GitHub uses the listed asset hosts. | Fake redirect boundary tests plus future credential-safe release download in staging; a new host requires explicit allowlist review. |
| Ingress can omit sensitive token paths and disable edge caching. | Inspect sanitized Cloudflare logging/cache rules and sentinel staging capture before enablement; otherwise rollout remains blocked. |

## Open questions

- **OQ1 — What is the live ingress route?** The prompt says public traffic reaches
  air-proxy, whereas `AIR/VPS_MIGRATION_PLAN.md:222` says auth-manager. No
  reverse session bridge is evidenced. Exact next read: Cloudflare Zero Trust
  → Networks → Tunnels → the deployed tunnel → Public Hostnames, matching
  `api.samosa-ai.com` and `/me`, `/v1/gotcha/shell/release`,
  `/v1/gotcha/shell/download/*`; record hostname/path/service only. Run the
  credential-free curl in Task 1 and an operator-controlled session smoke that
  reports only status and `user.tier.id`, never the session or full profile.
  If the only origin really is :11732, ask the owner for the missing ingress/
  proxy configuration or approval of an explicit routing correction before
  implementing that correction. Do not fabricate forwarding that source lacks.
- **OQ2 — Which origin is compiled into the distributed Gotcha build?** Exact
  source read: `rg -n 'SAMOSA_API_URL' app/build.gradle.kts .github/workflows`
  from Gotcha (do not read `local.properties` or private env files). If CI uses
  a private setting, ask its owner to supply only the public origin. Validate
  a release build's resulting public constant without extracting other secrets.
- **OQ3 — How should the existing client runtime gate be migrated?** Download-only
  gating is accepted, but `ShellEntitlement.kt` still blocks runtime after a
  downgrade/offline window and `docs/plan.md` describes that behavior. Exact
  inventory: `rg -n 'ShellEntitlement|allowedUntil|OFFLINE_WINDOW_MILLIS' app/src/main app/src/test`
  from Gotcha. Ask whether a separate coordinated Gotcha change removes those
  runtime checks or this delivery covers downloads only with a documented legacy
  gate until migration. Do not claim download-only behavior is already true,
  add companion enforcement, or treat this question as reopening the decision.

## Out of scope

Production code in this change; live deployment/restart; secret access;
commits in sibling repositories; new runtime licensing; Binder/AIDL/version
changes; shared UID, new companion permissions/exports; targetSdk changes;
GitHub/CDN public mirrors; Range/resume, multi-VPS caches and release
administration; changes to signature/caller checks; changing licences.
