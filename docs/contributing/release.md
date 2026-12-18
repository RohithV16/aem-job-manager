# Release and distribution

## Coordinates

| Artifact | Coordinates | Where |
| --- | --- | --- |
| Parent POM | `io.github.rohithv16:aem-job-manager` | Maven Central (Maven needs it to read the child POMs) |
| Core bundle | `io.github.rohithv16:aem-job-manager.core` | Maven Central (staged when requested); GitHub Releases (jar next to the `all` zip) |
| All package | `io.github.rohithv16:aem-job-manager.all` (zip) | Maven Central (staged when requested); GitHub Releases (zip + core jar + `SHA256SUMS`) |
| UI apps | `io.github.rohithv16:aem-job-manager.ui.apps` (zip) | embedded in the `all` package; not published |
| UI config | `io.github.rohithv16:aem-job-manager.ui.config` (zip) | embedded in the `all` package; not published |
| UI frontend | `io.github.rohithv16:aem-job-manager.ui.frontend` (pom) | build-time only; not published |

The supported install artifact is the **`all` zip**, attached to the GitHub Release with the core
jar and a single `SHA256SUMS` covering both. Maven Central carries the parent POM, the core bundle
and the `all` package (`1.0.2` is published, verified 2026-12-17); `ui.apps` and `ui.config` ride
inside the `all` zip and are not separate coordinates, and `ui.frontend` exists only to build the
client library. Maven Central and GitHub Releases are the only consumption channels.

## Versioning

- `main` carries a `-SNAPSHOT` development version (currently `1.1.0-SNAPSHOT`) that is never
  published by itself.
- Release versions are immutable tags: `v1.0.0`, `v1.0.1`, `v1.1.0`.
- The `bump` input moves the **last released tag**, not the POM: after `v1.0.0`, `patch` → `1.0.1`,
  `minor` → `1.1.0`, `major` → `2.0.0`, whatever development number `main` happens to carry. The
  first release has no tag to move and ships the POM's own base version (`1.0.0`).
- After publishing, `main` is moved to the next `-SNAPSHOT` (`1.0.1` → `1.0.2-SNAPSHOT`).

Do not deploy a `-SNAPSHOT` to Maven Central. Staging repositories reject it.

## Release notes

- Stable GitHub Release notes are generated with `--notes-start-tag` pinned to the previous
  **stable** tag; a `-beta.N` tag from a feature branch never becomes the starting point for the
  stable "What's Changed", so cutting a beta cannot disturb the stable notes.
- Beta prerelease notes use the same explicit start: the previous beta for the same base, or the
  last stable tag for `beta.1`.
- `CHANGELOG.md` remains the stable record: entries accumulate under `## Unreleased` with no
  `X.Y.Z-beta.N` headings. A beta branch's entry reaches `main` only when the branch merges, and
  ships in the next stable version section.

## Releasing: one manual dispatch, selected channels

Releases are **manual only** — no push and no tag starts one. `.github/workflows/release.yml` is a
`workflow_dispatch` with three inputs: `bump` (`patch`, `minor` or `major`) and two publish targets,
`github_release` and `maven_central` (both unchecked by default; at least one must be selected or the
workflow fails before building). The version commit and tag are pushed to `main` either way. Start it
from the repository's **Actions** tab; CI is the only supported release path.

What the run does, in order (and why in that order):

1. **Gate** — frontend dependency install/audit, typecheck and coverage; backend Maven `verify` on
   `main`.
2. **Identify** — `scripts/next-version.py release <last-stable-tag> <pom> <bump>`; refuses a tag
   that already exists, before anything is built. Beta tags (`vX.Y.Z-beta.N` from `beta.yml`) are
   excluded from stable version discovery.
3. **Version POMs** — `versions:set`, so every module and the parent reference move together.
4. **Import the signing key** — when `maven_central` is selected and the credentials exist.
5. **Build** — a release-signing deploy when Central is enabled (signs, then stages on the Portal);
   otherwise a plain package, with a `::warning::` when Central was requested but
   `MAVEN_CENTRAL_USERNAME` is unset. The tests already ran in the gate; this build only has to
   produce the publishable set.
