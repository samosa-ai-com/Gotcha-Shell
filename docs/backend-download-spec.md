# Backend spec: Pro-only download of Gotcha Shell

For whoever owns the Samosa backend (`AIR-Gotcha`, `air-auth-manager`).
Written 2026-11-14; revised after `84d7b69` and merge `0688887`.
This is the proposed AIR contract, not evidence of a deployed endpoint (OQ1).
Implementation order, skeletons and verification: [shell-download-plan.md](shell-download-plan.md).

## Shared conventions for the two artefacts

This section is normative for both this APK spec and
[the runtime spec](air-backend-requirement.md). Keep the separate wire shapes:
the companion already parses string-only `{version, url, sha256}` at
`app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt:217`, whereas the
planned APK client needs size and expiry fields. Do not add numeric fields to
the runtime answer or copy its capability-only authorization onto the APK.

| Artefact / operation | Canonical route | Authorization | Success shape |
|---|---|---|---|
| APK issue | `GET /gotcha/shell/release` | Samosa session + current tier | five fields below |
| APK serve | `GET /gotcha/shell/download/{token}` | session + token bound to same user + current tier | APK bytes |
| Runtime issue | `GET /gotcha/shell/runtime/latest` | Samosa session + current tier | exactly `{version, url, sha256}`, all strings |
| Runtime serve | `GET /gotcha/shell/runtime/{token}` | opaque token; fresh account/tier of stored subject; no session required | gzip archive bytes |

**Prefix resolution:** all four canonical routes use `/gotcha/shell`, with no
`/v1`. This revises the earlier, planned APK paths to match the companion's
compiled `LATEST_PATH` (`RuntimeSource.kt:80`) without changing production
code. Do not implement redirects or aliases from the old `/v1/gotcha/shell/*`.
Explicitly reserve that retired subtree with 404 (all methods) before the hub
proxy; otherwise it could still be forwarded upstream. OQ1 established
that no deployed consumer depends on those previously planned APK paths.

**Route order:** declare `/runtime/latest` before `/runtime/{token}` in the
new `AIR/air-auth-manager/routes/shell_routes.py`, then register that router
before `proxy_routes.router` in `AIR/air-auth-manager/main.py`. FastAPI's ordered
matching means a dynamic token route placed first would consume `latest` as a
token. For `/v1` routes the first matching catch-all would proxy the request;
source explicitly warns about this at `AIR/air-auth-manager/main.py:521` and
`:535`, with the catch-all declared at `routes/proxy_routes.py:563` and
registered at `main.py:536`. The root `/gotcha/*` family cannot match that
`/v1/{path:path}` pattern at all: it needs its own router, not a proxy exception.
Install early method guards for canonical paths (405, `Allow: GET`), and the
retired-path 404 guard. Test route selection against a trap proxy; do not rely
on a path-only GET partial match to reject another method.

**Common mechanics (planned):** AIR-only URLs/bytes, opaque random tokens,
Redis `SET NX EX 3600`, reusable without TTL extension, separate artefact
namespaces, verified disk cache, no redirects to clients, no token/URL/credential
logging, no-store/no-referrer including errors, 405 for non-GET, 416 for
Range/If-Range, existing account codes and `SHELL_NOT_IN_PLAN`. Use the error
table below for BOTH artefacts: `SHELL_DOWNLOAD_INVALID` and
`SHELL_RELEASE_UNAVAILABLE` also cover runtime failures. No separate runtime
error-code vocabulary. Settings and rate keys remain separate by artefact.

**Runtime auth exception is explicit:** issuance stays session/tier-gated.
Only the runtime byte route accepts the capability alone because the companion
has no session (`ShellService.kt:48`, `RuntimeSource.kt:82`). Its token record
binds an authorizing subject and version, not the identity of whoever possesses
the URL. Re-read that stored user's account/tier on every request. A stolen
runtime token can be replayed until expiry; never claim wrong-user detection
without a session. No JWT or GitHub token is passed over Binder. The uncredentialed
metadata fallback receives 401; that is decided (OQ4), not a reason to make
issuance anonymous.

## What is needed

