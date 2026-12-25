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

1. **Gate** — fail-fast `Require a publish target` check (fails immediately if neither
   `github_release` nor `maven_central` is checked), then frontend dependency install/audit,
   typecheck and coverage; backend Maven `verify` (on `main`, or on the supplied `release_tag`).
2. **Identify** — `release.yml` skips `*-beta.*`/`*-SNAPSHOT` tags, calls
   `scripts/next-version.py release <last-stable-tag> <pom> <bump>` to compute the version, and
   refuses a tag that already exists before versioning or publishing; with `release_tag` it
   validates the existing stable tag instead.
3. **Version POMs** — `versions:set` moves every module and the parent reference together.
4. **Import the signing key** — when `maven_central` is selected and both Central secrets exist.
5. **Build** — when Central is enabled (`maven_central` selected and both `MAVEN_CENTRAL_*` secrets
   set), a `release`-profile `deploy` signs the artifacts, publishes them automatically
   (`autoPublish=true`) and waits until Central reports them `PUBLISHED`; otherwise (when
   `maven_central` is not selected) a plain `package`. Missing Central secrets fail the earlier
   validation step. The tests already ran in the gate; this build only has to produce the publishable
   set.
6. **Inspect and checksum** — the `all` zip must contain the install containers, the vault filter,
   and the three deployables *embedded* (not merely referenced); the core jar is copied to
   `all/target/aem-job-manager.core-<version>.jar` and `SHA256SUMS` is written over both the zip
   and the jar.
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
   `SHA256SUMS` (`--verify-tag`, `--generate-notes`).
10. **Refresh the docs website** — dispatches the `site` workflow on `main` so the GitHub Pages
    site reflects the release commit and updated changelog even when the release push was made with
    the workflow token (which does not trigger push workflows automatically).
11. **Next snapshot** — a `chore: begin X.Y.(Z+1)-SNAPSHOT` commit is pushed to `main`.

Nothing lands on `main`, a tag or GitHub before step 8, so a failure in steps 1–7 leaves all three
untouched. Maven Central publication is automatic and immutable: `autoPublish=true` with
`waitUntil=published` causes the deploy step to publish the release and fail unless Central reaches
`PUBLISHED`. Because the deploy happens before the commit, tag and GitHub Release, a failure after
a successful Central publication (for example in the artifact inspection step) leaves the Central
version published without the matching tag, so fix forward. When `maven_central` is selected, the
publish job first validates the token pair against the Portal and fails on missing or rejected
credentials (`401`/`403`) before the release build.

## Required repository secrets

| Secret | Used for |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal user token name; with the password, enables publishing when `maven_central` is selected |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal user token |
| `GPG_PRIVATE_KEY` | armored private key that signs every artifact and POM |
| `GPG_PASSPHRASE` | passphrase for that key, passed to the plugin as `MAVEN_GPG_PASSPHRASE` |

## Maven Central

### One-time setup

1. Verify the `io.github.rohithv16` namespace in the Sonatype Central Portal.
2. Create a GPG key and publish the public key to a keyserver.
3. Add the four repository secrets above. `actions/setup-java` writes `~/.m2/settings.xml`
   (`server-id: central`), so no settings file or credential is committed. It writes
   `${env.MAVEN_CENTRAL_USERNAME}`/`${env.MAVEN_CENTRAL_PASSWORD}` placeholders rather than the
   values, so both variables must also be set in the publishing step's environment; otherwise
   Central rejects the literal placeholder with `401`.
4. `GPG_PASSPHRASE` is the fourth repository secret; the workflow passes it to the plugin as
   `MAVEN_GPG_PASSPHRASE` (preferred; do not commit a `gpg.passphrase`).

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

Five workflows:

- **`.github/workflows/sonarcloud.yml`** — the analysis gate. Runs the frontend dependency audit,
  then the Maven `verify` lifecycle with the Sonar plugin, so the full reactor (frontend build,
  typecheck, Vitest coverage, Java tests, JaCoCo ratchet, ArchitectureRulesTest, DTO contract) and
  the Sonar analysis come from the same build; uploads the installable `all` zip as a workflow
  artifact. Runs on **pull requests** (`opened`, `synchronize`, `reopened`) and manual
  **`workflow_dispatch`** only (merges to `main` do not trigger it, so the default-branch quality
  gate does not refresh automatically). Actions are pinned to full commit SHAs.
