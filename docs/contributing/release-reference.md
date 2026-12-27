---
title: "Release reference"
description: "Distribution channels, versioning rules, workflow internals, secrets, checksums, release gate and readiness limits."
category: "Contributing"
order: 5
---
# Release reference

Reference material behind the [Release and distribution](./release.md) runbook: coordinates and
channels, release notes conventions, the release workflow internals, secrets, Maven Central,
checksums, compatibility, the release gate and readiness limits.

## Coordinates

| Artifact | Coordinates | Where |
| --- | --- | --- |
| Parent POM | `io.github.rohithv16:aem-job-manager` | Maven Central (Maven needs it to read the child POMs) |
| Core bundle | `io.github.rohithv16:aem-job-manager.core` | Maven Central (published when requested); GitHub Releases (jar next to the `all` zip) |
| All package | `io.github.rohithv16:aem-job-manager.all` (zip) | Maven Central (published when requested); GitHub Releases (zip + core jar + `SHA256SUMS`) |
| UI apps | `io.github.rohithv16:aem-job-manager.ui.apps` (zip) | embedded in the `all` package; not published |
| UI config | `io.github.rohithv16:aem-job-manager.ui.config` (zip) | embedded in the `all` package; not published |
| UI frontend | `io.github.rohithv16:aem-job-manager.ui.frontend` (pom) | build-time only; not published |

The supported install artifact is the **`all` zip**, attached to the GitHub Release with the core
jar and a single `SHA256SUMS` covering both. GitHub Releases and Maven Central are independent
channels and can be at different versions: a new release gets a GitHub Release only when
`github_release` is selected, while Maven Central publishes only when `maven_central` is selected
(the release profile auto-publishes and waits until the upload is live). A GitHub-only release
therefore leaves Maven Central at the last published version; a Maven-only release creates the tag
without a GitHub Release. Check Maven Central metadata (or the snippets in the README and
[library consumers](../reference/library-consumers.md)) for the latest published version.

Maven Central carries the parent POM, the core bundle and the `all` package; `ui.apps` and
`ui.config` ride inside the `all` zip and are not separate coordinates, while `ui.frontend` exists
only to build the client library. Maven Central and GitHub Releases are the only consumption
channels.

## Release notes

- Stable GitHub Release notes are generated with `--notes-start-tag` pinned to the previous
  **stable** tag; a `-beta.N` tag from a feature branch never becomes the starting point for the
  stable "What's Changed", so cutting a beta cannot disturb the stable notes.
- Beta prerelease notes use the same explicit start: the previous beta for the same base, or the
  last stable tag for `beta.1`.
- `CHANGELOG.md` remains the stable record: entries accumulate under `## Unreleased` with no
  `X.Y.Z-beta.N` headings. A beta branch's entry reaches `main` only when the branch merges, and
  ships in the next stable version section.

## Release workflow steps

What a new release run does, in order (and why in that order):

1. **Gate** — fail-fast target check (fails immediately if neither `github_release` nor
   `maven_central` is checked), `scripts/test_next_version.py`, frontend dependency install/audit,
   typecheck and coverage; backend Maven `verify` on the checked-out `main` commit. The gate
   exports its tested `GITHUB_SHA` to the publish job.
2. **Identify** — `release.yml` skips `*-beta.*`/`*-SNAPSHOT` tags, calls
   `scripts/next-version.py release <last-stable-tag> <pom> <bump>` to compute the version, and
   refuses a tag that already exists before versioning or publishing.
3. **Version POMs** — `versions:set` moves every module and the parent reference together.
4. **Import the signing key** — when `github_release` or `maven_central` is selected.
5. **Build** — a plain `package` produces the publishable set (the tests already ran in the gate);
   then, when Central is enabled (`maven_central` selected and both `MAVEN_CENTRAL_*` secrets set),
   a `release`-profile `deploy` signs the artifacts, publishes them automatically
   (`autoPublish=true`) and waits until Central reports them `PUBLISHED`. Missing Central secrets
   fail the earlier validation step, before any build.