Two APK GET endpoints in the four-route family above. Gotcha asks AIR for a temporary link when an eligible
user taps "Enable Linux shell". AIR issues its own opaque token, then serves
the APK bytes from a VPS disk cache. GitHub remains the origin of record in
the private repository `samosa-ai-com/Gotcha-Shell`. No GitHub URL or credential
leaves AIR. The companion (`com.gotcha.shell`) gets no entitlement code.
This is download-only gating, deliberately without a runtime licence.
The root licence is now proprietary and only `libshellspawn.so` ships as native
code; PRoot/loader/talloc/libandroid-shmem are a second download
(`docs/licensing.md:11`, `:51`; `app/build.gradle.kts:158`;
`.github/workflows/release.yml:193`). The APK and checksum filenames are still
produced by `.github/workflows/release.yml:222`.

**Hard distribution gate:** no build that downloads the runtime may leave the
organisation, testers included, until `samosa-ai-com/gotcha-proot-dist` and its
corresponding source are public and reachable (`docs/licensing.md:61`). A token
or cache is not a source offer. Current public visibility is unverified (OQ5);
do not state compliance is satisfied while the repository is private.

## Auth and ownership

Implement both APK endpoints in `AIR-Gotcha/air-auth-manager/routes/shell_routes.py`,
registered before `routes.proxy_routes` in `air-auth-manager/main.py`.
Both APK endpoints require `Authorization: Bearer <Samosa session JWT>`, using
`dependencies.get_current_user`, and a fresh database tier/account check.
The download token is an additional capability, not a replacement session.
Use the auth-manager user id, not the gateway user id.

**Public routing is confirmed (OQ1): auth-manager serves `api.samosa-ai.com`.** Gotcha's
`Gotcha/app/src/main/java/com/gotcha/auth/SamosaAuthApi.kt:129` calls `/me`, not `/v1/me`. Auth-manager implements it
at `routes/user_routes.py:127`; its main registers it at `main.py:519`.
Gateway `server/api/router.py:12`, `server/api/v1/router.py:11` and
`server/api/v1/me.py:29` instead implement `/v1/me` with `user_api_key_auth`
(`server/core/auth.py:574`), which refuses session JWTs.

There is no evidenced air-proxy → auth-manager `/me` bridge. The checked-in
`VPS_MIGRATION_PLAN.md:222` says the tunnel goes directly to auth-manager
`:11734`, which then proxies unmatched `/v1/*` to air-proxy `:11732`
(`air-auth-manager/routes/proxy_routes.py:563`). The Tailscale-only host
binding in `compose.vps.yml:99` does not prevent cloudflared on `air_net`
from reaching the container. The remotely managed ingress is not declared
in that Compose file. Verify the live path before rollout; do not claim
that a session JWT works on air-proxy, add JWT parsing there, or expose
`:11734` publicly to work around missing evidence.

## Issue endpoint

`GET /gotcha/shell/release`

- **Auth:** the session dependency above. Missing/invalid/expired/revoked
  sessions and erased users: 401. Banned/deactivated users: existing 403 codes.
- **Plan check:** `SHELL_ALLOWED_TIERS`, comma-separated, default
  `pro,influencer`. `premium` and `free` are excluded by default. Read the
  user's current `User.tier` server-side; never use a client-supplied tier.
- **Rate limit:** six authenticated issue requests per user per rolling
  counter window of 3,600 seconds, starting with the first request.
- **Headers:** `Cache-Control: private, no-store`, `Referrer-Policy: no-referrer`.

### Success: 200

```json
{
  "version": "0.2.0",
  "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  "size_bytes": 12345678,
  "download_path": "/gotcha/shell/download/<opaque-token>",
  "expires_in_seconds": 3600
}
```

| Field | Source |
|---|---|
| `version` | latest stable release tag without its leading `v` |
| `sha256` | validated first field of `Gotcha-Shell.apk.sha256` |
| `size_bytes` | positive `size` of `Gotcha-Shell.apk`, capped at 256 MiB |
| `download_path` | AIR-owned relative path, resolved against the same configured Samosa origin |
| `expires_in_seconds` | 3,600 seconds from Redis insertion; never extended on use |

Mint with `secrets.token_urlsafe(32)`, not JWT. Redis key
`shell:download:v1:<sha256-of-token>` stores `{kind: "apk", user_id, version, release_id,
asset_id, sha256, size_bytes, issued_at}` as JSON with `SET NX EX 3600`.
The token is reusable during that hour for retries; every APK GET authenticates
the session, compares user ids and rechecks account/tier. A new release does
not change an existing token's pinned asset. Never substitute latest bytes.

