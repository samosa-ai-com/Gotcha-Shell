# Before this repository goes public: the docs and what else to change

A recommendation for the owners, for step A4 of "Making Gotcha Shell public"
in Gotcha's `docs/FDROID.md`. Applied on this branch: the history and
backend-contract docs listed below as **Remove** or **Move** were removed
(`air-backend-requirement.md`, `completeness-review.md`,
`implementation-notes.md`, `pr-3-review.md`, `gotcha-changes.md`,
`gotcha-handoff.md`, `HANDOFF.md`, `backend-download-spec.md`,
`shell-download-plan.md`), `plan.md` was trimmed, and `security-audit.md`
and `release-handoff.md` were replaced by the new `security.md` and
`releasing.md`. Two of the removed docs (`backend-download-spec.md`,
`shell-download-plan.md`) are backend specs: they should be copied into the
backend repository (`AIR-Gotcha`) from git history by the owners, where
their readers are.

**Keep** means publish as it is. **Trim** means publish after the edits named.
**Move** means take the doc out of this repository and keep it where its
readers are. **Remove** means delete it: it is history that git already keeps.

## The docs

| Doc | What it is | Recommendation |
|---|---|---|
| `interface.md` | How Gotcha uses the Binder interface, beyond what the AIDL says | **Keep.** Already updated for the built-in PRoot. |
| `licensing.md` | The licences and the separate-program rule | **Keep.** Rewritten on this branch. |
| `plan.md` | Design, access rules, Pro access, distribution, phases | **Keep, trim.** The licence and distribution notes are updated on this branch. Also cut or shorten: the step-by-step backend download in "Distribution" (it describes the backend's GitHub token), and the phase table's references to private release handling. |
| `spike-results.md` | Phase 0 measurements under PRoot | **Keep.** Useful technical findings with no internal detail. |
| `proot-compat-test.md` | The compatibility test for the built-in PRoot | **Keep** until versionCode 6 is released, then **remove**. |
| `security-audit.md` | Review of the downloaded runtime, the caller check and the pin | **Trim.** The download, pin and backend parts no longer apply. Keep the caller-check and key-pairing findings, which still hold, as a short "security model" page, or **remove** and write that page fresh. |
| `release-handoff.md` | First signed release, written as a handoff | **Trim** into a `releasing.md` with only the release steps and required secrets (names, never values). Drop the handoff framing and the "private release" assumptions. |
| `backend-download-spec.md` | Backend contract for the Pro-only Shell APK download | **Move** to the backend repository (`AIR-Gotcha`). It is a spec for the backend's owner. It names internal services and routes, and the backend code is not public. |
| `air-backend-requirement.md` | Backend contract for the runtime download | **Remove.** With PRoot built in, the route is no longer used. If the backend still serves it, move a note to the backend repository so it can be retired there. |
| `shell-download-plan.md` | Implementation plan for the Shell download | **Move** to the backend repository, or **remove**. It refers to paths on a developer's machine (`/home/<user>/github_projects/AIR-Gotcha/`), which do not belong in a public repository. |
| `completeness-review.md` | Review of the closed-source conversion | **Remove.** It describes code that is gone. |
| `implementation-notes.md` | Notes on the closed-source conversion | **Remove.** Same reason. |
| `pr-3-review.md` | An agent's review of pull request 3 | **Remove.** The findings were dealt with in that PR, and its links point into a developer's home directory. |
| `gotcha-changes.md` | Gotcha's to-do list for interface 6 | **Remove.** Done in Gotcha. What still matters is in `interface.md`. |
| `gotcha-handoff.md` | Handoff to the agent working on Gotcha's side | **Remove.** Historical. |
| `HANDOFF.md` | Handoff for the phase 0 spike | **Remove.** Historical, and it names a developer's local checkout path. |
| `implementation-plan-closed-source.md` | The closed-source conversion plan | **Removed on this branch** (A2). |

## Outside docs/

- **`.github/workflows/release.yml`**: the first step, "Refuse to publish from
  a public repository", stops every release once the repository is public,
  and the header comment says releases are private. Change both in the same
  change that makes the repository public. The spec also says Shell's
  release APK becomes a public release asset. That also needs the owners.
- **`CHANGELOG.md`**: the 0.2.0 entry says the app is proprietary. It
  describes that release correctly, so leave it, and add an entry for the
  relicence.
- **Gotcha's legal text** calls Shell proprietary. Gotcha's next release
  updates it (Phase 5 in `docs/FDROID.md`).

## History (step A5)

The spec says to publish the full history unless this review finds a doc
that must stay private. Nothing here is a secret, but the paths in
`shell-download-plan.md`, `pr-3-review.md` and `HANDOFF.md` show developers'
usernames and machine layout. Moving or removing those docs at the tip leaves
them in the history. If that matters to the people named, publish a single
fresh commit instead. That is the owners' call.

## Not decided here

The relicence itself (A1, A6) needs the owners and the agreement of every
contributor. Making the repository public needs the owners. This branch only
prepares the files.