6. **Inspect and checksum** — before the Central deploy, the `all` zip is checked for the install
   containers, the vault filter and the three deployables *embedded* at the exact release version
   (not merely referenced); the core jar is copied to
   `all/target/aem-job-manager.core-<version>.jar` and `SHA256SUMS` is written over both the zip
   and the jar. The docs update is preflighted with `--dry-run` before the deploy too.
7. **Point docs and homepage at the release tag** — cuts the `## Unreleased` entries in
   `CHANGELOG.md` under the new `## X.Y.Z — YYYY-MM-DD` release heading (leaving a fresh placeholder
   `## Unreleased` section), refreshes the current tagged-release references in the docs, and updates
   the README install-script version example. Only when Maven Central was actually published and
   the deploy step succeeded (`CENTRAL_ENABLED=true`) does it also rewrite the Maven Central
   `<version>` snippets (`X.Y.Z`) in
   `README.md`, `docs/reference/library-consumers.md`, `docs/getting-started/install.md` and
   `site/src/pages/index.astro`, and update the "latest Maven Central release" notes in
   `docs/architecture/modules.md` and `docs/reference/library-consumers.md`; a GitHub-only release
   leaves those snippets and notes at the last published Central version. If an expected snippet is
   missing in an applicable step, the step fails before committing.
8. **Commit and tag** — a `release: vX.Y.Z` commit and annotated tag are pushed to `main`.
9. **GitHub Release** — only when `github_release` is selected: attaches the `all` zip, core jar and
   `SHA256SUMS` with detached GPG signatures (`*.asc`) and a JSON build-provenance bundle
   (`aem-job-manager-<version>.sigstore.json`), and records provenance attestations for all three
   assets (`actions/attest-build-provenance`). `gh release create` uploads every asset to a draft
   before publishing, so immutable-release protection includes the signatures and provenance.
   Verify with `shasum -a 256 -c SHA256SUMS`, `gpg --verify <artifact>.asc <artifact>` and
   `gh attestation verify <artifact> --repo RohithV16/aem-job-manager`.
10. **Refresh the docs website** — dispatches the `site` workflow on `main` so the GitHub Pages
    site reflects the release commit and updated changelog even when the release push was made with
    the workflow token (which does not trigger push workflows automatically).
11. **Next snapshot** — a `chore: begin X.Y.(Z+1)-SNAPSHOT` commit is pushed to `main`.

Nothing lands on `main`, a tag or GitHub before step 8, so a failure in steps 1–7 leaves all three
untouched. The `publish` job is protected by the `maven-central-release` GitHub Environment
(required reviewers configured in repository settings) and checks out the exact commit SHA
recorded by the `gate` job. Maven Central publication is automatic and immutable: `autoPublish=true`
with `waitUntil=published` causes the deploy step to publish the release and fail unless Central
reaches `PUBLISHED`. Artifact verification, checksum generation and the docs dry-run all run before
that deploy, leaving only the final docs update, commit, tag and GitHub Release afterwards. When
`maven_central` is selected, the publish job first validates the token pair against the Portal and
fails on missing or rejected credentials (`401`/`403`) before the release build.

## Required repository secrets

| Secret | Used for |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal user token name; with the password, enables publishing when `maven_central` is selected |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal user token |
| `GPG_PRIVATE_KEY` | armored private key that signs Maven Central artifacts/POMs and GitHub release assets |
| `GPG_PASSPHRASE` | passphrase for that key; used by Maven GPG and the GitHub release `.asc` signatures |
| `RELEASE_DEPLOY_KEY` | write-enabled Deploy Key SSH private key used in `publish` to push commits and tags past the `protect-main` ruleset (check expiry/rotation before releasing) |

## Maven Central

### One-time setup

1. Verify the `io.github.rohithv16` namespace in the Sonatype Central Portal.
2. Create a GPG key and publish the public key to a keyserver.
3. Add the five repository secrets above. `actions/setup-java` writes `~/.m2/settings.xml`
   (`server-id: central`), so no settings file or credential is committed. It writes
   `${env.MAVEN_CENTRAL_USERNAME}`/`${env.MAVEN_CENTRAL_PASSWORD}` placeholders rather than the
   values, so both variables must also be set in the publishing step's environment; otherwise
   Central rejects the literal placeholder with `401`.
