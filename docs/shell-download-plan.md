# Gotcha Shell download implementation plan

Planning revision: based on development merge `0688887` after `84d7b69`. No production implementation is included.
The companion repository owns this document and the
[backend contract](backend-download-spec.md). Paths prefixed `AIR/` mean
`/home/rishabh/github_projects/AIR-Gotcha/`; paths prefixed `Gotcha/` mean
`/home/rishabh/github_projects/Gotcha/`. Other paths are in Gotcha-Shell.
Future implementation commands below are instructions, not checks already run.
Do not run deployment commands or access private secrets to implement this plan.

## Revisions since 83c087e

**Owner decisions, 2026-11-21** — three questions this plan carried are now
settled and are no longer blockers:

- **OQ1 resolved:** `api.samosa-ai.com` is served by auth-manager. The session
  and tier are on the process that terminates public traffic; no bridge, no JWT
  handling in the gateway.
- **OQ3 resolved:** download-only gating. The licensing PR was scoped to
  separating GPL binaries and did not consider delivery, so the runtime gate
  (`ShellEntitlement.kt:59`) is legacy and is removed. The tier is checked at
  issue and on every serve; the installed shell does not re-check.
- **OQ4 resolved:** the runtime endpoint stays tier-gated and answers 401 to an
  anonymous caller. Gotcha is the only issuer; the companion's direct fallback
  fails closed until the runtime repository is public.

This is an in-place revision of the original plan, retaining the APK task flow,
cache design and skeletons. Requirements below are proposed implementation work;
source facts carry citations. `ShellService.kt` abbreviates
`app/src/main/java/com/gotcha/shell/ShellService.kt`; `RuntimeSource.kt`,
`Proot.kt`, `ProotInstaller.kt`, `Download.kt` and `JsonStrings.kt` abbreviate
files under `app/src/main/java/com/gotcha/shell/runtime/`.

| Reviewed change | Effect on this plan and why |
|---|---|
| `5a43be9` licensing change | Proprietary root licence replaces AGPL (`LICENSE:1`, `docs/licensing.md:11`). Preserve the separate-process boundary; replace the stale assumption that runtime notices/binaries ship in the APK. |
| `cb1be31` runtime plan/audit/contract | Add a second artefact and reconcile its contract with the APK. Treat historical review findings as time-scoped evidence, not current code facts (`docs/completeness-review.md:3`, `docs/security-audit.md:36`). |
| `e2c01b7` runtime downloader; `5e36647` first-use wiring | Runtime metadata is `{version,url,sha256}`, root path `/gotcha/shell/runtime/latest`, optional Authorization (`RuntimeSource.kt:80`, `:188`, `:217`); preserve that compiled path and normalize the planned APK paths to the same root family. |
| `e5690ce` packaging/CI guards | APK has only `libshellspawn.so` as native code; Gradle rejects named runtime libraries and CI checks native entries (`app/build.gradle.kts:158`, `.github/workflows/release.yml:193`). Add explicit release-gate checks, not runtime packaging work. |
| `959c186` pin/integrity fixes | Compiled `Proot.PINNED_SHA256` and version are authoritative before fetch; bytes checked again afterward (`Proot.kt:72`, `ProotInstaller.kt:61`, `:86`). Runtime metadata/cache must resolve that approved pin, never rotate it remotely. Interface is already 6 (`ShellService.kt:376`). |
| `db07340` release/notices | VersionCode 5 / 0.2.0 and split notices replace 4 / 0.1.2 (`app/build.gradle.kts:73`, `docs/licensing.md:18`, `CHANGELOG.md:3`). Update examples and licence assumptions. |
| `8518783` completeness/Gotcha review | Gotcha needs interface copy/pin and runtime push/install integration (`docs/gotcha-changes.md:10`, `:62`, `:85`). Add dependent tasks; do not present earlier review's missing-pin finding as still open. |
| `84d7b69` PR fixes | Refusals use `check`, failed download clears pushed URL, fallback network call outside monitor, composite release tasks guarded (`ProotInstaller.kt:61`, `:81`, `RuntimeSource.kt:147`, `app/build.gradle.kts:43`). Test current behavior instead of reimplementing fixes. |
| Current build-origin evidence | OQ2 partly answered: property/default at `app/build.gradle.kts:35`, emitted in debug/release at `:106`, `:118`, used at `ShellService.kt:49`. Actual overrides remain unverified. |
| Newly explicit auth/release blockers | Anonymous metadata fallback returns 401 under tier-gated issuance (OQ4); runtime serve must accept its capability without a session. No external distribution before public corresponding source, testers included (`docs/licensing.md:61`; OQ5). |

