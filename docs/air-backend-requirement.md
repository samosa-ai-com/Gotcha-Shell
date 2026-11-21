# Backend requirement: the Linux runtime download

For whoever owns `AIR-Gotcha`, `air-auth-manager`. Revised after `84d7b69`.
This is the proposed backend contract; the companion implementation is present
(`app/src/main/java/com/gotcha/shell/runtime/RuntimeSource.kt:171`), but the live
backend/ingress was unverified here; the owner has since confirmed auth-manager
serves `api.samosa-ai.com` (OQ1 resolved). No production code changes here.

Keep this document separate from the APK contract. The
[shared conventions](backend-download-spec.md#shared-conventions-for-the-two-artefacts)
in `backend-download-spec.md` are authoritative for route ownership, method
handling, errors, security and logging. This file supplies the runtime-specific
wire shape, capability authorization, origin, cache and limits. Implementation
sequence and open questions: [shell-download-plan.md](shell-download-plan.md).

## What the phone needs, and from whom

**The endpoints Gotcha and the companion call, at a glance.** This is the whole
surface; nothing else below is a new route.

| # | Route | Called by | Auth | Answers |
|---|---|---|---|---|
| 1 | `GET /gotcha/shell/runtime/latest` | **Gotcha**, on the account's session | bearer session + tier | `{version, url, sha256}`, all strings |
| 2 | `GET /gotcha/shell/runtime/{token}` | **the companion**, holding only the token | none; the token is the capability | the gzip bundle bytes |

Route 1 is the only one Gotcha itself calls
(`Gotcha/app/src/main/java/com/gotcha/auth/SamosaAuthApi.kt`, `@GET("gotcha/shell/runtime/latest")`).
Route 2 is opaque: Gotcha hands its URL straight on and never parses it. Both
are relative to `SAMOSA_API_URL`, which Gotcha already builds in from
`BuildConfig`; no new base URL or hostname is required.

The APK delivery routes (`/gotcha/shell/release`, `/gotcha/shell/download/{token}`)
are a separate, pre-existing flow described in
[backend-download-spec.md](backend-download-spec.md). This document does not
change them.

The runtime contains PRoot, its loader, talloc and libandroid-shmem; those
binaries do not ship in the proprietary APK under the repository's licensing
boundary (`docs/licensing.md:11`, `:51`; `app/build.gradle.kts:158`). The
release workflow rejects the four libraries and requires only `libshellspawn.so`
as native code (`.github/workflows/release.yml:193`). Runtime notices and
`SOURCE.txt` travel with the runtime (`docs/licensing.md:55`).

**Hard release gate:** no build that downloads the bundle may leave the
organisation, testers included, until `samosa-ai-com/gotcha-proot-dist` is public
and recipients can reach the corresponding source on the same day
(`docs/licensing.md:61`). Public visibility/source completeness has not been
verified in this revision: OQ5 blocks external distribution. AIR caching or a
temporary URL does not satisfy this gate while the source repository is private.

The supported planned delivery path is:

```text
Gotcha session -> GET /gotcha/shell/runtime/latest -> AIR checks account/tier
AIR -> {version, url, sha256} -> Gotcha.offerRuntime(version, url, sha256)
Gotcha -> installRuntime(callback) -> companion GET url (capability only)
AIR -> stored-subject account/tier check -> verified disk cache -> gzip bytes
companion -> metadata equals compiled pin -> bytes equal compiled pin -> install
```

The existing service already has `offerRuntime` and `installRuntime`, and
reports interface **6**, not 3 (`ShellService.kt:230`, `:254`, `:376`). Use those
methods; do not change Binder for this backend work. The version and digest
checks run before download, and the digest is checked again on the archive
(`ProotInstaller.kt:61`, `:64`, `:86`; runtime filenames below abbreviate
`app/src/main/java/com/gotcha/shell/runtime/`).

**Actual fallback versus proposed policy:** the companion also calls the
metadata endpoint directly without Authorization when no pushed source is usable
(`ShellService.kt:48`; `RuntimeSource.kt:82`, `:173`, `:188`). This conflicts
with session-gated issuance. The deterministic fail-closed answer is **401**;
no public token minting and no session copied into the companion. **OQ4 is
resolved (owner, 2026-11-21):** pushed delivery is required and the anonymous
fallback is expected to fail closed. Gotcha must offer the bundle over Binder
before the companion installs, and re-offer when the pushed answer expires
(10-minute TTL) or a download fails.
`docs/licensing.md` now records the anonymous fallback as existing but
non-functional while the route is gated. Its public-source release gate and pin
rule remain binding. Becoming public does not automatically change the configured
backend fallback into a GitHub source (`RuntimeSource.kt:89`, `ShellService.kt:49`).

## Request

`GET /gotcha/shell/runtime/latest`

- **Auth:** `dependencies.get_current_user` in auth-manager, with missing bearer
  normalized to 401, as for APK issue. This dependency verifies JWT and loads
  user/account state (`AIR/air-auth-manager/dependencies.py:51`). Fresh `User.tier`
  must be in `SHELL_ALLOWED_TIERS` (planned default `pro,influencer`).
- **Parameters:** none. Do not let a caller choose a URL, user id, tier or asset.
- **Version selection:** despite the compatibility name `latest`, use the
  configured **supported pin**, not GitHub's moving `/releases/latest`. Set
  `SHELL_RUNTIME_VERSION=5.1.107.91-1` and `SHELL_RUNTIME_SHA256` to the value
  in `Proot.kt:72` and `:73`. Resolve that exact tag. Retain its asset forever
  while its APK is supported; never replace bytes under a tag/version.
- **Rate limit:** 12 authenticated requests per subject per 3,600-second
  first-request counter window, separate from APK limits. Count failed eligible
  requests as well; do not mint unlimited grants on retries.
- **Headers:** `Cache-Control: private, no-store`, `Referrer-Policy: no-referrer`.

**Version-skew rule:** the current no-parameter endpoint supports one pin only.
Do not advance its configured pin while supported clients require the old one.
An old token always keeps its old bytes, but that alone does not let an old APK
obtain a fresh token after a pin change. Before a second supported pin, define
version negotiation and update Gotcha in a separate contract revision; until
then freeze the configured pin. A mismatch fails installation; never weaken the
compiled check to make rollout succeed (`ProotInstaller.kt:61`, `:64`).

## Success: 200

```json
{
  "version": "5.1.107.91-1",
  "url": "https://api.samosa-ai.com/gotcha/shell/runtime/<opaque-token>",
  "sha256": "d68b054711b30eda10fa232de4597838a8a790a3274e1008b9af21bba6da459e"
}
```

Exactly these three string fields. No numeric size/expiry fields and no debugging
extras. `RuntimeSource.kt:217` consumes these keys through the string-only parser
(`JsonStrings.kt:35`). The URL is absolute because `RuntimeBundle` validates and
passes it directly to the downloader (`RuntimeSource.kt:17`; `ProotInstaller.kt:73`).
The planned APK response remains different by design; do not unify the serializers.

| Field | Meaning |
|---|---|
| `version` | exact configured runtime tag; must match `Proot.PINNED_VERSION` |
| `sha256` | exact archive digest; must equal `Proot.PINNED_SHA256` compiled into the signed APK; backend configuration never replaces this authority |
| `url` | `SHELL_PUBLIC_ORIGIN` + `/gotcha/shell/runtime/` + random token; HTTPS, AIR-owned, no redirects |

`SHELL_PUBLIC_ORIGIN` defaults to `https://api.samosa-ai.com`; validate it as an
HTTPS origin with no credentials/path/query/fragment. Do not derive it from
Host or Forwarded headers. Confirm it agrees with both clients (OQ2). Only
AIR-owned URLs are allowed by this contract: the earlier option to return a
GitHub signed URL is withdrawn. GitHub redirects may be followed inside AIR
with Authorization stripped, as in the shared APK origin rules.

The server token lasts **3,600 seconds**. The companion separately expires its
in-memory pushed source after **10 minutes** (`RuntimeSource.kt:166`) and clears
it on a download exception (`ProotInstaller.kt:81`). These are different clocks;
use never extends the Redis TTL. Gotcha must reissue/re-offer immediately before
each install retry. A fallback after clear still receives 401 until Gotcha
supplies a new source; there is no automatic authenticated retry in the companion.

## Serve endpoint

`GET /gotcha/shell/runtime/{token}`

Register literal `/runtime/latest` before this dynamic route. Both belong to
the root `/gotcha/shell` family, outside the hub's `/v1/{path:path}` catch-all
(`AIR/air-auth-manager/routes/proxy_routes.py:563`). Use the shared method guards
and register the router before that catch-all (`AIR/air-auth-manager/main.py:536`).

- Require a valid runtime capability; **do not require `get_current_user` here**.
  The companion's download carries no Authorization (`Download.kt:30`).
- The record stores the hub user id that authorized issuance. Load that subject
  afresh from the auth DB and recheck existence, banned/disabled status and
  current tier; repeat after a slow cache fill. Erased/missing subject: 401;
  banned/disabled: existing 403 code; downgraded: 403 `SHELL_NOT_IN_PLAN`.
- Possession authorizes retrieval on behalf of the stored subject. It does NOT
  prove holder identity, device binding or session validity. Logout alone is
  not runtime-capability revocation; expiry/account/tier changes are enforced.
  APK serve still requires a matching session. Never merge token namespaces.
- Return 200 `application/gzip`, exact `Content-Length`,
  `Content-Disposition: attachment; filename="gotcha-proot-5.1.107.91-1-arm64-v8a.tar.gz"`
  (use the validated pinned version), `Cache-Control: private, no-store`,
  `Referrer-Policy: no-referrer`, `X-Content-Type-Options: nosniff`,
  `Accept-Ranges: none`. No Location or upstream URL.
- Reuse allowed until expiry; no TTL refresh, no consumption. HEAD/other methods:
  405 `Allow: GET`; Range or If-Range: 416, never partial 206.
- Expiry/downgrade after headers need not interrupt an in-flight transfer;
  a new GET rechecks. A partial transfer is discarded and retried from zero.

## Token, origin and cache

These are new implementation requirements, not claims about a running service.

| Resource | Exact setting / key / rule |
|---|---|
| Token | `shell:runtime:download:v1:<sha256-of-token>`; `secrets.token_urlsafe(32)`; `SET NX EX 3600` |
| Stored JSON | `{kind: "runtime", user_id, version, release_id, asset_id, sha256, size_bytes, issued_at}`; same strict types as APK grant, `size_bytes` server-only |
| Metadata | `shell:runtime:release:v1:<version>`; validated exact-tag pin, TTL 600 |
| Rate keys | `shell:runtime:rate:v1:issue:<user_id>` (12/hour), `shell:runtime:rate:v1:serve:<user_id>` (40/hour); atomic increment/first expiry 3600 |
| GitHub repository | fixed `samosa-ai-com/gotcha-proot-dist`; never selected by request |
| Exact release API | `/repos/samosa-ai-com/gotcha-proot-dist/releases/tags/5.1.107.91-1` for the current configured pin |
| Archive name | proposed `gotcha-proot-<version>-arm64-v8a.tar.gz`; confirm exact published asset/tag in OQ5 before enabling; do not guess a different asset |
| Digest | server config must equal approved APK pin; hash fetched bytes against it; no checksum-asset filename is assumed |
| Cache | `SHELL_RUNTIME_CACHE_DIR=/var/lib/air-gotcha/shell-runtime`; `<sha256>.tar.gz` plus unique partials and locks |
| Host path | `/srv/samosa/data/air-gotcha/app-var/shell-runtime`, using existing parent mount (`AIR/compose.vps.yml:113`) |
| Limits | `SHELL_RUNTIME_CACHE_MAX_BYTES=67108864` (64 MiB), `SHELL_RUNTIME_MAX_BYTES=4194304` (4 MiB), separate from APK quota |
| Enable | `SHELL_RUNTIME_DOWNLOAD_ENABLED=false` by default; independent of APK switch |
| Credential | `GOTCHA_RUNTIME_GITHUB_TOKEN`, read-only contents access scoped solely to `samosa-ai-com/gotcha-proot-dist`; unset/blank -> 503, even warm cache |
| Other settings | `SHELL_RUNTIME_ISSUE_LIMIT_PER_HOUR=12`, `SHELL_RUNTIME_SERVE_LIMIT_PER_HOUR=40`; existing `AUTH_MANAGER_REDIS_URL` |

Use the same verified-fill/locks/fsync/atomic-rename/active-fd eviction rules as
the APK, with separate paths, quota and error translation. Metadata failure or
cache miss plus GitHub down: 503. Valid grant plus verified disk hit: 200 during
upstream outage, unless disabled/account disallowed. Never stream unverified
origin bytes. Delete failed partials; disk full/concurrent fill timeout: 503.
Origin connects in 10s, per-read 30s, total fill deadline 300s; lock wait 60s.
Do not extract the runtime on AIR for serving; archive safety remains the
companion's job (`ProotInstaller.kt:128`). Validate size using GitHub metadata
and actual byte count, even though size is not sent in the JSON response.

## Errors

Shared codes and bodies come from
[the family error table](backend-download-spec.md#shared-errors-all-four-endpoints-where-applicable).

| Status | Code / body | Runtime-specific meaning |
|---|---|---|
| 401 | existing session error / `{"detail":"User no longer exists"}` | issue lacks valid session (including companion fallback), or capability subject erased/missing |
| 403 | `SHELL_NOT_IN_PLAN`, `ACCOUNT_BANNED`, `ACCOUNT_DEACTIVATED` | current subject state, including change since issue |
| 404 | `SHELL_DOWNLOAD_INVALID` | missing/expired/malformed/wrong-artefact token; no claim of wrong-holder detection |
| 405 | `{"detail":"Method Not Allowed"}` + `Allow: GET` | non-GET |
| 416 | `SHELL_RANGE_UNSUPPORTED` | Range/If-Range |
| 429 | `{"detail":"Shell download rate limit exceeded"}` + `Retry-After` | separate runtime issue/serve counter exceeded |
| 503 | `SHELL_RELEASE_UNAVAILABLE` | disabled, missing credential, origin/cache/Redis/DB failure, unsupported configured pin |

For coded errors use `{"detail":{"code":"CODE","message":"…"}}`.
Runtime serve order: method -> disable -> token -> stored subject -> tier ->
rate -> Range -> cache -> token/subject/tier recheck -> stream. Issue uses
session -> disable -> fresh account/tier -> rate -> metadata -> mint.
Do not return JWT-shaped 401 just because the runtime downloader has no bearer.
Any non-200 fails the companion download (`Download.kt:42`); error messages must
never include URLs/tokens. A post-header read failure truncates bytes, not JSON.

## Secrets and logging

Apply the shared logging ban to runtime metadata bodies, `/runtime/{token}`
paths, upstream signed URLs, credentials, trace attributes and Android logs.
Redact before formatting; log only user id, version, event and status. A runtime
URL is a bearer capability even though the companion stores no session. Do not
print it while diagnosing `offerRuntime`. Never use the APK GitHub credential
for the runtime repository or broaden either credential to both repositories.

## Client-side rules the backend does not replace

- Pin equality before fetch and hash equality before unpack are implemented in
  `ProotInstaller.kt:61`, `:86`; the backend cannot rotate the compiled pin.
- Archive cap 4 MiB, expanded cap 16 MiB, bounded extraction in
  `ProotInstaller.kt:235`; HTTPS checks in `Download.kt:77-84`.
- Pushed URL cache is 10 minutes (`RuntimeSource.kt:166`), not the server TTL.
- Interface 6 integration in Gotcha is a separate prerequisite described by
  `docs/gotcha-changes.md:10`, `:62`, `:85`; do not add companion credentials,
  runtime licence checks, Binder methods, permissions, or exported components.

## Tests worth having

- Literal `/runtime/latest` selects issue, not token; canonical APK/runtime
  routes never enter proxy; retired `/v1/gotcha/shell/*` -> 404.
- Session issue: pro/influencer 200 (three strings), free/premium 403;
  unauthenticated companion lookup 401, not 200 or a hung request.
- Serve: valid token and no Authorization 200; stored-user downgrade 403;
  erased subject 401; stolen token demonstrates possession semantics, not a
  fictitious wrong-user comparison. APK token on runtime route -> 404 and vice versa.
- Reuse 200 without TTL extension; expiry 404; HEAD 405; Range 416; limits 429;
  missing credential/disabled with warm cache 503; Redis/DB unavailable 503.
- Version/digest mismatch never installs on companion; current configured pin
  stays fixed when GitHub latest changes; old tokens stay pinned.
- Corrupt/partial archive, disk full, concurrent fill, GitHub outage on miss,
  log-redaction and runtime/APK cache isolation: same cases as the APK plan.

## Open questions and scope

OQ1 RESOLVED (auth-manager serves `api.samosa-ai.com`; record the tunnel rule),
OQ2 actual build origins (companion default now known), OQ3 RESOLVED
(download-only gating; the Gotcha runtime gate is removed), OQ4 RESOLVED
(pushed delivery required; anonymous fallback 401), OQ5 public
source/release-asset verification. Exact reads are in the plan's Open questions.
Do not enable external distribution until OQ5 is cleared. This spec changes
neither the companion pin nor the repository's licensing policy
(`docs/licensing.md:61`, `:96`).