4. `GPG_PASSPHRASE` is the fourth entry in that table; the workflow passes it to the plugin as
   `MAVEN_GPG_PASSPHRASE` (preferred; do not commit a `gpg.passphrase`). Configure `RELEASE_DEPLOY_KEY`
   as the write-enabled deploy key secret used by the publish job to push the release commit and tag.

### What gets published

The release profile attaches the GPG signature and the Central publishing extension, and the core
module's own `release` profile pins the already-bound `-sources.jar` and `-javadoc.jar` plugins to
`package` and removes `failOnError=false` on javadoc (Central rejects a jar artifact without them;
`doclint` is off because a record component without `@param` is an error and the jar only has to
exist).

The workflow deploys the whole reactor so `aem-job-manager.all` can embed the other modules and
stays resolvable as a Maven dependency; the Central plugin's `excludeArtifacts` cuts the deployment
bundle to the parent POM, the core bundle (with sources/javadoc) and the `all` package zip
(`ui.frontend`, `ui.apps` and `ui.config` are excluded). `ui.apps`/`ui.config` are `<optional>`
dependencies of `all`, so consumers are not asked for coordinates that do not exist; the parent POM
is not optional because the child POMs inherit from it. `autoPublish=true` with `waitUntil=published`
publishes the upload automatically once Central validates it and keeps Maven waiting until the
release is live. When Central is published, the release workflow advances the Maven Central snippets
and notes and tags the release only after Central reaches `PUBLISHED`; a GitHub-only run skips that
wait.

If the build fails with `401`, check the `central` server credentials. If it fails with
`Invalid signature`, check that the public key was published and that `gpg` is the same binary
Maven uses.

### Publishing content packages

Maven Central is a Java library repository, not a content-package repository. When `github_release`
is selected, the release workflow attaches `aem-job-manager.all-<version>.zip`,
`aem-job-manager.core-<version>.jar` and `SHA256SUMS` to the GitHub Release. When `maven_central` is
selected (credentials are required; otherwise preflight fails), it publishes the parent POM, the
core bundle and the `all` package on the Central Portal. If a
team needs a content-package coordinate from another repository, deploy the `all` zip to an internal
Nexus/Artifactory or GitHub Packages and consume it with `<type>zip</type>` in the POM.

## GitHub Actions

Eight workflows:

- **`.github/workflows/sonarcloud.yml`** — the analysis gate. The `pr-gate` job runs on **pull
  requests** (`opened`, `synchronize`, `reopened`) with `contents: read` only (no OIDC token, so fork
  PRs cannot obtain Sonar credentials): frontend dependency audit plus the Maven `verify` lifecycle
  (frontend build, typecheck, Vitest coverage, Java tests, JaCoCo ratchet, ArchitectureRulesTest,
  DTO contract), and uploads the installable `all` zip as a workflow artifact. The separate
  `main-analysis` job runs on manual **`workflow_dispatch` from `main` only** with `id-token: write`
  and uploads the SonarCloud analysis. Actions are pinned to full commit SHAs.
- **`.github/workflows/release.yml`** — the stable release. Manual `workflow_dispatch` with `bump`,
  and the `github_release` / `maven_central` target checkboxes; gates the tested commit, then the
  environment-protected publish job checks out that exact SHA, versions, builds, verifies,
  checksums, publishes the selected channels, tags and moves `main` to the next `-SNAPSHOT`.
  Backfilling an existing tag on Central is out-of-band.
- **`.github/workflows/beta.yml`** — manual beta prerelease from a branch (`vX.Y.Z-beta.N` tag and
  GitHub prerelease; no Maven Central).
- **`.github/workflows/e2e-mock.yml`** — the hermetic Playwright gate. Runs the `mock` project
  (including the `@visual` specs) against Vite in mock mode on every pull request, push to `main`
  and manual dispatch; both `-mock-darwin` and `-mock-linux` mock baselines are committed, so mock
  visual regression gates in CI. Only the live `normal`/`api`/`visual`/`webkit`/`firefox` projects
  stay local-SDK-only.