- **`.github/workflows/release.yml`** — the stable release. Manual `workflow_dispatch` with `bump`,
  optional `release_tag` and the `github_release` / `maven_central` target checkboxes; gates,
  versions, builds, tags and publishes the selected channels, then moves `main` to the next
  `-SNAPSHOT`. A `release_tag` rebuild checks out that tag, skips versioning/tagging, the GitHub
  Release and the next-snapshot step, and can only publish to Maven Central when `maven_central` is
  selected.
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

There is deliberately no separate plain full-build workflow: it re-ran the same reactor per commit
and analyzed nothing, and a fresh runner needs no clean step. Maven Central publishing requires the
`MAVEN_CENTRAL_*` credentials, GPG key and `GPG_PASSPHRASE` as repository secrets; never publish from a pull request.
When `maven_central` is selected, missing or rejected credentials fail the release job at the
preflight validation step before the release build, instead of degrading to a plain package.

## Checksums

Always publish `SHA256SUMS` with the GitHub release. AEM administrators should download the `all`
zip, the core jar and `SHA256SUMS` into one directory, then verify both before uploading the zip to
a production environment:

```bash
shasum -a 256 -c SHA256SUMS
```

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
| `build` | The reactor compiles offline (`mvn -o clean package`) and runs the Java tests, JaCoCo ratchet and frontend test/coverage bindings (note the analyzer-warning grep in `build.log` is currently a no-op because `aemanalyser` runs in `verify`) | That the `aemanalyser` or frontend dependency audit ran — both are bound to Maven `verify`, which CI and the release workflow run |
| `verify` | The SPA type-checks, Vitest coverage meets `vitest.config.ts`, `scripts/quarantine-list.sh` lists the quarantined tests (it always exits 0, so this is a listing, not a gate), the DTO fixture exists | That the Java suites ran — `build` does that |
| `publish` | Artifacts, checksums and an unsigned SHA-256 manifest are written to `target/release-gate/publish/`; a `-SNAPSHOT` is refused when `AJM_PUBLISH=1`, and it uploads through the release profile | That a consumer can install them |

Each stage writes its own log to `target/release-gate/<stage>.log` and appends to
`target/release-gate/stages.jsonl`; only `--stage all` resets `stages.jsonl`, so separate stage runs
accumulate in one history. `target/release-gate/status.json` is written even when a stage fails.
There is **no receipt mechanism between stages**: `--stage all` is what guarantees the order and
stops at the first failing stage. Without `AJM_PUBLISH=1`, `--stage publish` writes the checksums and
manifest and stops.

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

Limits worth stating in a release note:

- **The audit trail is append-only, not tamper-proof.** A principal who can write
  `/var/aem-job-manager/audit` can edit a row in place; forwarding the NDJSON `logger` sink to an
  off-instance log store is what makes an edit detectable.
- **Notifications are one-way, on by default, and email-first.** Slack, Teams and email are outbound
  only; there is no inbound chat command, and delivery never blocks or fails the write that
  triggered it. Email is the default channel (set `relayEmailRecipients`); Slack and Teams are
  opt-in by setting their webhook URL in OSGi.
- **The publish tier is detected, not shipped.** No `config.publish` is packaged: the console is an
  author tool. The tier probe and the `403 TIER_READ_ONLY` write gate are unit-tested (the
  `topologyOverride` diagnostic field is hard-coded empty in production builds and mocked in tests),
  but no publish instance runs in this build.
- **Live Playwright flows, live axe scans and visual regression run outside the main CI gate** —
  they need a running instance and a browser; the hermetic mock project runs separately in CI. A
  green reactor does not prove the deployed UI rendered.
- **Quarantine lives in its own tree** (`/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`),
  created and granted to the write service user by repoinit.
- **Impersonation claims are trusted from headers.** `x-ims-impersonator` is only sound when the edge strips
  client-supplied `x-ims-*` copies.
- **The live dispatcher check is external.** The console cannot probe its own public URL; verify the
  deny fragment from outside AEM as described in [docs/dispatcher/README.md](../dispatcher/README.md).