## Serve endpoint

`GET /gotcha/shell/download/{token}`

After validation, return 200 with APK bytes, `Content-Type:
application/vnd.android.package-archive`, exact `Content-Length`,
`Content-Disposition: attachment; filename="Gotcha-Shell.apk"`,
`Cache-Control: private, no-store`, `Referrer-Policy: no-referrer`,
`X-Content-Type-Options: nosniff`, and `Accept-Ranges: none`.
No HTTP redirect is returned to Gotcha. Reject HEAD and other methods with
405 before a generic proxy can handle them. Reject Range (including
If-Range) with 416; the client restarts a failed transfer from byte zero.
Expired, malformed, absent or wrong-user tokens have the same 404 response.
Do not consume the token or refresh its TTL. Expiry/downgrade after streaming
starts does not interrupt that transfer; every new request is checked again.

### Shared errors (all four endpoints where applicable)

| Status | Body | When |
|---|---|---|
| 401 | existing session error; missing bearer normalized to 401 | no valid session on an authenticated route; revoked session or erased account (including stored runtime subject) |
| 403 | `{"detail":{"code":"SHELL_NOT_IN_PLAN","message":"…"}}` | current tier not allowed, including downgrade after issue |
| 403 | existing `ACCOUNT_BANNED`, `ACCOUNT_DEACTIVATED` | account state |
| 404 | `{"detail":{"code":"SHELL_DOWNLOAD_INVALID","message":"…"}}` | token absent, expired, malformed, wrong artefact, or APK token belongs to another session user |
| 405 | `{"detail":"Method Not Allowed"}` with `Allow: GET` | HEAD or any non-GET method |
| 416 | `{"detail":{"code":"SHELL_RANGE_UNSUPPORTED","message":"…"}}` | Range or If-Range request |
| 429 | `{"detail":"Shell download rate limit exceeded"}` with `Retry-After` | per-user issue or serve limit |
| 503 | `{"detail":{"code":"SHELL_RELEASE_UNAVAILABLE","message":"…"}}` | disabled, Redis/DB unavailable, GitHub failure on miss, missing assets, corrupt metadata/file, cache lock timeout or disk full |

For the session routes, auth/account failures precede token/tier errors; APK
user binding precedes the tier check. Runtime serve first checks the disable
switch, then token, then stored subject account/tier; no session dependency.
Non-GET rejection precedes auth. On session routes the disable check is after
session authentication but before any cache use. Recheck subject/tier and token
after a slow cache fill, before headers. A failure after 200
headers truncates the stream; it cannot become a JSON 503.

## GitHub origin and VPS cache

1. Fetch `/repos/samosa-ai-com/Gotcha-Shell/releases/latest` from GitHub's API.
   Require a non-draft, non-prerelease tag and exactly the two named assets.
2. Fetch the checksum asset; validate exactly 64 hex digits and the APK
   filename. Cache validated metadata in Redis `shell:release:v1:latest`
   for 600 seconds. Do not extend stale metadata when GitHub is unavailable.
3. On a disk miss, fetch the pinned asset id using `Accept:
   application/octet-stream`. Accept a direct 200 body or follow GitHub's
   HTTPS asset redirect internally. Strip Authorization on the redirected
   request. Permit only approved GitHub asset hosts; cap redirects at three.
4. Write to a unique `.part` file on the same filesystem. Verify exact size
   and SHA-256, fsync, then atomically rename to `<sha256>.apk`. Never expose
   partial files. Stream the verified local file in bounded chunks.

Default `SHELL_CACHE_DIR=/var/lib/air-gotcha/shell-apks`, mapped by the existing
parent mount to `/srv/samosa/data/air-gotcha/app-var/shell-apks`
(`AIR/compose.vps.yml:113`). Runtime has a separate directory/quota in its spec.
Per-digest OS file locks coordinate workers on this one VPS. Wait at most
60 seconds; return 503 if still busy. Limit the cache to 2 GiB including
partial files; reserve space before filling. Evict least-recently-used
verified files under the global cache lock; a token can refill its pinned
asset after eviction. A cached verified APK remains usable during a GitHub
outage if its token is valid. Metadata misses and APK misses fail closed.

## Settings, limits and logging

