# Backend requirement: the Linux runtime download

For whoever owns the Samosa backend (`AIR-Gotcha`, `air-auth-manager`).
Written 2026-11-20. **Documentation only.** Nothing here is a change to the
AIR repository and nothing here is built yet; the AIR side is that owner's
decision.

The companion APK endpoint is specified separately in
[backend-download-spec.md](backend-download-spec.md). This file covers the
smaller second artifact: the Linux runtime that Gotcha Shell downloads after
it is installed. Why it is separate from the APK, and why it must not be in
the APK, is in [licensing.md](licensing.md).

## What the phone needs, and from whom

The runtime is PRoot (GPL-2.0), its loader, talloc (LGPL-3.0) and
libandroid-shmem (BSD-3), about 250 KB in total. It lives in the private
repository `samosa-ai-com/gotcha-proot-dist`, which becomes public at release.

While it is private, an app cannot fetch it: a release asset of a private
repository needs a credential, and no GitHub token is put on a phone. So:

- The backend holds a read-only, repo-scoped GitHub token. It never leaves
  the server.
- Gotcha, which holds the user's Samosa session, asks the backend for the
  runtime and receives a temporary download URL.
- Gotcha hands that URL to the companion over Binder. The companion
  downloads the bytes, verifies the SHA-256 compiled into its own APK,
  installs them, and reports progress.
- Gotcha is the normal caller: it has the Samosa session. But **the companion
  also asks this endpoint directly** when nothing was pushed, built with
  `-PbackendBaseUrl=` (default `https://api.samosa-ai.com`). That request is
  unauthenticated, so the endpoint must either serve it or refuse it with a
  4xx the companion can report — it must not hang. The companion holds no
  token either way; the interface stays one-way.

```
Gotcha ──Bearer session──► AIR  GET /gotcha/shell/runtime/latest
                            │  tier check, then read-only GitHub token
                            ▼
                          GitHub private release asset
                            │
AIR ◄───────────────────────┘  { version, url, sha256 }
 │
 └──► Gotcha ──Binder: installRuntime(source, callback)──► Gotcha Shell
                                                             │
                          HTTPS GET url (no auth) ───────────►│
                                                             ▼
                                              sha256 == pin in APK, install,
                                              progress in notification
```

**Not a licence control.** The bundle is GPL software and becomes public at
release; anyone may have it then. The tier check below is the same delivery
gate the companion APK already goes through, because the private thing is the
repository, not the software.

## Request

`GET /gotcha/shell/runtime/latest`

- **Auth:** the same session dependency as
  `GET /v1/gotcha/shell/release` (`dependencies.get_current_user`). Missing,
  invalid, expired or revoked sessions and erased users: 401. Banned or
  deactivated accounts keep their existing 403 codes.
- **Tier:** server-side `User.tier` against `SHELL_ALLOWED_TIERS`
  (default `pro,influencer`). The client never supplies a tier. `premium`
  and `free` are refused by default, exactly as for the APK.
- **Parameters:** none. The app does not choose a version; it verifies what
  it is given against its own pin. A future `version` parameter would need a
  defined answer for an unknown version.
- **Rate limit:** suggested 12 authenticated requests per user per rolling
  hour, counted separately from the APK endpoints.
- **Headers:** `Cache-Control: private, no-store`,
  `Referrer-Policy: no-referrer`.

## Success: 200

```json
{
  "version": "5.1.107.91-1",
  "url": "https://<samosa-origin>/gotcha/shell/runtime/<opaque-token>",
  "sha256": "d68b054711b30eda10fa232de4597838a8a790a3274e1008b9af21bba6da459e"
}
```

**Exactly these three keys, every value a JSON string.** The companion's parser
rejects a number where a string is expected, an unknown shape, a duplicate key
and a trailing comma. Extra keys are ignored, so you may add fields for
debugging, but these three must be present and string-typed. There is no
`download_url` and no `size_bytes`: the field is `url`, and the size limit is
the client's own.

| Field | Meaning |
|---|---|
| `version` | `<proot version>-<bundle revision>`, the tag of the release the bytes come from; for example `5.1.107.91-1` |
| `sha256` | SHA-256 of the exact archive, 64 lowercase hex characters. **It must equal `Proot.PINNED_SHA256`, compiled into the companion APK, or the companion refuses the download before fetching a byte.** A different value is an error, never an upgrade. |
| `url` | absolute `https://` URL that returns the bytes with no credential and expires |
| `size_bytes` | **not sent.** The companion caps the body itself (4 MB). |

There is no `expires_in_seconds`: the companion expires a pushed URL after ten
minutes on its own, and a failed download drops it so the next attempt asks
again.

**The temporary URL.** Two shapes are acceptable to the client:

1. An AIR-owned opaque path, resolved against the same configured Samosa
   origin, minted with `secrets.token_urlsafe(32)` and stored in Redis with a
   short TTL. Recommended: bytes stay on the VPS, the URL is short, and the
   GitHub token never appears in any response.
2. A GitHub signed asset URL obtained with the read-only token. Also
   acceptable while the repository is private, and the reason the URL is
   described as "signed". It must be handed over already signed: the phone
   sends no `Authorization` header and follows no authenticated API call.

In both cases the final response after any redirect must be a plain `200`
with the archive bytes. The client requires `https` and sends no credentials.

## Serve endpoint

`GET /gotcha/shell/runtime/{token}` (shape 1 above)

- 200 with the archive, `Content-Type: application/gzip`, exact
  `Content-Length`, `Content-Disposition: attachment; filename="gotcha-proot-<version>-arm64-v8a.tar.gz"`,
  `Cache-Control: private, no-store`, `X-Content-Type-Options: nosniff`.
- The token is reusable until it expires, so a retry costs no new request.
  It is bound to the user it was issued to, and a new release does not change
  what an existing token resolves to.
- Range requests may be refused with 416; the client restarts from zero. A
  200 with the whole body is the simple, correct answer.
- HEAD and other methods: 405 with `Allow: GET`.

## Errors

| Status | Body | When |
|---|---|---|
| 401 | existing session error | no valid session, revoked session, erased account |
| 403 | `{"detail":{"code":"SHELL_NOT_IN_PLAN","message":"…"}}` | current tier not allowed, including a downgrade after issue |
| 403 | existing `ACCOUNT_BANNED`, `ACCOUNT_DEACTIVATED` | account state |
| 404 | `{"detail":{"code":"SHELL_RUNTIME_INVALID","message":"…"}}` | token absent, expired, malformed or issued to another user |
| 405 | `{"detail":"Method Not Allowed"}` with `Allow: GET` | HEAD or any non-GET method |
| 416 | `{"detail":{"code":"SHELL_RANGE_UNSUPPORTED","message":"…"}}` | Range or If-Range |
| 429 | `{"detail":"Shell runtime rate limit exceeded"}` with `Retry-After` | per-user limit |
| 503 | `{"detail":{"code":"SHELL_RUNTIME_UNAVAILABLE","message":"…"}}` | disabled, no token configured, GitHub failure, missing asset, Redis or DB unavailable, disk full |

Auth and account failures come before token and tier errors. User binding
comes before the tier check on serve. Any non-200 is a hard failure on the
phone: the shell stays "not installed" and shows the message; there is no
fallback copy to fall back to, by design.

## Secrets and logging

- The GitHub token is read-only and scoped to `gotcha-proot-dist` alone. It
  is never returned, never logged, and never put in a URL.
- The signed or opaque download URL is a bearer credential for its lifetime.
  Do not log it, do not echo it in an error body, and do not include it in a
  redirect that leaves the Samosa origin unnecessarily. Keep the TTL as short
  as a 250 KB download allows.
- Log the user id, version, event and status only.
- Do not accept a URL from the client. The backend chooses the origin; the
  phone's job is to check the bytes.

## Client-side rules the backend does not need to guarantee

These are the companion's job, and the backend must not assume them away:

- The compiled-in SHA-256 is authoritative. A `sha256` from this endpoint is
  checked for shape (64 hex characters) and then must equal the pin; it never
  replaces it. A compromised backend can refuse service or point at another
  host, but it cannot choose what runs on the phone.
- `https` only, no credentials on the download, a size cap, and a hard
  failure on any status other than 200.
- The bytes are unpacked into a private directory and executed only after
  the hash matches. The download's own progress is shown by the companion;
  Gotcha mirrors it.

## What this does not change

- The AIR repository's code, deployment or ingress. Those are the backend
  owner's calls, and the open questions in
  [backend-download-spec.md](backend-download-spec.md) apply equally here.
- GPL compliance. A temporary URL is delivery, not an offer of source: the
  repository must be public, with the bundle's `SOURCE.txt` resolving, before
  any build that uses it is handed to anyone outside Samosa AI. See
  [licensing.md](licensing.md).
- The Pro check in Gotcha (`ShellEntitlement`) and the rule that the
  companion does no licence check of its own.

## Consequence for the app plan

`docs/implementation-plan-closed-source.md` assumed a public release asset
that the app could fetch lazily on first spawn from a URL constant. With a
private repository that is only true after release. Until then the URL has to
arrive from Gotcha, so the runtime install is a step Gotcha drives, not a
side effect of the first spawn. The compiled-in URL stays as the fallback for
the public repository and for local debug builds.