- **`.github/workflows/site.yml`** — builds the documentation site under `site/` on pull requests
  and pushes to `main` touching `docs/**`, `site/**`, `CHANGELOG.md` or the workflow, and on manual
  dispatch; non-pull-request runs deploy the Pages artifact.
- **`.github/workflows/scorecard.yml`** — OpenSSF Scorecard supply-chain analysis on pushes to
  `main`, branch-protection rule changes, a weekly schedule and manual dispatch, guarded to the
  default branch. The job carries only `security-events: write` and `id-token: write`, pins every
  action to a full commit SHA, uploads SARIF to code scanning and an artifact, and publishes the
  results behind the Scorecard badge. It is not a pull-request gate.
- **`.github/workflows/codeql.yml`** — CodeQL static analysis for Java/Kotlin and
  JavaScript/TypeScript on pull requests, pushes to `main`, a weekly schedule and manual dispatch.
  Java compiles only the core module; JavaScript/TypeScript runs build-free. Results upload to code
  scanning with job-level `security-events: write`, `packages: read`, `actions: read` and
  `contents: read`; every action is pinned to a full SHA.
- **`.github/workflows/sign-existing-release.yml`** — manual maintenance dispatch that attaches
  detached GPG `.asc` signatures for the zip, jar and `SHA256SUMS` of an existing mutable GitHub
  release using `GPG_PRIVATE_KEY`/`GPG_PASSPHRASE`. It backfills releases published before signing
  was added and is not a pull-request gate.

There is deliberately no separate plain full-build workflow: it re-ran the same reactor per commit
and analyzed nothing, and a fresh runner needs no clean step. Maven Central publishing requires the
`MAVEN_CENTRAL_*` credentials as repository secrets, GitHub release signing requires
`GPG_PRIVATE_KEY`/`GPG_PASSPHRASE`, and pushing the release commit/tag requires `RELEASE_DEPLOY_KEY`;
never publish from a pull request.
When `maven_central` is selected, missing or rejected credentials fail the release job at the
preflight validation step before the release build, instead of degrading to a plain package.
Note also that semantic binary baselining (`bnd-baseline-maven-plugin`) is currently skipped
(`<skip>true</skip>`, `failOnMissing=false`) in `core/pom.xml`, so exported-package API diffs must be
checked manually in PR review before cutting a patch release.

### Release immutability

Enable GitHub's **Immutable releases** setting for the repository so published release tags and
assets cannot be modified or deleted. The release and beta workflows attach detached GPG
signatures and a Sigstore provenance bundle while the release is still a draft, before publication.
OpenSSF Scorecard scores signed release assets at 8/10 and immutable releases or SLSA provenance at
10/10; existing pre-immutability releases remain unsigned, so the score catches up over the five
most recent releases unless those older assets are signed separately.

## Checksums

Always publish `SHA256SUMS` with the GitHub release. AEM administrators should download the `all`
zip, the core jar and `SHA256SUMS` into one directory, then verify both before uploading the zip to
a production environment:

```bash
shasum -a 256 -c SHA256SUMS
```

Every GitHub Release also attaches detached GPG signatures (`*.asc`) for the zip, jar and
`SHA256SUMS`, plus a `aem-job-manager-<version>.sigstore.json` provenance bundle; verify with
`gpg --verify <artifact>.asc <artifact>` and
`gh attestation verify <artifact> --repo RohithV16/aem-job-manager`.

## Compatibility

| AEM Job Manager | AEM SDK | Java | React |
| --- | --- | --- | --- |
| 1.x | 2026.10+ runtime; compile API `2026.3.25194.20260330T181734Z-260300` | Java 21 bytecode; runs on JDK 21+; release/Sonar CI use JDK 25; `-Pjava25` raises bytecode to 25 | 19 |

The default build targets Java 21 bytecode and runs on JDK 21+ (the release, beta and Sonar workflows
use JDK 25; `.cloudmanager/java-version` pins the Cloud Manager pipeline to `21`). Use the `java25`
profile (and move `.cloudmanager/java-version` to `25`) only when the environment has deliberately
migrated to the Java 25 runtime. The 1.x line targets the 2026.10+ SDK at runtime and compiles
against the 2026.3 API artifact.