| Setting | Value / purpose |
|---|---|
| `GOTCHA_SHELL_GITHUB_TOKEN` | env-provided read-only contents token scoped solely to `samosa-ai-com/Gotcha-Shell`; unset/blank disables both APK endpoints, even warm cache |
| `SHELL_DOWNLOAD_ENABLED` | `false` by default; explicit rollout/disable switch |
| `SHELL_ALLOWED_TIERS` | `pro,influencer`; empty configured list allows nobody |
| `SHELL_CACHE_DIR` | `/var/lib/air-gotcha/shell-apks` |
| `SHELL_CACHE_MAX_BYTES` | `2147483648` |
| `SHELL_MAX_APK_BYTES` | `268435456` |
| `SHELL_ISSUE_LIMIT_PER_HOUR` | `6` |
| `SHELL_SERVE_LIMIT_PER_HOUR` | `20`; retries count |
| `AUTH_MANAGER_REDIS_URL` | existing auth Redis connection; do not use gateway Redis implicitly |

A fine-grained PAT or GitHub App installation token must be read-only and
repo-scoped. Never return or log it. Rate counters use
`shell:rate:v1:issue:<user_id>` and `shell:rate:v1:serve:<user_id>` with atomic
increment/first-write expiry, TTL 3,600; Redis failure returns 503 in all modes.
Log user id, version, event and status only. Never log the download token,
request/response body containing it, raw download path, GitHub token, signed
origin URL, Authorization header, or exception text that contains URLs.
This applies to access logs, CDN logs, traces and Android debug HTTP logs too.

## What Gotcha does with the answer

1. Use the same Samosa session as `/me` for issue and serve. Keep the token in
   memory only; never use an external browser or a public download manager.
2. Validate the relative path and same HTTPS origin. Download immediately
   into private cache using a dedicated HTTP client without URL/body logging
   or redirects. Retry from zero with the same token while valid; issue a
   fresh token on 404. Handle 401 through existing refresh/sign-in handling.
3. Reject size or SHA-256 mismatch. Reject wrong package, versionName,
   downgrade versionCode or signing certificate. Trust Gotcha's release
   signing identity, never a certificate returned by the endpoint.
4. Hand the verified file to Android's user-confirmed installer. Clean up
   partial files on cancellation, failure, or insufficient phone storage.

## Tests worth having

- Pro/influencer: issue 200 with all five fields; free/premium: 403
  `SHELL_NOT_IN_PLAN`; configured premium: 200.
- Missing session: 401; banned/deactivated: their existing 403 codes.
- Invalid/expired/wrong-user token: 404; reuse before expiry: 200;
  downgrade between issue and serve: 403.
- HEAD/POST: 405; Range/If-Range: 416; exceeded limits: 429.
- Disabled/unset token, Redis outage, missing release/assets, bad checksum,
  disk full, upstream failure on miss: 503. Warm pinned cache + GitHub down: 200.
- Direct GitHub 200 and internal redirect both produce bytes through AIR.
- Concurrent fills produce one verified file; partial transfers never install.
- Tokens, origin signed URLs and credentials never appear in any captured logs.

## Not yet known

OQ1 — RESOLVED: owner confirms auth-manager serves `api.samosa-ai.com`. Still
record the tunnel's Public Hostname and path expression, and confirm no consumer
of the retired APK paths remains (`AIR/air-auth-manager/main.py:518-536`).
OQ2: partly answered for the companion: `backendBaseUrl` defaults to
`https://api.samosa-ai.com` and feeds debug/release `BACKEND_BASE_URL`
(`app/build.gradle.kts:35`, `:106`, `:118`); actual build overrides and Gotcha's
separate `SAMOSA_API_URL` still need verification.
OQ3 — RESOLVED: download-only gating. The runtime gate
(`docs/plan.md:173`, `Gotcha/app/src/main/java/com/gotcha/tools/ShellEntitlement.kt:59`)
is removed in Gotcha; the tier is checked at issue and on every serve.
OQ4 — RESOLVED: the companion's unauthenticated metadata fallback gets 401.
Gotcha is the only issuer and pushes the bundle over Binder
(`RuntimeSource.kt:82`, `ShellService.kt:48`). No anonymous issuance.
OQ5: public source availability and exact runtime release contents before
external distribution (`docs/licensing.md:61`).
Exact reads and stop conditions are in [the plan](shell-download-plan.md).
