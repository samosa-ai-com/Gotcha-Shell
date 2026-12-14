# Releasing

How to cut a signed release of Gotcha Shell. Releases are built by
`.github/workflows/release.yml` from a version tag.

## Before tagging

1. Bump `versionName` and `versionCode` in `app/build.gradle.kts`.
2. Add a section at the top of `CHANGELOG.md` headed
   `## <versionName> (versionCode N) - <date>, ...`, describing the change
   and the Binder interface version. The workflow fails without a section
   that matches the new version.
3. Put the change on `main`, then tag that commit `v<versionName>` (for
   example `v0.3.0`). The workflow fails when the tag does not match
   `versionName` or does not point at a commit on `main`.

## Secrets and variables

The workflow needs these repository secrets (names only; the values stay
in the secret store and never appear in logs):

- `RELEASE_KEYSTORE_BASE64`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

and this repository variable:

- `RELEASE_CERT_SHA256` (the expected signing certificate SHA-256)

The signing key is Gotcha's release keystore: the signature permission,
the caller check and Gotcha's check before binding all require the two
apps to carry the same certificate.

## What the workflow does

On a version tag it builds the release APK (NDK 28.2.13676358, CMake
3.22.1, `arm64-v8a`), signs it with the keystore decoded from the secrets,
and checks the result before creating the release:

- every named secret is set, and `RELEASE_CERT_SHA256` is set;
- the APK's certificate SHA-256 equals `RELEASE_CERT_SHA256`;
- the APK's package, `versionCode` and `versionName` match
  `app/build.gradle.kts`, and the APK is not debuggable;
- the APK carries the five expected native libraries
  (`libproot.so`, `libprootloader.so`, `libtalloc.so`,
  `libandroid-shmem.so`, `libshellspawn.so`) and no others, so PRoot is
  built in from source with its licences (see [third_party/README.md](../third_party/README.md));
- the release dex holds neither the test client's package nor the debug
  certificate, which belong to debug builds only.

It then attaches the APK as `Gotcha-Shell.apk` with its SHA-256 to a
release for the tag, and appends the release notes from `CHANGELOG.md`
with the commit the release was built from. A manual run
(`workflow_dispatch`) builds and verifies the same APK without creating a
release, and keeps it as a short-lived workflow artefact.

A tag run refuses to release while the repository is not public. The APK
contains PRoot (GPL-2.0) and talloc (LGPL-3.0), so it may only be handed out
from a commit whose source anyone can get. The release is public, and its
`Gotcha-Shell.apk` is the reference APK that F-Droid's build is compared
against, so do not rename or replace the asset after release.