6. **Inspect and checksum** — the `all` zip must contain the install containers, the vault filter,
   and the three deployables *embedded* (not merely referenced); the core jar is copied to
   `all/target/aem-job-manager.core-<version>.jar` and `SHA256SUMS` is written over both the zip
   and the jar.
7. **Point docs at the release tag** — rewrites the Maven Central `<version>` snippets (`X.Y.Z`) in
   `README.md` and `docs/reference/library-consumers.md` to the release version, so the docs always
   name the latest release. The expected Central snippet must be present in both or the step fails
   before committing.
8. **Commit and tag** — `release: vX.Y.Z` + annotated tag, pushed to `main` and the tag pushed.
9. **GitHub Release** — only when `github_release` is selected: the `all` zip, the core jar and
   `SHA256SUMS` are attached (`--verify-tag`, `--generate-notes`).
10. **Next snapshot** — `chore: begin X.Y.Z+1-SNAPSHOT` pushed to `main`.

A failure in steps 1–7 leaves `main`, the tags and GitHub untouched. A failed Central upload is
recoverable: `autoPublish` is `false`, so nothing is public until someone presses Publish in the
Portal.

### Beta prereleases

`.github/workflows/beta.yml` is a separate manual `workflow_dispatch` for a testable pre-release from
a feature branch. It takes `bump` (`patch`/`minor`/`major`, relative to the last **stable** tag),
computes `<next>-beta.<n>`, runs the same frontend + Maven gate, builds a plain package (no signing,
no Maven Central), verifies the `all` zip embedding, writes `SHA256SUMS`, pushes only an annotated
tag `v<version>` at the branch HEAD (the branch itself is not pushed or version-bumped) and creates
a GitHub prerelease with the zip, core jar and `SHA256SUMS`. Stable `release.yml` never reads beta
tags when computing the next version or release notes.

### Required repository secrets

| Secret | Used for |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal user token name — also the switch that enables the upload |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal user token |
| `GPG_PRIVATE_KEY` | armoured private key that signs every artifact and POM |
| `GPG_PASSPHRASE` | passphrase for that key (`MAVEN_GPG_PASSPHRASE` for the plugin) |

## Maven Central

### One-time setup

1. Verify the `io.github.rohithv16` namespace in the Sonatype Central Portal.
2. Create a GPG key and publish the public key to a keyserver.
3. Add the four repository secrets above. The workflow writes `~/.m2/settings.xml` itself through
   `actions/setup-java` (`server-id: central`), so no settings file or credential is committed.
   That action writes `${env.MAVEN_CENTRAL_USERNAME}`/`${env.MAVEN_CENTRAL_PASSWORD}` rather than
   the values, so both variables are passed to the publishing step as well as `Set up JDK 25`; if
   they are missing there, Central rejects the literal placeholder with `401`.
4. Put the GPG passphrase in `MAVEN_GPG_PASSPHRASE` (or configure `gpg.passphrase`).

### What gets published

The release profile attaches the GPG signature and the Central publishing extension, and the core
module's own `release` profile attaches `-sources.jar` and `-javadoc.jar` (Central rejects a jar
artifact without them; `doclint` is off because a record component without `@param` is an error and
the jar only has to exist).

The workflow deploys the whole reactor so `aem-job-manager.all` can embed the other modules and
stays resolvable as a Maven dependency; the Central plugin's `excludeArtifacts` cuts the deployment
bundle to the parent POM, the core bundle (with sources/javadoc) and the `all` package zip.
`ui.apps`/`ui.config` are `<optional>` dependencies of `all`, so consumers are not asked for
coordinates that do not exist; the parent POM is not optional because the child POMs inherit from it.
`autoPublish=false` uploads to the Central Portal for review and publish there — that extra click is
deliberate.

