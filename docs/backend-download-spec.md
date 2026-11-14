# Backend spec: Pro-only download of Gotcha Shell

For whoever owns the Samosa backend (`AIR-Gotcha`, `air-auth-manager`).
Written 2026-11-14. Nothing here is built yet.

## What is needed

One endpoint. Gotcha calls it when a Pro user taps "Enable Linux shell".
It answers with a temporary download link for the Gotcha Shell APK, which
lives in a private GitHub repository. The link is the only thing that leaves
the server; the GitHub token never does.

Background: Gotcha Shell (`com.gotcha.shell`) is a companion app that gives
Gotcha a Linux shell. It is for Pro subscribers only. Its APK is published
as a release asset in the private repository `samosa-ai-com/Gotcha-Shell`.

## Endpoint

`GET /v1/gotcha/shell/release`

- **Auth:** the normal session JWT (`get_current_user`). Banned, deactivated
  and erased accounts are refused as they are everywhere else.
- **Plan check:** the user's tier must be in a configurable list, default
  `["pro", "influencer"]` (Influencer carries Pro's features). Please make it a setting (for example `SHELL_ALLOWED_TIERS`),
  not a constant, so another tier can be added without a deploy of Gotcha.

### Success: 200

```json
{
  "version": "0.1.0",
  "sha256": "9f2c…64 hex characters",
  "size_bytes": 12345678,
  "download_url": "https://…temporary link…"
}
```

| Field | Source |
|---|---|
| `version` | the release tag without its leading `v` |
| `sha256` | first field of the release asset `Gotcha-Shell.apk.sha256` |
| `size_bytes` | the `size` of the asset `Gotcha-Shell.apk` |
| `download_url` | see "Getting the link" |

### Errors

| Status | Body | When |
|---|---|---|
| 401 | as today | no or invalid session |
| 403 | `{"detail": {"code": "SHELL_NOT_IN_PLAN", "message": "…"}}` | tier not in the allowed list |
| 403 | as today (`ACCOUNT_BANNED`, `ACCOUNT_DEACTIVATED`) | account state |
| 429 | as today | rate limit |
| 503 | `{"detail": {"code": "SHELL_RELEASE_UNAVAILABLE", "message": "…"}}` | GitHub unreachable, no release, or an asset missing |

Gotcha shows a different message for `SHELL_NOT_IN_PLAN` than for the
others, so the code string matters.

## Getting the link

1. **Find the release.** `GET https://api.github.com/repos/samosa-ai-com/Gotcha-Shell/releases/latest`
   with the token. It lists the assets `Gotcha-Shell.apk` and
   `Gotcha-Shell.apk.sha256` with their ids and sizes.
2. **Read the checksum.** Download the `.sha256` asset (a few bytes) and
   take the first whitespace-separated field.
3. **Ask for the APK without following the redirect.**
   `GET https://api.github.com/repos/samosa-ai-com/Gotcha-Shell/releases/assets/{asset_id}`
   with `Accept: application/octet-stream`. GitHub answers 302 with a
   `Location` header: a signed link that needs no token. Return that as
   `download_url`.

GitHub's documentation says the asset call may answer 200 with the file
itself instead of a 302. If that ever happens, answer 503
`SHELL_RELEASE_UNAVAILABLE` and log it; do not relay the file through the
hub without a decision on bandwidth.

## The GitHub token

- A fine-grained personal access token, or a GitHub App installation token,
  limited to the one repository `samosa-ai-com/Gotcha-Shell` with read-only
  access to its contents.
- Supplied as an environment variable (for example
  `GOTCHA_SHELL_GITHUB_TOKEN`). With it unset the endpoint answers 503.
- Never returned, never logged.

## Caching, limits, logging

- **Cache steps 1 and 2** (release metadata and checksum) for about 10
  minutes. They are the same for every user.
- **Do not cache step 3.** The signed link is short-lived; request a fresh
  one per call.
- **Rate limit** per user. A handful of calls per hour is plenty: Gotcha
  calls once per install or update.
- **Log** the user id and version on success. Do not log `download_url`:
  anyone holding it can download the file until it expires.

## What Gotcha does with the answer

Not backend work; here so the contract is clear.

1. Downloads `download_url` straight away.
2. Refuses the file unless its SHA-256 equals `sha256`.
3. Refuses the file unless it is signed with Gotcha's own release key.
4. Hands it to Android's installer, which asks the user to confirm.

So a wrong or tampered file is refused on the phone. The endpoint's job is
only to keep the file away from accounts without the plan.

## Not yet known

- **How long GitHub's signed link stays valid.** The documentation does not
  say. The repository has no release yet, so it has not been measured. A few
  minutes is enough for Gotcha; please note the `Location` URL's expiry
  parameter once the first release exists.

## Tests worth having

- `pro` and `influencer` accounts get 200 with all four fields.
- `free` and `premium` accounts get 403 `SHELL_NOT_IN_PLAN` with the
  default setting.
- Changing the setting to include `premium` lets a premium account through.
- No session: 401. Banned account: 403 `ACCOUNT_BANNED`.
- Token unset, GitHub 5xx, no release, asset missing: 503
  `SHELL_RELEASE_UNAVAILABLE`.
- The signed link never appears in logs.