The merge observed here is `0688887` (PR #3), not the approximate merge id in
the request; verify with `git show --no-patch --oneline 0688887`. No production
code, secrets or running service state is changed by this revision.

## Goal

Let an eligible Gotcha user download the signed companion through AIR, with
GitHub as the private origin and a verified VPS disk cache. Make authorization,
retry behavior, version binding and failure handling deterministic. Implement
no runtime licence or companion entitlement code. No new Binder change: the
implemented interface is now v6 (`ShellService.kt:376`), which Gotcha must adopt
as described in `docs/gotcha-changes.md:10`. This revision does not roll it back.

## Decisions

1. AIR issues a cryptographically random opaque token, not a JWT, using
   `secrets.token_urlsafe(32)` (256 bits). Store only its hash as a Redis key.
   Lifetime is exactly 3,600 seconds, never sliding.
2. Both APK endpoints use the Samosa session JWT dependency in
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
8. Runtime issue uses the same session/tier gate. Runtime serve uses its own
   opaque capability without a session, and rechecks the stored subject's current
   account/tier. It is subject-bound, not proof of holder identity. The existing
   companion sends no session (`RuntimeSource.kt:82`, `ShellService.kt:48`).
9. Use one root `/gotcha/shell` family. Retire the planned `/v1/gotcha/shell/*`
   APK paths with explicit 404 guards; never redirect a capability. Keep separate
   APK/runtime serializers and namespaces. Details in the shared conventions.
10. Runtime gating is removed in favour of download-only gating (OQ3, decided
   2026-11-21). The tier is checked at issue and on every serve request; the
   installed shell does not re-check it. Gotcha's `ShellEntitlement` keeps the
   tier read for the issue path and loses its runtime enforcement and offline
   window. This makes the accepted trade in item 6 the whole of the gate.

## Current state (with file:line citations)

| Evidence | What it establishes |
|---|---|
| `AGENTS.md:20` onward | Signature permission, caller checks, no shared UID/storage permission/new entry points, targetSdk 28 are hard constraints. |
| `docs/plan.md:164`, `:173`, `:182`, `:197` | Earlier design put tier/offline gating in Gotcha and private APK distribution in the backend; no companion licence. Runtime policy predates this decision. |
| `app/build.gradle.kts:72`, `:73`, `:74`, `:75` | targetSdk 28, versionCode 5, versionName 0.2.0, arm64 only. |
| `app/src/main/java/com/gotcha/shell/ShellService.kt:376` | Actual interface version is 6; no additional interface change is required by this plan. |
| `.github/workflows/release.yml:37`, `:153`, `:181`, `:222`, `:243` | Release verifies signing/package/version, publishes `Gotcha-Shell.apk` and its SHA-256 file on version tags; manual dispatch only retains a short-lived artifact. |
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
| `app/build.gradle.kts:35`, `:106`, `:118`; `ShellService.kt:49` | Companion runtime origin default is known and passed to backend source in both build types; overrides still require OQ2 verification. |
| `Proot.kt:72`; `ProotInstaller.kt:61`, `:86` | Runtime version/digest pin compiled into APK; metadata and bytes must agree. |
| `docs/licensing.md:11`, `:18`, `:61`; `.github/workflows/release.yml:193` | Proprietary APK, split notices and enforced binary exclusion; external distribution blocked until public source. |
| `Gotcha/app/build.gradle.kts:48` | `SAMOSA_API_URL` is build-configurable, default `https://api.samosa-ai.example`; source cannot prove a release's configured origin. |

**Defects A and B resolved as far as source permits:** public `/me` is intended
to reach auth-manager directly through cloudflared. No session path from
air-proxy to auth-manager was found in `server/main.py` or the gateway routers.
It is incorrect to assert such a bridge exists. The new endpoints explicitly
use the hub's session dependency. The live ingress is **OQ1, now answered**: the
owner confirmed auth-manager serves `api.samosa-ai.com`, so the routes need no
bridge and no JWT handling in the gateway.
If live traffic actually goes only to air-proxy, implementation must stop at
Task 1: neither installing a JWT endpoint there nor opening a host port is an
acceptable inferred fix.

The historical completeness review predates the pin fix (`docs/completeness-review.md:3`);
its missing-pin verdict is superseded by `Proot.kt:72` and `ProotInstaller.kt:61`.
`docs/licensing.md:85` and `docs/gotcha-changes.md:64` describe pushed delivery
but imply no direct backend call; `ShellService.kt:49` proves the anonymous
fallback exists. OQ4 is resolved: that fallback is expected to 401 and
installation is Gotcha-driven. Use this contract for backend authorization, not those
stale transport claims. The licensing release gate at `docs/licensing.md:61`
remains unchanged. No claim is made that public source is already available.

## Target architecture

```text
Gotcha session + GET /gotcha/shell/release
  -> existing public /me ingress (OQ1 answered: auth-manager)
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
| Token | `shell:download:v1:<lowercase SHA-256 of ASCII token>`; JSON `{kind: "apk", user_id: string, version: string, release_id: int, asset_id: int, sha256: 64-hex string, size_bytes: int, issued_at: int}`; TTL 3600 |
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

### Runtime extension and shared route rule

Keep two specs with one normative shared conventions section in
[backend-download-spec.md](backend-download-spec.md#shared-conventions-for-the-two-artefacts).
All four routes are root `/gotcha/shell/*`. `AIR/air-auth-manager/main.py:535`
places the `/v1/{path:path}` proxy last (`routes/proxy_routes.py:563`). A named
`/v1` route placed later would be shadowed; root `/gotcha` cannot match that
pattern. Explicitly register the new root router before proxy anyway. Register
literal `/runtime/latest` before `/runtime/{token}` because ordered matching
would otherwise treat `latest` as a token. Test handlers and methods, not only
OpenAPI path presence. The retired `/v1/gotcha/shell/*` subtree must get 404
before proxy; no alias, redirect or upstream forwarding.

Runtime path: Gotcha session -> issue -> `offerRuntime(version,url,sha256)` ->
companion capability-only GET -> stored-user fresh account/tier -> disk cache ->
pin-checked install. Existing call sites: `ShellService.kt:230`, `:254`;
metadata fallback without session: `RuntimeSource.kt:82`. Do not apply the APK
session-required serve skeleton to the runtime route. OQ4 is resolved: the route
answers 401 to an anonymous caller, and Gotcha is the only issuer that pushes a
bundle (see OQ4).

| Runtime resource | Exact planned value |
|---|---|
| Token | `shell:runtime:download:v1:<sha256-of-token>`; JSON `{kind: "runtime", user_id, version, release_id, asset_id, sha256, size_bytes, issued_at}`; TTL 3600 |
| Metadata | `shell:runtime:release:v1:<version>`; TTL 600; exact approved tag, not GitHub latest |
| Counters | `shell:runtime:rate:v1:issue:<user_id>` / `shell:runtime:rate:v1:serve:<user_id>`; TTL 3600; 12 / 40 requests |
| Cache | `SHELL_RUNTIME_CACHE_DIR=/var/lib/air-gotcha/shell-runtime`; `<sha256>.tar.gz`, unique `.part`, per-digest and global locks |
| Host path | `/srv/samosa/data/air-gotcha/app-var/shell-runtime`; existing mount `AIR/compose.vps.yml:113` |
| Enable / credential | `SHELL_RUNTIME_DOWNLOAD_ENABLED=false`; `GOTCHA_RUNTIME_GITHUB_TOKEN` unset; read-only contents, scoped only to `samosa-ai-com/gotcha-proot-dist` |
| Limits | `SHELL_RUNTIME_CACHE_MAX_BYTES=67108864`, `SHELL_RUNTIME_MAX_BYTES=4194304`, `SHELL_RUNTIME_ISSUE_LIMIT_PER_HOUR=12`, `SHELL_RUNTIME_SERVE_LIMIT_PER_HOUR=40` |
| Origin | `SHELL_PUBLIC_ORIGIN=https://api.samosa-ai.com`; HTTPS origin only, no userinfo/path/query/fragment; never use Host header |
| Pin selection | `SHELL_RUNTIME_VERSION=5.1.107.91-1`, `SHELL_RUNTIME_SHA256=d68b054711b30eda10fa232de4597838a8a790a3274e1008b9af21bba6da459e` (approved values from `Proot.kt:72`) |

`kind: "apk"` is also added to APK grant records and validated. Namespaces,
settings, credentials and quotas are separate; cross-artefact token use is 404.
Both use `SHELL_DOWNLOAD_INVALID` / `SHELL_RELEASE_UNAVAILABLE` and the same
account, Range and method codes. Runtime returns only three strings, with an
absolute AIR URL; APK keeps its five fields/relative path. Do not generalize a
runtime parser into accepting size/TTL numbers (`RuntimeSource.kt:217`).

Runtime's server TTL is one hour; the existing pushed-source memory TTL is ten
minutes (`RuntimeSource.kt:166`). Gotcha reissues and re-offers on install retry.
Freeze runtime `latest` to the current approved pin while its APK is supported;
serving GitHub's moving latest would fail the compiled comparison
(`ProotInstaller.kt:64`). Before a second supported pin, a separate version-
negotiation contract is required. Existing grant retention alone does not solve
old clients requesting a fresh grant. Never mutate a released version/digest.

## Task list (numbered)

Each task is a future implementation task, one dependency-ordered outcome.
Run commands from the named repository in an isolated approved development
checkout; tests must use fake upstreams/temp directories, never production data.
No task authorizes deployment, messaging, secret-file edits or a live restart.

### 1. Confirm the public session route

**Change:** record the ingress evidence beside OQ1 in this document before
changing any backend route. The owner has confirmed auth-manager serves
`api.samosa-ai.com`; this task records the tunnel's Public Hostname and path
expression so the confirmation is reproducible, not verbal.
Read `AIR/air-auth-manager/main.py`, `AIR/server/main.py`, and the Cloudflare
dashboard's sanitized ingress rule for `api.samosa-ai.com` (hostname, path
expression and service only).
**Why:** proves the confirmed origin forwards `/gotcha/*` unchanged and that no
deployed consumer still uses retired `/v1` APK paths.
**Acceptance:** the matching Public Hostname points at auth-manager and does not
strip or rewrite `/gotcha/*`; no deployed consumer uses retired `/v1/gotcha/shell/*`.
If the tunnel rewrites paths, record it and adapt routing in the backend — do
not invent a gateway adapter.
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
and `DownloadGrant`. Define `DownloadGrant` exactly like this, so every access
in the route skeletons below resolves — the Redis record is flat (`asdict(pin)`
merged with the three grant fields), while the in-code object nests the pin and
exposes `version`/`size_bytes` as delegating properties:

```python
@dataclass(frozen=True)
class DownloadGrant:
    pin: ReleasePin
    kind: str                 # "apk" or "runtime"
    user_id: str
    issued_at: int

    # Delegating accessors: the route skeletons use grant.version and
    # grant.size_bytes. Do not also store flat copies of these fields.
    @property
    def version(self) -> str: return self.pin.version
    @property
    def size_bytes(self) -> int: return self.pin.size_bytes
    @property
    def sha256(self) -> str: return self.pin.sha256

    @classmethod
    def from_record(cls, raw: str, expected_kind: str) -> "DownloadGrant":
        """Parse the flat Redis JSON. Schema errors are 503 (corrupt record);
        a legitimate record for the wrong artefact is 404 (see below)."""
        data = json.loads(raw)                      # ValueError -> 503
        kind = data["kind"]                         # KeyError -> 503
        if kind != expected_kind:                   # wrong artefact -> 404
            raise shell_error(404, "SHELL_DOWNLOAD_INVALID")
        return cls(
            pin=ReleasePin(version=data["version"], release_id=int(data["release_id"]),
                           asset_id=int(data["asset_id"]), sha256=data["sha256"],
                           size_bytes=int(data["size_bytes"])),
            kind=kind, user_id=data["user_id"], issued_at=int(data["issued_at"]),
        )
```
New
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
in `main.py` must redact the APK path to `/gotcha/shell/download/[redacted]`
and runtime path to `/gotcha/shell/runtime/[redacted]` (except literal `latest`)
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

### 7. Register the two APK session-authenticated endpoints

**Change:** new `AIR/air-auth-manager/routes/shell_routes.py` defines
`async def issue_shell_release(request: Request, user: User = Depends(shell_session_user)) -> ShellReleaseResponse`
and `async def serve_shell_apk(token: str, request: Request, user: User = Depends(shell_session_user)) -> StreamingResponse`.
`async def shell_session_user(request: Request) -> User` normalizes missing bearer
to 401 and delegates all verification to `get_current_user`. Add
`async def fresh_shell_user(user_id: str) -> User` to load current DB state,
check erased/banned/disabled, then test `User.tier` at the authorization point.
Register shell router in `AIR/air-auth-manager/main.py` before generic proxy.
Use canonical root routes and reserve retired `/v1/gotcha/shell/*` with 404
for all methods; method guards must prevent fallthrough to the generic proxy.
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
OQ3 is resolved: remove the runtime enforcement call sites, keep the tier read
for the issue path, and amend the "Offline" and "When Pro ends" bullets in
Gotcha's `docs/plan.md`.
**Verify:** `rg -n 'ShellEntitlement|ACTION_INSTALL_PACKAGE|REQUEST_INSTALL_PACKAGES|FileProvider' app/src/main`;
`./gradlew testDebugUnitTest detekt lintDebug` from Gotcha. Verify installation,
cancellation and update on a real arm64 phone; record actual results.
**DO NOT:** confuse rootfs install with APK install; change `ShellService` or the existing AIDL v6,
companion permissions/exports/targetSdk; remove existing client runtime gate
silently or expand the 72-hour policy as a new licensing system.

### 10. Implement runtime grant and pinned-origin adapters

**Change:** add `AIR/air-auth-manager/shell_runtime_download.py` with
`async def mint_runtime_token(user_id: str, pin: ReleasePin) -> str`,
`async def validate_runtime_token(token: str) -> DownloadGrant`,
`async def enforce_runtime_limit(kind: str, user_id: str) -> None` and
`async def supported_runtime_release() -> ReleasePin`. Implement the runtime
settings/keys/table above; validate `kind == "runtime"`, never require caller
user id on token-only validation. Add
`def open_runtime_asset(asset_id: int) -> ContextManager[httpx.Response]` in
`AIR/air-auth-manager/shell_origin.py`, fixed to `gotcha-proot-dist` and its
separate credential. Extend `shell_cache.py` with
`def acquire_verified_runtime_file(pin: ReleasePin) -> BinaryIO` using runtime
paths/quota/max bytes and the same fill/lock/fd lifecycle. These form one runtime
storage adapter; retain separate APK entry points to prevent cross-use.
**Why:** a generic latest-release APK implementation would choose incompatible
runtime bytes; a shared namespace could let a runtime capability retrieve an APK.
**Acceptance:** exact-tag metadata + 4 MiB cap + configured digest; warm hit
survives GitHub outage; disabled/blank runtime credential returns 503 even warm;
APK/runtime credentials and token keys never interchange; TTL 3600, limit 13/41
returns 429. OQ5 asset/tag evidence is required before enabling real origin.
**Verify:** from AIR, `python -m pytest air-auth-manager/tests/test_shell_runtime_storage.py -q`.
**DO NOT:** use GitHub moving latest; mutate a pin from server metadata; return
GitHub URLs; accept arbitrary repository strings; claim the runtime subject id
proves the holder's identity; use the APK's size limit for the runtime.

### 11. Register the runtime issue/serve pair

**Change:** in `AIR/air-auth-manager/routes/shell_routes.py`, add
`async def issue_shell_runtime(request: Request, user: User = Depends(shell_session_user)) -> RuntimeResponse`
at `GET /gotcha/shell/runtime/latest`, then
`async def serve_shell_runtime(token: str, request: Request) -> StreamingResponse`
at `GET /gotcha/shell/runtime/{token}`. `RuntimeResponse` has only string
`version`, `url`, `sha256`. Use stored-subject `fresh_shell_user` for serve,
not `get_current_user`; map missing/erased user to 401 and current banned/
disabled/tier to the shared 403 codes. Adopt the shared all-method guards.
**Why:** `latest` must not be consumed as a token; the companion cannot supply
session headers (`RuntimeSource.kt:82`; `Download.kt:30`).
**Acceptance:** session issue 200; anonymous issue 401; valid capability-only
serve 200; downgrade after issue/during fill 403; unknown/expired/cross-kind
404; non-GET 405; Range 416; disabled 503. Return a same-origin absolute URL
constructed only from `SHELL_PUBLIC_ORIGIN`. Literal route precedes token route
and neither enters the `/v1` proxy. OQ4 is resolved: fail-closed issuance stands,
and the anonymous fallback is expected to 401 until the runtime repository is
public.
**Verify:** `python -m pytest air-auth-manager/tests/test_shell_runtime_routes.py -q`.
**DO NOT:** copy the APK's serve dependency; invent wrong-holder rejection;
accept session JWT as runtime URL token; log URL or pin-refusal exceptions with
network context; redirect canonical or retired routes; normalize away 401.

### 12. Integrate Gotcha's existing interface-6 runtime delivery path

**Change:** follow the existing handoff, not a new companion interface
(`docs/gotcha-changes.md:10`, `:62`, `:85`). Copy all seven current AIDL files
from `app/src/main/aidl/com/gotcha/shell/` to the matching Gotcha directory,
update `Gotcha/app/shell-interface.lock` to interface 6 with verified hash/commit,
and use the minimum-interface checks in
`Gotcha/app/src/main/java/com/gotcha/tools/CompanionShellBackend.kt` and
`Gotcha/app/src/main/java/com/gotcha/ui/LinuxShellScreen.kt`.
Extend `Gotcha/app/src/main/java/com/gotcha/auth/ShellDownloadApi.kt` with
`suspend fun runtime(@Header("Authorization") bearer: String): ShellRuntimeResponse`
annotated `@GET("gotcha/shell/runtime/latest")`, three string fields. In
`Gotcha/app/src/main/java/com/gotcha/tools/CompanionShellManager.kt`, expose
`suspend fun installRuntime(onProgress: (String, Long, Long) -> Unit): String?`
using existing callback threading conventions. Immediately before installing,
request with the current session, validate AIR origin/path/shape, then call
`offerRuntime(version, url, sha256)` and `installRuntime(callback)`; preserve
that order on bind/reconnect and every retry. Mirror runtimeInstalling and
progress phases in LinuxShellScreen. Copy no session to Binder. Record the
Gotcha adoption in its CHANGELOG; no companion interface bump.
**Why:** relaxing only version checks does not obtain a runtime; the gap is
recorded in `docs/gotcha-changes.md:58`. The companion's ten-minute source cache
is not a server token renewal mechanism (`RuntimeSource.kt:166`).
**Acceptance:** paired integration accepts interface >=6; no runtime call while
runtimeInstalling; metadata refusal is actionable and does not loop. Failed or
expired source triggers a fresh authenticated offer before retry, not a reliance
on anonymous fallback. A wrong backend digest/version still fails on companion.
OQ3 is resolved: the runtime gate is removed, so download-only behaviour is the
intended end state. OQ4 is resolved: automatic first-use fallback is not
functional without a pushed source, by design.
**Verify:** from Gotcha, `./gradlew testDebugUnitTest --tests '*ShellInterfacePinTest*' --tests '*ShellRuntimeDownloadTest*'`;
from Gotcha-Shell, `./gradlew testDebugUnitTest --tests '*RuntimeSourceTest*' --tests '*PushedRuntimeSourceTest*' --tests '*ProotInstallerTest*'`.
**DO NOT:** hand-edit the copied AIDL contract, add new Binder fields, weaken
caller checks, trust a backend hash over the pin, store session credentials in
companion, or confuse APK install/rootfs install/runtime install.

### 13. Record the source-publication release gate

**Change:** add release evidence to this plan's Rollout section only after OQ5
is answered. The owner must demonstrate anonymous access to
`samosa-ai-com/gotcha-proot-dist`, the exact source revision/build inputs for the
pinned archive, `licenses/` and `SOURCE.txt`. No publication is authorized by
this task. Record expected archive name/tag/digest and source pointer in the
operator handoff. Do not rely on the APK CI visibility check: it concerns
Gotcha-Shell, not runtime source (`.github/workflows/release.yml:51`).
**Why:** the hard policy forbids a downloading build leaving the organisation
while the distribution/source repository is private (`docs/licensing.md:61`).
**Acceptance:** no external tester APK, private download grant to an external
recipient, or release announcement before source is publicly reachable. A
successful build does not prove the source-offer gate. APK still excludes all
four runtime libraries, bundle includes all four and its notices/source pointer.
**Verify:** future operator: `curl --fail --silent --show-error https://api.github.com/repos/samosa-ai-com/gotcha-proot-dist`
and the exact release/source reads in OQ5, without Authorization. In approved
local build environment: `./gradlew :app:assembleRelease :app:checkReleaseApkLicences`;
inspect archive entries read-only. Do not run builds that read private signing
files under this documentation task's constraints.
**DO NOT:** publish, change repo visibility, add bundled fallbacks, describe
private corresponding source as compliant, or mistake previous phone tests for
verification of the current distribution/source state.

### 14. Package deployment configuration and run integration checks

**Change:** extend `AIR/compose.vps.yml` only if required to expose new non-secret
settings; the parent data mount already covers both caches
(`AIR/compose.vps.yml:113`). Document env names
in AIR's operator docs; inject the GitHub token through existing env-file
provisioning outside this implementation; never broaden one token to both repos. Prepare staged ingress/log policy and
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

These retained skeletons implement the APK only; runtime-specific adapters
follow below. Do not copy the APK session dependency onto runtime serve.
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
    payload = json.dumps({**asdict(pin), "kind": "apk", "user_id": user_id,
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
        grant = DownloadGrant.from_record(raw, "apk")  # strict types/fields, pin validation
    except HTTPException:
        raise  # wrong artefact -> 404 from from_record; do not turn it into 503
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

@router.get("/gotcha/shell/release", response_model=ShellReleaseResponse)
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
        download_path=f"/gotcha/shell/download/{token}", expires_in_seconds=3600)

@router.get("/gotcha/shell/download/{token}")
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
    @GET("gotcha/shell/release")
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
    require(release.downloadPath.matches(Regex("/gotcha/shell/download/[A-Za-z0-9_-]{43}")))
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

### Runtime adapters: do not reuse APK authentication

Add the following beside the retained APK skeletons. Helpers belong to
`AIR/air-auth-manager/shell_runtime_download.py` and `routes/shell_routes.py`
as specified in Tasks 10–11. The runtime record parser validates its own kind,
size cap, digest, exact fields and id types; no request controls its subject.

```python
RUNTIME_TOKEN_PREFIX = "shell:runtime:download:v1:"

def runtime_token_key(token: str) -> str:
    return RUNTIME_TOKEN_PREFIX + hashlib.sha256(token.encode("ascii")).hexdigest()

async def mint_runtime_token(user_id: str, pin: ReleasePin) -> str:
    record = {**asdict(pin), "kind": "runtime", "user_id": user_id,
              "issued_at": int(time.time())}
    try:
        for _ in range(3):
            token = secrets.token_urlsafe(32)
            if await redis_client.set(runtime_token_key(token), json.dumps(record),
                                      nx=True, ex=3600):
                return token
    except Exception:
        raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE") from None
    raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE")

async def validate_runtime_token(token: str) -> DownloadGrant:
    if not TOKEN_RE.fullmatch(token):
        raise shell_error(404, "SHELL_DOWNLOAD_INVALID")
    try:
        raw = await redis_client.get(runtime_token_key(token))
    except Exception:
        raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE") from None
    if raw is None:
        raise shell_error(404, "SHELL_DOWNLOAD_INVALID")
    try:
        grant = DownloadGrant.from_record(raw, "runtime")  # validates kind + 4 MiB cap
    except HTTPException:
        raise  # wrong artefact -> 404 from from_record; do not turn it into 503
    except (ValueError, TypeError, KeyError):
        raise shell_error(503, "SHELL_RELEASE_UNAVAILABLE") from None
    return grant  # no caller-user comparison: runtime URL is the capability

# Define THIS literal route before the dynamic token route.
@router.get("/gotcha/shell/runtime/latest", response_model=RuntimeResponse)
async def issue_shell_runtime(request: Request, user: User = Depends(shell_session_user)):
    require_runtime_enabled()  # independent enable + credential
    current = await fresh_shell_user(str(user.id))
    require_allowed_tier(current.tier)
    await enforce_runtime_limit("issue", str(user.id))
    pin = await supported_runtime_release()  # configured tag and compiled-pin copy
    token = await mint_runtime_token(str(user.id), pin)
    return RuntimeResponse(version=pin.version, sha256=pin.sha256,
        url=settings.SHELL_PUBLIC_ORIGIN + "/gotcha/shell/runtime/" + token)

@router.get("/gotcha/shell/runtime/{token}")
async def serve_shell_runtime(token: str, request: Request):
    require_runtime_enabled()
    grant = await validate_runtime_token(token)
    current = await fresh_shell_user(grant.user_id)
    require_allowed_tier(current.tier)
    await enforce_runtime_limit("serve", grant.user_id)
    if "range" in request.headers or "if-range" in request.headers:
        raise shell_error(416, "SHELL_RANGE_UNSUPPORTED")
    file = await run_in_threadpool(acquire_verified_runtime_file, grant.pin)
    try:
        await validate_runtime_token(token)
        current = await fresh_shell_user(grant.user_id)
        require_allowed_tier(current.tier)
    except BaseException:
        file.close()
        raise
    # Same bounded fd ownership/cancellation guarantee as APK, gzip headers.
    return owned_file_response(file, size=grant.size_bytes,
        media_type="application/gzip",
        filename=f"gotcha-proot-{grant.version}-arm64-v8a.tar.gz")
```

`owned_file_response(file: BinaryIO, *, size: int, media_type: str,
filename: str) -> StreamingResponse` is a proposed shared response wrapper in
`routes/shell_routes.py`: reuse the APK 64 KiB streaming body and exact headers,
close the file in ASGI `finally` even before generator start. Filename includes
only a validated runtime version, never raw request text. Apply no-store and
no-referrer through the router's response/error middleware as for APK.
Use runtime `open_runtime_asset` with the fixed runtime repo and credential
rather than passing a user-selected repository to the APK `open_asset` skeleton.

Gotcha's runtime DTO and handoff (new code in the future Gotcha task only):

```kotlin
@Serializable
data class ShellRuntimeResponse(val version: String, val url: String, val sha256: String)

// Add to ShellDownloadApi; same no-log HTTP client as APK metadata.
@GET("gotcha/shell/runtime/latest")
suspend fun runtime(@Header("Authorization") bearer: String): ShellRuntimeResponse

// After bind, before installRuntime; never pass bearer through Binder.
val source = api.runtime("Bearer $session")
val origin = SamosaAuthApi.AUTH_BASE_URL.toHttpUrl()
val runtimeUrl = source.url.toHttpUrl()
require(runtimeUrl.isHttps && runtimeUrl.host == origin.host && runtimeUrl.port == origin.port)
require(runtimeUrl.username.isEmpty() && runtimeUrl.password.isEmpty())
require(runtimeUrl.query == null && runtimeUrl.fragment == null)
require(runtimeUrl.encodedPath.matches(Regex("/gotcha/shell/runtime/[A-Za-z0-9_-]{43}")))
require(source.sha256.matches(Regex("[0-9a-f]{64}")))
companion.offerRuntime(source.version, source.url, source.sha256)
companion.installRuntime(callback) // execute off UI thread; mirror progress
```

The companion retains final pin/version authority (`ProotInstaller.kt:61`).
These handoff snippets are not a licence check and do not mutate installed
runtime state until the user asks to install/use the shell.

## Tests

Create the files named in Tasks 2–12. Test names below are required behaviors;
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

Additional required cases for the revised family:

| File / test | Expected result |
|---|---|
| `test_shell_routes.py::test_retired_v1_paths` | retired `/v1/gotcha/shell/*` -> 404, zero proxy calls, no redirect |
| `test_shell_runtime_routes.py::test_literal_latest_precedes_token` | session issue 200 with exactly three strings; token handler not called |
| `test_shell_runtime_routes.py::test_anonymous_metadata_fails_closed` | companion-style issue with no bearer -> 401 |
| `test_shell_runtime_routes.py::test_capability_without_session` | valid runtime token -> 200 with no Authorization; APK serve without session -> 401 |
| `test_shell_runtime_routes.py::test_subject_rechecked` | stored subject downgraded/banned/disabled -> 403; erased -> 401; repeated after slow fill |
| `test_shell_runtime_routes.py::test_possession_is_not_holder_identity` | replayed runtime token -> 200 while subject allowed; do not assert wrong-user detection; no APK access |
| `test_shell_runtime_storage.py::test_separate_namespace_and_credentials` | cross-artefact token -> 404; each origin sees only its own read-only credential |
| `test_shell_runtime_storage.py::test_disabled_warm_cache` | disabled/blank runtime credential -> 503; APK configuration independent |
| `test_shell_runtime_storage.py::test_pin_and_limits` | 4 MiB cap, metadata exact tag/digest; bad configured pin/upstream bytes -> 503; GitHub latest change leaves configured pin unchanged |
| `test_shell_runtime_storage.py::test_ttl_cache_and_retries` | TTL 3600 non-sliding; expired 404; issue 13/serve 41 -> 429; verified warm hit + origin outage 200; miss 503 |
| `test_shell_runtime_routes.py::test_methods_ranges_and_logs` | HEAD/POST 405, Range/If-Range 416; no token paths/bodies in captured logs |
| `ShellRuntimeDownloadTest` | authenticated issue -> offer -> install, no session in Binder, retry re-offers after expired/failed source, interface 6 compatibility |
| Existing `ProotInstallerTest` / `PushedRuntimeSourceTest` | compiled-pin refusal and pushed-source expiry/clear still pass; do not remove existing negative cases (`app/src/test/java/com/gotcha/shell/ProotInstallerTest.kt:1`, `PushedRuntimeSourceTest.kt:1`) |

Phone tests: install, update, denied install permission, user cancellation,
interrupted network, storage exhaustion, SHA/signature rejection and companion
binding. PRoot can only be exercised on a real arm64 phone; no phone checks were
run for this documentation change. New AIR/Gotcha tests above are future work; existing companion tests are
identified separately. None were run as part of this documentation revision.
The prior phone evidence in `docs/security-audit.md:286` used a temporary
endpoint and does not verify production ingress, publication or this contract.

## Rollout

1. Confirm OQ1's answered ingress (routes served by the same hub as `/me`, not
   forwarded by catch-all), resolve remaining OQ2 and log-redaction evidence before enabling issuance. Verify
   the new routes are served by the same hub as `/me`, not forwarded by catch-all.
2. Implement/test on isolated fixtures with `SHELL_DOWNLOAD_ENABLED=false`
   and `SHELL_RUNTIME_DOWNLOAD_ENABLED=false`.
   No live service changes are authorized by this planning task.
3. Future operator provisions separate repo-scoped read-only tokens via the existing
   env mechanism; no values in docs, source, tickets or command output.
4. Future operator verifies writable cache directory, quota, existing mount,
   internal auth Redis and nonpublic DBs. No new public port is needed.
5. **Before any external distribution, testers included**, resolve OQ5: verify
   `samosa-ai-com/gotcha-proot-dist` is public and the exact archive's corresponding
   source, build inputs, `SOURCE.txt` and notices are reachable anonymously.
   Until then no downloading build leaves the organisation (`docs/licensing.md:61`).
   Gradle/CI exclusion checks (`app/build.gradle.kts:160`,
   `.github/workflows/release.yml:193`) do not prove source publication.
   Stage with fake accounts/releases, then an internal signed private release; perform
   cold/warm download, retry, downgrade and disable tests. User-facing links
   and network traffic must remain on the configured AIR origin.
6. OQ3 is resolved: remove the runtime gate and amend Gotcha's `docs/plan.md`.
   Enable via
   normal approved deployment process, monitor status-only counters, disk usage,
   cache hit rate and upstream failures. Do not collect token-path labels.
7. Only after the source gate and paired Gotcha interface-6 integration tests
   ship the install action. Do not offer manual external distribution as a way
   around the source gate. Freeze runtime pin selection while old builds are
   supported; a changed pin requires a new APK and a version-negotiation plan
   before supporting multiple pins (`Proot.kt:68`, `ProotInstaller.kt:64`).

## Rollback

Set `SHELL_DOWNLOAD_ENABLED=false` or unset/blank `GOTCHA_SHELL_GITHUB_TOKEN`
in the future deployment's approved configuration workflow. Settings are read
at process startup: changing an environment file alone does not change a running
process. A normal approved configuration rollout is required; this task neither
performs nor authorizes that restart. Both APK endpoints must 503 after authentication
even for existing tokens and cached APKs; a stream already begun may complete.

Verify in isolated integration tests with
`python -m pytest air-auth-manager/tests/test_shell_config.py -k disabled_or_missing_token -q`.
The test prewarms metadata/disk/grant, creates a new app with blank credential,
then requests issue and serve and asserts 503 without origin/cache reads.
Revert backend release if needed using normal operator process. Do not delete
Redis globally or remove installed companions/rootfs. Never add a runtime kill
switch. Tokens naturally expire within an hour; cached binaries can remain.

Runtime rollback: set `SHELL_RUNTIME_DOWNLOAD_ENABLED=false` or unset
`GOTCHA_RUNTIME_GITHUB_TOKEN`, independently of APK settings. Anonymous issue
still 401; authenticated issue and token serve return 503 including warm cache.
Apply through an approved later configuration rollout only. Test with
`python -m pytest air-auth-manager/tests/test_shell_runtime_storage.py -k disabled -q`.
Keep source publicly accessible after disabling delivery; do not withdraw the
source offer with the API (`docs/licensing.md:61`). Never reset runtime pins or
remove installed runtimes as a distribution rollback.

## Assumptions

| Assumption | Required verification |
|---|---|
| Hub is the public session entry point as repository docs describe. | RESOLVED (OQ1): owner confirms auth-manager serves `api.samosa-ai.com`. Record the tunnel's Public Hostname and confirm `/gotcha/*` is not rewritten. |
| Companion default is `https://api.samosa-ai.com`; actual overrides and Gotcha origin agree. | Default is proved by `app/build.gradle.kts:35`, debug/release fields `:106`, `:118`; remaining OQ2 reads below. Do not confuse companion BACKEND_BASE_URL with Gotcha SAMOSA_API_URL. |
| AIR-owned means the AIR stack, specifically auth-manager, which the owner confirms terminates `api.samosa-ai.com`. | Confirmed by the owner (OQ1); gateway ownership would require a different auth design. |
| Single VPS local filesystem, multiple processes at most; flock/atomic rename available. | `python -m pytest air-auth-manager/tests/test_shell_cache.py -q` exercises cross-process locking in staging; multi-host/shared NFS is out of scope. |
| Published assets will be kept immutable operationally; this is not proven by CI. | `.github/workflows/release.yml:248` creates rather than overwrites a release, but does not prove future edits impossible. Record approved digest/asset id; fail on mutation. Runtime pin changes require a new APK (`Proot.kt:68`). |
| Runtime source/notices will be publicly reachable before distribution. | NOT satisfied by private source. OQ5 verifies exact archive/source mapping, SOURCE.txt and licences; APK now carries only its own bundled-code notices (`docs/licensing.md:18`, `:55`, `:61`). |
| Runtime API supports one approved pin until a new negotiation design exists. | Compare `SHELL_RUNTIME_VERSION`/digest with `Proot.kt:72`; test GitHub latest changes do not move it. No claim that a single parameterless latest can serve multiple APK pins. |
| 256 MiB APK and 2 GiB cache suffice; 6 issue/20 serve requests per hour suffice. | Staging actual signed APK size and load test; raise explicit settings if measured requirement exceeds them. |
| Existing installer pattern can be reused; session refresh may not yet exist. | Task 9 cites AppUpdateManager and existing FileProvider; inspect refresh callers before editing. No refresh implementation is assumed present in the read SamosaAuthApi. |
| Live tier in hub DB reflects completed billing downgrade. | Integration fixture changes `User.tier` between issue/serve; operational billing reconciliation remains authoritative. |
| GitHub uses the listed asset hosts. | Fake redirect boundary tests plus future credential-safe release download in staging; a new host requires explicit allowlist review. |
| Ingress can omit sensitive token paths and disable edge caching. | Inspect sanitized Cloudflare logging/cache rules and sentinel staging capture before enablement; otherwise rollout remains blocked. |

## Open questions

- **OQ1 — RESOLVED (owner, 2026-11-21): `api.samosa-ai.com` is served by
  auth-manager.** The session dependency (`get_current_user`) and the tier
  live on the process that terminates public traffic, so the four
  `/gotcha/shell/*` routes need no session bridge and no JWT handling in
  `server/core/auth.py`. This agrees with `AIR/VPS_MIGRATION_PLAN.md:222` and
  supersedes the prompt's claim that public traffic reaches air-proxy.
  Consequence for Task 1: the ingress read is now a confirmation, not a
  blocker — record the tunnel's Public Hostname for `api.samosa-ai.com` and
  its path expression beside this note, and confirm it does not strip or
  rewrite `/gotcha/*`. The retired `/v1/gotcha/shell/*` subtree still gets an
  explicit 404 before `proxy_routes` (see "Prefix resolution"). Do not add a
  forwarding rule: the route belongs on auth-manager itself.
- **OQ2 — Partly answered: companion default/build wiring is known.**
  `app/build.gradle.kts:35` reads `-PbackendBaseUrl`, default
  `https://api.samosa-ai.com`; `:106` and `:118` emit debug/release
  `BuildConfig.BACKEND_BASE_URL`; `ShellService.kt:49` actually passes it to the
  runtime source. What remains unknown: distributed APK overrides and Gotcha's
  separate `SAMOSA_API_URL`. Exact reads: `rg -n 'backendBaseUrl|BACKEND_BASE_URL' app/build.gradle.kts app/src/main/java/com/gotcha/shell/ShellService.kt .github/workflows/release.yml`
  here, and `rg -n 'SAMOSA_API_URL' app/build.gradle.kts .github/workflows` in
  Gotcha. Inspect only the public-origin value in approved build provenance or
  generated BuildConfig; never private properties/env/signing files. Release
  notes are insufficient: `.github/workflows/release.yml:105` prints the
  RuntimeSource default, which can differ from a property override.
- **OQ3 — RESOLVED (owner, 2026-11-21): download-only gating; remove the
  runtime gate.** The earlier licensing PR was scoped to separating GPL
  binaries from the paid app and deliberately did not touch delivery, so the
  runtime gate in `Gotcha/app/src/main/java/com/gotcha/tools/ShellEntitlement.kt:59`
  is legacy, not intent. Decided behaviour:
  - The tier is checked when the APK is issued and again on every serve
    request. That stays.
  - Once installed and running, the shell does not re-check the tier. No
    `OFFLINE_WINDOW_MILLIS` cutoff, no shut-off on downgrade, no
    `allowedUntil()` expiry.
  - `docs/plan.md` (the "Offline" and "When Pro ends" bullets under
    "Pro access") is superseded for the runtime and must be amended in the
    same Gotcha change that removes the call sites.
  - The companion gains no licence check. `CallerCheck` and the signature
    permission stay exactly as they are.
  - Consequence to state plainly: a shared or leaked APK keeps working for
    anyone holding a Gotcha signed with the release key. That is the accepted
    trade recorded in "Decisions" item 6, not a regression discovered later.
  Scope note for the implementing model: this is a **Gotcha** change, not a
  companion change. Do not delete `ShellEntitlement` wholesale — the
  download/issue path still needs the tier; remove only the runtime
  enforcement call sites and the offline-window policy.

- **OQ4 — RESOLVED (owner, 2026-11-21): investigate and apply the recommended
  path.** Investigation result, verified against source:
  - `ShellService.kt:49` builds `PushedRuntimeSource(RuntimeSource.backend(...))`.
  - `PushedRuntimeSource.resolve()` (`RuntimeSource.kt:149-155`) returns the
    pushed bundle when one is held and unexpired, and **otherwise calls the
    fallback unconditionally**.
  - `BackendRuntimeSource.resolve()` (`RuntimeSource.kt:193`) does
    `check(code == HTTP_OK)` — any non-200 throws, with no retry and no
    distinguishing of 401 from a network error.
  So under a tier-gated `/gotcha/shell/runtime/latest` that answers 401 to an
  anonymous caller, the failure is: no pushed bundle (fresh install, TTL
  expired, or Gotcha never offered) → fallback → 401 → **install fails hard**.
  `BackendRuntimeSource.resolve()` (`RuntimeSource.kt:193`) is the line that
  throws.
  Recommended and adopted:
  - The endpoint keeps its tier gate and returns **401** to a caller with no
    session. It does not mint anonymous tokens and does not serve metadata
    anonymously.
  - Gotcha is the only issuer. It must offer the bundle over Binder
    (`offerRuntime`) *before* the companion starts installing, and re-offer on
    a failed or expired download.
  - The companion's direct fallback stays as a code path but is expected to
    fail closed; installation is a Gotcha-driven step, not a lazy side effect
    of the first spawn (`docs/licensing.md:98-101` says the same).
  - The 10-minute pushed TTL (`RuntimeSource.kt:166`) is shorter than a slow
    first-use install on a metered connection. Gotcha must re-offer rather
    than assume one push covers the install.
  - Optional, only after the runtime repository is public (OQ5): the compiled
    `DEFAULT_BASE_URL` fallback becomes reachable and the anonymous path then
    genuinely works. Do not enable it as a workaround before that.
  This is a **Gotcha + plan** change on the call-site side; the companion
  needs no edit for the decision itself.
- **OQ5 — Is the exact runtime release/source publicly available?** The local
  policy still records private source (`docs/licensing.md:22`, `:61`); this
  revision has not checked remote visibility/assets. Exact future anonymous
  reads: `curl --fail --silent --show-error https://api.github.com/repos/samosa-ai-com/gotcha-proot-dist`
  (must report `private: false`) and
  `curl --fail --silent --show-error https://api.github.com/repos/samosa-ai-com/gotcha-proot-dist/releases/tags/5.1.107.91-1`.
  Verify the proposed archive name, size/digest, tag commit, build script and
  source/submodule pins against `Proot.kt:72`. Read archive `SOURCE.txt` and
  `licenses/` in an approved workspace, then follow its public source pointer
  without credentials. A 404 means unavailable/private/unknown, never compliance.
  Ask the release owner to supply the source-to-binary mapping if not evidenced.
  No build may leave the organisation until this gate passes, including testers.

## Out of scope

Production code in this change; live deployment/restart; secret access;
commits in sibling repositories; new runtime licensing; Binder/AIDL/version
changes; shared UID, new companion permissions/exports; targetSdk changes;
Public APK mirrors; Range/resume, multi-VPS caches and release
administration; changes to signature/caller checks; changing licences.