If the build fails with `401`, check the `central` server credentials. If it fails with
`Invalid signature`, check that the public key was published and that `gpg` is the same binary
Maven uses.

### Publishing content packages

Maven Central is a Java library repository; AEM content packages are not the primary artifact. The
release workflow attaches `aem-job-manager.all-<version>.zip`, `aem-job-manager.core-<version>.jar`
and `SHA256SUMS` to the GitHub Release and, when `maven_central` is selected and
`MAVEN_CENTRAL_USERNAME` is configured, stages the parent POM, the core bundle and the `all` package
on the Central Portal. If a team needs a content-package coordinate from another repository, deploy
the `all` zip to an internal Nexus/Artifactory or GitHub Packages, with `<type>zip</type>` and
`<classifier>package</classifier>` in the consuming POM.

## GitHub Actions

Four workflows:

- **`.github/workflows/sonarcloud.yml`** — the analysis gate. Runs the frontend dependency audit,
  then the Maven `verify` lifecycle with the Sonar plugin, so the full reactor (frontend build,
  typecheck, Vitest coverage, Java tests, JaCoCo ratchet, ArchitectureRulesTest, DTO contract) and
  the Sonar analysis come from the same build; uploads the installable `all` zip as a workflow
  artifact. Runs on **pull requests** (`opened`, `synchronize`, `reopened`), **pushes to `main`** and
  manual **`workflow_dispatch`**; the `main` run keeps Sonar's default-branch quality gate current
  after a merge. Actions are pinned to full commit SHAs.
- **`.github/workflows/release.yml`** — the stable release. Manual `workflow_dispatch` with `bump`
  and the `github_release` / `maven_central` target checkboxes; gates, versions, builds, tags and
  publishes the selected channels, then moves `main` to the next `-SNAPSHOT`.
- **`.github/workflows/beta.yml`** — manual beta prerelease from a branch (`vX.Y.Z-beta.N` tag and
  GitHub prerelease; no Maven Central).
- **`.github/workflows/e2e-mock.yml`** — the hermetic Playwright gate. Runs the mock project with
  `@visual` excluded against Vite in mock mode on every pull request, push to `main` and manual
  dispatch; the `@visual` mock specs stay excluded until the `-mock-linux` baselines are committed.

There is deliberately no separate plain full-build workflow: it re-ran the same reactor per commit
and analysed nothing; a fresh runner needs no clean step. The release workflow requires the
`MAVEN_CENTRAL_*` credentials and GPG key as repository secrets; never publish from a pull request.
If `maven_central` is selected without `MAVEN_CENTRAL_USERNAME`, it prints a `::warning::` and builds
a plain package instead of staging to Central.

## Checksums

Always publish `SHA256SUMS` with the GitHub release. AEM administrators should verify the zip before
uploading it to a production environment:

```bash
shasum -a 256 -c SHA256SUMS
```

## Compatibility

| AEM Job Manager | AEM SDK | Java | React |
| --- | --- | --- | --- |
| 1.0.x | 2026.10+ | 21 toolchain and bytecode (JDK 25 optional, Java 25 Maven profile) | 19 |

The default build targets Java 21 on both sides. `.cloudmanager/java-version` is `21`, so installing
the package does not opt the environment into the Java 25 runtime; use the Java 25 profile (and move
that file to `25`) only when the environment has deliberately migrated. The 1.x line targets the
2026.10+ SDK.

## Three-stage release gate

- **`.github/workflows/release.yml`** — the stable release. Manual `workflow_dispatch` with `bump`
  and the `github_release` / `maven_central` target checkboxes; gates, versions, builds, tags and
  publishes the selected channels, then moves `main` to the next `-SNAPSHOT`.

`scripts/release-gate.sh` runs the release checks in three stages, each failing independently so a
broken verify cannot publish and a broken publish does not hide a green build:

