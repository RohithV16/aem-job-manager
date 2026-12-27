---
title: "Release and distribution"
description: "Cut a stable release or beta prerelease from GitHub Actions, verify the artifacts and roll back safely."
category: "Contributing"
order: 4
---
# Release and distribution

This is the operator runbook for cutting a release. Distribution channels, workflow internals,
secrets setup, the release gate and readiness limits are in
[Release reference](./release-reference.md).

## Prerequisites

- `CHANGELOG.md` has the intended `Unreleased` entries and the PR `verify` lifecycle plus Sonar
  analysis are green on the release commit (dispatch `SonarQube` on `main` manually if a
  main-branch analysis is needed).
- The GPG signing secrets are configured; for a Maven Central release the two Central credentials
  are configured too, and the Maven Central namespace and GPG key are set up. The publish job also
  needs `RELEASE_DEPLOY_KEY` to push the release commit and tag past branch protection; see
  [Required repository secrets](./release-reference.md#required-repository-secrets) and
  [Maven Central setup](./release-reference.md#maven-central).
- A rollback drill has been recorded this quarter; see [Rollback](#rollback) and run
  `scripts/rollback-drill.sh` to refresh it if needed.

## Release checklist

1. Make sure `CHANGELOG.md` has the intended `Unreleased` entries and the release gate is green.
2. Open **Actions → release → Run workflow** and choose the required `bump` (`patch`, `minor` or
   `major`), and select at least one of `github_release` or `maven_central`.
3. Let the workflow version the POMs, build and publish to Maven Central when selected, verify the
   `all` zip/core jar, cut the changelog and docs, commit and tag, create the GitHub Release when
   selected, refresh the docs website, and move `main` to the next `-SNAPSHOT`.
4. If `github_release` was selected, verify the GitHub Release assets, checksums and build
   provenance attestations (see [Verify a release](#verify-a-release)). If `maven_central` was selected, verify
   the published coordinates on Maven Central (the workflow waits until Central reports them
   published).

## Versioning

- `main` carries a `-SNAPSHOT` development version (for example `1.1.4-SNAPSHOT` after `v1.1.3`)
  that is never published by itself.
- Release versions are immutable tags: `v1.0.0`, `v1.0.1`, `v1.0.2`, `v1.1.0`, `v1.1.1`, `v1.1.2`,
  `v1.1.3`.
- The `bump` input moves the **last stable released tag**, not the POM: after `v1.0.0`, `patch` → `1.0.1`,
  `minor` → `1.1.0`, `major` → `2.0.0`, whatever development number `main` happens to carry. The
  first release has no tag to move and ships the POM's own base version (`1.0.0`).
- After publishing, `main` moves to the next `-SNAPSHOT` (`1.0.1` → `1.0.2-SNAPSHOT`).

Do not deploy a `-SNAPSHOT` to Maven Central. Maven Central rejects `-SNAPSHOT` versions.

## Releasing: one manual dispatch, selected channels

Releases are **manual only** — no push and no tag starts one. `.github/workflows/release.yml` is a
`workflow_dispatch` with three inputs: `bump` (`patch`, `minor` or `major`) and two publish targets,
`github_release` and `maven_central` (both unchecked by default; at least one must be selected or the
workflow fails before building). The `gate` job records the tested commit SHA and the `publish` job
checks out that exact commit, so the published artifacts are the ones that passed the gate.
`maven_central` publishing is additionally protected by the `maven-central-release` GitHub
Environment with required reviewers. Start a release from the repository's **Actions** tab; CI is
the only supported release path.

The detailed step-by-step workflow, including gating, build, checksums and docs updates, is in
[Release workflow steps](./release-reference.md#release-workflow-steps).

Nothing lands on `main`, a tag or GitHub before the version commit, so a failure earlier in the run
leaves all three untouched. Maven Central publication is automatic and immutable (`autoPublish=true`,
`waitUntil=published`), so a failure after a successful Central publish leaves that version published
without the matching tag — fix forward. Credential preflight and the exact ordering are in
[Release workflow steps](./release-reference.md#release-workflow-steps).

GitHub Releases and Maven Central are independent channels and can be at different versions. A
GitHub-only release advances the tag and GitHub Release while leaving Maven Central at the last
published version; the Maven dependency snippets in `README.md`,
`docs/reference/library-consumers.md`, `docs/getting-started/install.md` and
`site/src/pages/index.astro` only advance when the run actually publishes to Maven Central
(`maven_central` selected and the Central publish succeeds). Backfilling an earlier tag to Maven
Central cannot be done through `release.yml` (it only releases the version computed from `bump`);
it must be handled out-of-band and, if it becomes the latest Central version, the snippets and
latest-Central notes must be updated separately. See
[Coordinates](./release-reference.md#coordinates).

## Verify a release

Every GitHub Release attaches `aem-job-manager.all-<version>.zip`,
`aem-job-manager.core-<version>.jar` and `SHA256SUMS`, their detached GPG signatures (`*.asc`), a
`aem-job-manager-<version>.sigstore.json` provenance bundle, and build-provenance attestations for
all three assets. Verify the checksums, signatures and provenance before installing:

```bash
shasum -a 256 -c SHA256SUMS
gpg --verify aem-job-manager.all-<version>.zip.asc aem-job-manager.all-<version>.zip
gpg --verify aem-job-manager.core-<version>.jar.asc aem-job-manager.core-<version>.jar
gpg --verify SHA256SUMS.asc SHA256SUMS
gh attestation verify aem-job-manager.all-<version>.zip --repo RohithV16/aem-job-manager
gh attestation verify aem-job-manager.core-<version>.jar --repo RohithV16/aem-job-manager
```

Maven Central artifacts are additionally GPG-signed by the `release` Maven profile. A checksum
mismatch, missing attestation or failed signature check means do not install the artifact.

## Beta prereleases

`.github/workflows/beta.yml` is a separate manual `workflow_dispatch` for a testable pre-release from
a feature branch (select that branch in the **Run workflow** branch picker). It takes `bump`
(`patch`/`minor`/`major`, default `minor`, relative to the last **stable** tag),
computes `<next>-beta.<n>`, runs the same frontend and Maven gate, and builds a plain package (no
Maven Central publication). It verifies the `all` zip embedding, writes `SHA256SUMS`, detach-signs
the zip, core jar and checksums with the repository GPG key, records build-provenance attestations,
pushes only an annotated tag `v<version>` at the branch HEAD, and creates a GitHub prerelease with
those assets and signatures. The branch itself is not pushed or version-bumped, and its POMs stay
`-SNAPSHOT`: the runner-only POM bump gives the artifacts the beta version. Stable `release.yml`
never reads beta tags when computing the next version or release notes.

## Before you release

- Run `scripts/release-gate.sh --stage all` locally if you want the three-stage summary (offline
  `mvn -o clean verify` including `aemanalyser` and its warning check, then the SPA checks and DTO
  fixture, then the manifest). See the
  [three-stage release gate](./release-reference.md#three-stage-release-gate).
- Run the live UI gates (console flows, axe scans, API request specs and visual snapshots) against a
  running local instance; they are not part of Maven CI. See
  [Release readiness limits](./release-reference.md#release-readiness-limits) and the linked security
  and notification limits.
- Confirm the rollback drill below was run this quarter (refresh it with
  `scripts/rollback-drill.sh` and append the new run id); record the resulting version and artifact
  SHAs in the release note.

## Rollback

A rollback restores the exact bundle and packages recorded in a drill. A drill record captures a
version, a SHA-256 per artifact, and the instance state at drill time:

- Drill record: `docs/release-drills/<run-id>.md`
- Script: `scripts/rollback-drill.sh` writes a new drill record for the running instance (defaults
  to `AJM_AEM_URL=http://localhost:4502`, `AJM_AEM_AUTH=admin:admin`; runs `mvn -o`, and expects built
  artifacts in `all/target/` and `core/target/` so SHAs are not `MISSING`) and prints its run id
  (the drill is read-only and does not uninstall or restore anything); the record contains the
  restore procedure and verification checks.
- Cadence: record a drill per quarter and append the new run id to this list.
- Latest recorded drill: **`20261211T121426Z-6354`** — bundle `1.0.0.SNAPSHOT`, Maven version
  `1.0.0-SNAPSHOT`, health `UP / PASS` at drill start, both artifact SHAs in the drill file. This
  predates the `1.1.x` line; run a fresh drill before the next `1.1.x` release.

A rollback is not a downgrade of the *repository*: content written by the newer version (audit rows,
quarantine records, saved views) stays. State that in the incident record, and prefer disabling a
feature by config over rolling the bundle back when the data model changed.

### Recovery if publishing fails after Maven Central succeeds

Maven Central publication is automatic and immutable (`autoPublish=true`, `waitUntil=published`). If
step 8 (`git push`/tag) or step 9 (`gh release create`) fails after Central succeeds:

1. Record the exact `tested_sha` from the `gate` job output and the version published on Central.
2. If the publish job's release commit or tag exists (locally or on the remote), push that commit
   and tag `v<version>` directly. Otherwise recreate them from `tested_sha`: check it out, run
   `mvn -B -ntp versions:set -DnewVersion=<version> -DgenerateBackupPoms=false`, run
   `CENTRAL_ENABLED=true python3 scripts/update-release-docs.py <version>`, commit
   `release: v<version>`, create the annotated tag `v<version>`, and push both.
3. Create the GitHub Release for `v<version>` with the signed/provenance assets (or fix forward with
   a new patch release), then set `main` to the next `-SNAPSHOT` and commit
   `chore: begin <next-version>` so `main` does not stay on the released version. The workflow
   publishes the signed/attested GitHub Release before deploying to Maven Central so a GitHub
   failure cannot leave Central published without a release; the `all` module's initialize-phase
   clean during deploy wipes `all/target` only after the GitHub assets are uploaded, and the
   re-verify step restores the final checksum files.
