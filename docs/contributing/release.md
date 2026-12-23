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

- `CHANGELOG.md` has the intended `Unreleased` entries and the CI `verify` lifecycle plus Sonar
  analysis are green on `main`.
- The four repository secrets are configured and the Maven Central namespace and GPG key are set up;
  see [Required repository secrets](./release-reference.md#required-repository-secrets) and
  [Maven Central setup](./release-reference.md#maven-central).
- The rollback drill is current; see [Rollback](#rollback).

## Release checklist

1. Make sure `CHANGELOG.md` has the intended `Unreleased` entries and the release gate is green.
2. Open **Actions → release → Run workflow** and choose `bump`, `github_release` and/or
   `maven_central`.
3. Let the workflow version the POMs, verify the `all` zip/core jar, cut the changelog and docs,
   commit and tag, publish, refresh the docs website, and move `main` to the next `-SNAPSHOT`.
4. Verify the GitHub Release assets and checksums, and complete the Maven Central Portal publish
   step when Central was staged.

## Versioning

- `main` carries a `-SNAPSHOT` development version (for example `1.1.3-SNAPSHOT` after `v1.1.2`)
  that is never published by itself.
- Release versions are immutable tags: `v1.0.0`, `v1.0.1`, `v1.0.2`, `v1.1.0`, `v1.1.1`, `v1.1.2`.
- The `bump` input moves the **last released tag**, not the POM: after `v1.0.0`, `patch` → `1.0.1`,
  `minor` → `1.1.0`, `major` → `2.0.0`, whatever development number `main` happens to carry. The
  first release has no tag to move and ships the POM's own base version (`1.0.0`).
- After publishing, `main` moves to the next `-SNAPSHOT` (`1.0.1` → `1.0.2-SNAPSHOT`).

Do not deploy a `-SNAPSHOT` to Maven Central. Staging repositories reject it.

## Releasing: one manual dispatch, selected channels

Releases are **manual only** — no push and no tag starts one. `.github/workflows/release.yml` is a
`workflow_dispatch` with four inputs: `bump` (`patch`, `minor` or `major`), an optional
`release_tag` (an existing stable tag such as `v1.0.1` to rebuild and stage), and two publish
targets, `github_release` and `maven_central` (both unchecked by default; at least one must be
selected or the workflow fails before building). For a new release, the version commit and tag are
pushed to `main` either way. With `release_tag`, the run checks out that tag and skips the version
bump, docs update, commit/tag, GitHub Release and next-snapshot steps; its only possible publish
action is staging on Maven Central when `maven_central` is selected. Start a release from the
repository's **Actions** tab; CI is the only supported release path.

The detailed step-by-step workflow, including gating, build, checksums and docs updates, is in
[Release workflow steps](./release-reference.md#release-workflow-steps).

Nothing lands on `main`, a tag or GitHub before the version commit, so a failure earlier in the run
leaves all three untouched. A failed Central upload is recoverable: `autoPublish` is `false`, so
nothing is public until someone presses Publish in the Portal. When `maven_central` is selected, the
publish job first validates the token pair against the Portal and fails on missing or rejected
credentials before the release build.

## Beta prereleases

`.github/workflows/beta.yml` is a separate manual `workflow_dispatch` for a testable pre-release from
a feature branch. It takes `bump` (`patch`/`minor`/`major`, relative to the last **stable** tag),
computes `<next>-beta.<n>`, runs the same frontend and Maven gate, and builds a plain package (no
signing, no Maven Central). It verifies the `all` zip embedding, writes `SHA256SUMS`, pushes only an
annotated tag `v<version>` at the branch HEAD, and creates a GitHub prerelease with the zip, core
jar and `SHA256SUMS`. The branch itself is not pushed or version-bumped, and its POMs stay
`-SNAPSHOT`: the runner-only POM bump gives the artifacts the beta version. Stable `release.yml`
never reads beta tags when computing the next version or release notes.

## Before you release

- Run `scripts/release-gate.sh --stage all` locally if you want the three-stage summary; CI runs the
  full `verify` lifecycle and Sonar analysis. See the
  [three-stage release gate](./release-reference.md#three-stage-release-gate).
- Run the live UI gates (console flows, axe scans, API request specs and visual snapshots) against a
  running local instance; they are not part of Maven CI. See
  [Release readiness limits](./release-reference.md#release-readiness-limits).
- Confirm the rollback drill below is current and record the resulting version and artifact SHAs in
  the release note.

## Rollback

A rollback restores the exact bundle and packages recorded in a drill. A drill record captures a
version, a SHA-256 per artifact, and the instance state at drill time:

- Drill record: `docs/release-drills/<run-id>.md`
- Script: `scripts/rollback-drill.sh` writes a new read-only drill record for the running instance
  (it does not uninstall or restore anything); the record contains the restore procedure and
  verification checks.
- Latest recorded drill: **`20261211T121426Z-6354`** — bundle `1.0.0.SNAPSHOT`, Maven version
  `1.0.0-SNAPSHOT`, health `UP / PASS` at drill start, both artifact SHAs in the drill file.

A rollback is not a downgrade of the *repository*: content written by the newer version (audit rows,
quarantine records, saved views) stays. State that in the incident record, and prefer disabling a
feature by config over rolling the bundle back when the data model changed.