## Three-stage release gate

`scripts/release-gate.sh` runs the release checks in three stages, each failing independently so a
broken verify cannot publish and a broken publish does not hide a green build:

| Stage | Proves | Does not prove |
| --- | --- | --- |
| `build` | The reactor compiles offline (`mvn -o clean verify`) and runs the Java tests, JaCoCo ratchet, frontend dependency audit/test/coverage bindings and `aemanalyser` `project-analyse`; the stage fails when the analyzer reports warnings | That the release manifest exists or a consumer can install the artifacts — `publish` writes the manifest |
| `verify` | The SPA type-checks, Vitest coverage meets `vitest.config.ts`, `scripts/quarantine-list.sh` lists the quarantined tests (it always exits 0, so this is a listing, not a gate), the DTO fixture exists | That the Java suites ran — `build` does that |
| `publish` | Artifacts, checksums and an unsigned SHA-256 manifest are written to `target/release-gate/publish/`; a `-SNAPSHOT` is refused when `AJM_PUBLISH=1`, and it uploads through the release profile | That a consumer can install them |

Each stage writes its own log to `target/release-gate/<stage>.log` and appends to
`target/release-gate/stages.jsonl`; only `--stage all` resets `stages.jsonl`, so separate stage runs
accumulate in one history. `target/release-gate/status.json` is written even when a stage fails.
When `AJM_PUBLISH=1`, `scripts/release-gate.sh` enforces `require_publish_preconditions()`: it
requires a clean git tree plus `PASS` receipts in `target/release-gate/stages.jsonl` for both
`build` and `verify` matching the current `HEAD` SHA, younger than 24 hours, with non-empty log
files. Without `AJM_PUBLISH=1`, `--stage publish` writes the checksums and manifest and stops.

The live UI gates (console flows, axe scans, API request specs and visual snapshots against a real
instance) are deliberately **not** in the Maven build and never run in CI: they need a running local
SDK instance and (for visual) committed OS-specific baselines. Run them before a release and paste
the result into the release notes. CI runs the hermetic mock project separately. The generated
clientlib is not committed; the release build regenerates it from `ui.frontend/src`.

## Release readiness limits

A release is ready when the pull-request CI `verify` lifecycle and Sonar analysis are green on the
release commit (or a manual `SonarQube` dispatch on `main` is green) and the rollback drill is
current. The gates prove the enforcer JDK, the Java suite, the JaCoCo
ratchet, `ArchitectureRulesTest`, the DTO contract, FileVault/HTL validation, the analyzer run in
`all`, the SPA typecheck and Vitest coverage, and the hermetic Playwright suite. This section states
what those gates claim and what they do not.

Limits worth stating in a release note (details live in the linked guides):

- **Audit is append-only, not tamper-proof** — see
  [audit-trail.md](../security/audit-trail.md#where-audit-records-are-stored) and
  [access-control.md](../security/access-control.md#what-the-audit-record-proves).
- **Notifications are outbound only**, with deferred delivery and fixed caps — see
  [notifications.md](../operations/notifications.md#built-in-limits).
- **The publish tier is detected, not shipped** — no `config.publish` is packaged; the console is an
  author tool, and
  [operations.md](../operations/operations.md#deployment-topology-and-the-publish-tier) describes
  the probe and `403 TIER_READ_ONLY` gate.
- **Live Playwright flows, live axe scans and visual regression run outside CI** — the hermetic mock
  project runs separately; a green reactor does not prove the deployed UI rendered.
- **Redaction and payload caps are display/export hygiene, not access control** — see
  [property-redaction.md](../security/property-redaction.md#limits-worth-stating).
- **Impersonation claims are trusted from headers** — see
  [access-control.md](../security/access-control.md#impersonation).
- **The live dispatcher check is external** — the console cannot probe its own public URL; verify the
  deny fragment from outside AEM as described in [docs/dispatcher/README.md](../dispatcher/README.md).