| Stage | Proves | Does not prove |
| --- | --- | --- |
| `build` | The reactor compiles and packages every module offline, and the analyser reports no warnings | That the SPA type-checks or its coverage gates pass |
| `verify` | The SPA type-checks, Vitest coverage meets `vitest.config.ts`, `scripts/quarantine-list.sh` lists the quarantined tests (it always exits 0, so this is a listing, not a gate), the DTO fixture exists | That the Java suites ran — `build` does that |
| `publish` | Artifacts, checksums and a manifest are produced; a `-SNAPSHOT` is refused when publishing; with `AJM_PUBLISH=1` it uploads through the release profile | That a consumer can install them |

Each stage writes its own log to `target/release-gate/<stage>.log` and appends to
`target/release-gate/stages.jsonl`; only `--stage all` resets `stages.jsonl`, so separate stage runs
accumulate in one history. `target/release-gate/status.json` is written even when a stage fails.
There is **no receipt mechanism between stages**: `--stage all` is what guarantees the order.
Without `AJM_PUBLISH=1`, `--stage publish` only writes the manifest and stops.

The live UI gates (console flows, axe scans, API request specs and visual snapshots against a real
instance) are deliberately **not** in the Maven build and never run in CI: they need a running local
SDK instance and (for visual) committed OS-specific baselines. Run them before a release and paste
the result into the release notes. CI runs the hermetic mock project separately. The generated
clientlib is not committed; the release build regenerates it from `ui.frontend/src`.

## Rollback

A rollback restores the exact bundle and packages recorded in a drill. The recorded format is a
version, a SHA-256 per artifact, and the instance state at drill time:

- Drill record: `docs/release-drills/<run-id>.md`
- Script: `scripts/rollback-drill.sh <run-id>` reinstalls the recorded artifacts and re-checks health.
- Latest verified drill: **`20261211T121426Z-6354`** — bundle `1.0.0.SNAPSHOT`, health UP before and
  after, both SHAs recorded in the drill file.

A rollback is not a downgrade of the *repository*: content written by the newer version (audit rows,
holds, receipts) stays. State that in the incident record, and prefer disabling a feature by config
over rolling the bundle back when the data model changed.

## Release readiness — what the gates claim and what they do not

A release is ready when the CI workflow's `verify` lifecycle and Sonar analysis are green on `main`
and the rollback drill is current. The gates prove the enforcer JDK, the Java suite, the JaCoCo
ratchet, `ArchitectureRulesTest`, the DTO contract, FileVault/HTL validation, the analyser run in
`all`, the SPA typecheck and Vitest coverage, and the hermetic Playwright suite.

Limits worth stating in a release note:

- **The audit trail is append-only, not tamper-proof.** A principal who can write
  `/var/aem-job-manager/audit` can edit a row in place; forwarding the NDJSON `logger` sink to an
  off-instance log store is what makes an edit detectable.
- **Notifications are one-way, on by default, and email-first.** Slack, Teams and email are outbound
  only; there is no inbound chat command, and delivery never blocks or fails the write that
  triggered it. Email is the default channel (set `relayEmailRecipients`); Slack and Teams are
  opt-in by setting their webhook URL in OSGi.
- **The publish tier is detected, not shipped.** No `config.publish` is packaged: the console is an
  author tool. The tier probe and the `403 TIER_READ_ONLY` write gate are unit-tested and can be
  exercised with `topologyOverride=publish`, but no publish instance runs in this build.
- **Playwright live flows, axe and visual regression run outside the main CI gate** — they need a
  running instance and a browser. A green reactor does not prove the deployed UI rendered.
- **Quarantine lives in its own tree** (`/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`),
  created and granted to the write service user by repoinit.
- **IMS claims are trusted from headers.** The org/email binding is sound only when the edge strips
  client-supplied `x-ims-*` copies; with the shipped empty `allowedImsOrg`, no binding is enforced.
- **The live dispatcher check is external.** The console cannot probe its own public URL; verify the
  deny fragment from outside AEM as described in [docs/dispatcher/README.md](../dispatcher/README.md).
