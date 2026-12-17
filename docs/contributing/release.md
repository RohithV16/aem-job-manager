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
client library. GitHub Release tags are also buildable through JitPack from the first tag that
includes `jitpack.yml` (the next release onward; `v1.0.1` and `v1.0.2` predate it). The procedure
below stages the consumable set for review.

## Versioning

- `main` carries a `-SNAPSHOT` development version (currently `1.0.3-SNAPSHOT`) that is never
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

## Releasing: one dispatch, selected channels

Releases are **manual only** — no push and no tag starts one. `release.yml` is `workflow_dispatch`
with three inputs: `bump` (`patch`, `minor` or `major`) and two publish targets, `github_release`
and `maven_central` (both unchecked by default; at least one must be selected or the workflow fails
before building). The version commit and tag are pushed to `main` either way.

```bash
# publish both channels
gh workflow run release.yml -f bump=patch -f github_release=true -f maven_central=true
# GitHub Release only
gh workflow run release.yml -f bump=patch -f github_release=true
# Maven Central only (still commits and tags vX.Y.Z)
gh workflow run release.yml -f bump=patch -f maven_central=true
gh run watch "$(gh run list --workflow=release.yml --limit 1 --json databaseId -q '.[0].databaseId')"
```

What the run does, in order (and why in that order):

1. **Gate** — frontend: `npm ci --ignore-scripts`, `npm audit --audit-level=high`,
   `npm run typecheck`, `npm run test:coverage`; backend: `mvn -B -ntp clean verify` on `main`.
2. **Identify** — `scripts/next-version.py release <last-stable-tag> <pom> <bump>`; refuses a tag
   that already exists, before anything is built. Beta tags (`vX.Y.Z-beta.N` from `beta.yml`) are
   excluded from stable version discovery.
3. **Version POMs** — `mvn versions:set`, so every module and the parent reference move together.
4. **Import the signing key** — when `maven_central` is selected and the credentials exist.
5. **Build** — `mvn -Prelease -DskipTests clean deploy` when Central is enabled (signs, then stages
   on the Portal); otherwise `mvn -DskipTests clean package`, with a `::warning::` when Central was
   requested but `MAVEN_CENTRAL_USERNAME` is unset. The tests already ran in the gate; this build
   only has to produce the publishable set.
6. **Inspect and checksum** — the `all` zip must contain the install containers, the vault filter,
   and the three deployables *embedded* (not merely referenced); the core jar is copied to
   `all/target/aem-job-manager.core-<version>.jar` and `SHA256SUMS` is written over both the zip
   and the jar.
7. **Point docs at the release tag** — rewrites the Maven Central `<version>` snippets (`X.Y.Z`) and
   JitPack `<version>` snippets (`vX.Y.Z`) in `README.md` and `docs/reference/library-consumers.md`
   to the release version, so the docs always name the latest release. Both snippet kinds must be
   present or the step fails before committing.
8. **Commit and tag** — `release: vX.Y.Z` + annotated tag, pushed to `main` and the tag pushed.
9. **GitHub Release** — only when `github_release` is selected: the `all` zip, the core jar and
   `SHA256SUMS` are attached (`--verify-tag`, `--generate-notes`).
10. **Next snapshot** — `chore: begin X.Y.Z+1-SNAPSHOT` pushed to `main`.

A failure in steps 1–7 leaves `main`, the tags and GitHub untouched. A failed Central upload is
recoverable: `autoPublish` is `false`, so nothing is public until someone presses Publish in the
Portal.

### Beta prereleases

`.github/workflows/beta.yml` is a separate manual `workflow_dispatch` for a testable pre-release
from a feature branch. It takes `bump` (`patch`/`minor`/`major`, relative to the last **stable**
tag), computes `<next>-beta.<n>`, runs the same frontend + Maven gate, builds a plain package (no
signing, no Maven Central), verifies the `all` zip embedding, writes `SHA256SUMS`, pushes only an
annotated tag `v<version>` at the branch HEAD (the branch itself is not pushed or version-bumped)
and creates a GitHub prerelease with the zip, core jar and `SHA256SUMS`. Stable `release.yml` never
reads beta tags when computing the next version or release notes.

### Required repository secrets

| Secret | Used for |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal user token name — also the switch that enables the upload |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal user token |
| `GPG_PRIVATE_KEY` | armoured private key that signs every artifact and POM |
| `GPG_PASSPHRASE` | passphrase for that key (`MAVEN_GPG_PASSPHRASE` for the plugin) |

### Local analysis

`scripts/sonar-local.sh` does the whole local loop in one command: it starts the SonarQube
distribution if it is not already up, runs `mvn verify` and `vitest --coverage` to produce the two
reports the scan consumes, runs `sonar-scanner`, waits for the compute engine, prints the verdict and
**exits non-zero when any issue is open**.

```bash
scripts/sonar-local.sh              # start if needed, rebuild reports, scan, gate
scripts/sonar-local.sh --no-tests   # reuse the existing reports
scripts/sonar-local.sh --no-start   # use a server that is already running
scripts/sonar-local.sh --stop       # shut the server down afterwards
```

`MAVEN_OFFLINE=1` (the default) passes `-o` to Maven, so the scan works without network access; set
`MAVEN_OFFLINE=0` when a dependency is not in `~/.m2` yet.

Configuration is optional: `SONAR_HOME` (defaults to the first `*/sonar/sonarqube-*` under
`~/Documents/AEM`), `SONAR_TOKEN` (defaults to line 1 of `~/.sonar-token`, mode `600`), and
`SONAR_HOST_URL` (default `http://localhost:9000`).

### Manual fallback

If the workflow cannot run, the same steps by hand:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
mvn -B versions:set -DnewVersion=1.0.1 -DgenerateBackupPoms=false
# bump the Maven Central (1.0.1) and JitPack (v1.0.1) snippet versions in README.md and docs/reference/library-consumers.md
mvn -B clean verify
mvn -B -Prelease -DskipTests clean deploy     # signs and stages on Central
git add -A && git commit -m "release: v1.0.1"
git tag -a v1.0.1 -m "AEM Job Manager v1.0.1"
git push origin main v1.0.1
cp core/target/aem-job-manager.core-1.0.1.jar all/target/
(cd all/target && shasum -a 256 aem-job-manager.all-1.0.1.zip aem-job-manager.core-1.0.1.jar > SHA256SUMS)
gh release create v1.0.1 all/target/aem-job-manager.all-1.0.1.zip \
  all/target/aem-job-manager.core-1.0.1.jar all/target/SHA256SUMS \
  --verify-tag --title "AEM Job Manager v1.0.1" --generate-notes
mvn -B versions:set -DnewVersion=1.0.2-SNAPSHOT -DgenerateBackupPoms=false
git commit -am "chore: begin 1.0.2-SNAPSHOT" && git push
```

## Maven Central

### One-time setup

1. Verify the `io.github.rohithv16` namespace in the Sonatype Central Portal.
2. Create a GPG key and publish the public key:

   ```bash
   gpg --full-generate-key
   gpg --keyserver keyserver.ubuntu.com --send-keys <KEY_ID>
   ```

3. Add the four repository secrets from the table above (`gh secret set NAME < file`). The workflow
   writes `~/.m2/settings.xml` itself through `actions/setup-java` (`server-id: central`), so no
   settings file is committed and no credentials live in the repository.

   `actions/setup-java` does not copy the secret values into `~/.m2/settings.xml`: it writes
   `${env.MAVEN_CENTRAL_USERNAME}` and `${env.MAVEN_CENTRAL_PASSWORD}`, which Maven resolves from
   the environment of the Maven process itself. Both variables are therefore passed to the
   `Build (and stage on Maven Central)` step as well as to `Set up JDK 25`; missing them there makes
   the publishing plugin send the literal placeholder and Central rejects the upload with `401`.

   For local manual runs, the equivalent settings entry is:

   ```xml
   <settings>
     <servers>
       <server>
         <id>central</id>
         <username>${env.CENTRAL_USERNAME}</username>
         <password>${env.CENTRAL_PASSWORD}</password>
       </server>
     </servers>
   </settings>
   ```

   `CENTRAL_USERNAME` is the portal user token name, `CENTRAL_PASSWORD` is the token value.

4. Put the GPG passphrase in `MAVEN_GPG_PASSPHRASE` (or configure `gpg.passphrase`).

### What gets published

The release profile attaches the GPG signature and the Central publishing extension, and the core
module's own `release` profile attaches `-sources.jar` and `-javadoc.jar` (Central rejects a jar
artifact without them; `doclint` is off because a record component without `@param` is an error and
the jar only has to exist).

The workflow deploys the whole reactor so `aem-job-manager.all` can embed the other modules and
stays resolvable as a Maven dependency:

```bash
mvn -B -Prelease clean deploy
```

The Central plugin's `excludeArtifacts` cuts the deployment bundle to the consumable set: the parent
POM, the core bundle (with sources/javadoc) and the `all` package zip. `ui.frontend`, `ui.apps` and
`ui.config` stay in the build but never reach the Portal. `ui.apps` and `ui.config` are
`<optional>` dependencies of `all`, so a consumer resolving `io.github.rohithv16:aem-job-manager.all`
does not ask Central for coordinates that do not exist. The parent POM is not optional: the core and
`all` POMs inherit from it, and Maven cannot read either from Central without it.

The Central plugin is configured with `autoPublish=false`: the deployment is uploaded to the
Central Portal and must be reviewed and published there. That extra click is intentional — it
prevents an accidental release after a CI run.

Release tags are also buildable through JitPack from the first tag that includes `jitpack.yml`
(the next release onward; `v1.0.1` and `v1.0.2` predate it). `jitpack.yml` pins OpenJDK 21 and
Maven 3.9.7 and runs `./mvnw -pl all -am install -DskipTests`.

If the build fails with `401`, check the `central` server credentials. If it fails with
`Invalid signature`, check that the public key was published and that `gpg` is the same binary
Maven uses (`which gpg`, `gpg --version`).

### Publishing content packages

Maven Central is a Java library repository; AEM content packages are not the primary artifact. The
release workflow:

- attaches `aem-job-manager.all-<version>.zip`, `aem-job-manager.core-<version>.jar` and
  `SHA256SUMS` to the GitHub Release;
- when `maven_central` is selected and `MAVEN_CENTRAL_USERNAME` is configured, stages the parent
  POM, the core bundle (with sources/javadoc) and the `all` package on the Central Portal. The
  `ui.apps` and `ui.config` packages are embedded in `all` and are not published on their own.

If a team needs a content-package coordinate from another repository, deploy the `all` zip to an
internal Nexus/Artifactory or GitHub Packages, with `<type>zip</type>` and
`<classifier>package</classifier>` in the consuming POM.

## GitHub Actions

Four workflows:

- **`.github/workflows/sonarcloud.yml`** — the analysis gate. Runs the frontend dependency audit
  (`npm ci --ignore-scripts`, `npm audit --audit-level=high`), then
  `mvn -B verify org.sonarsource.scanner.maven:sonar-maven-plugin:5.7.0.6970:sonar`, so the full
  reactor (frontend build, typecheck, Vitest coverage, Java tests, JaCoCo ratchet, ArchUnit, DTO
  contract) and the Sonar analysis come from the same build; uploads the installable `all` zip as a
  workflow artifact. Runs on **pull requests** (`opened`, `synchronize`, `reopened`), **pushes to
  `main`** and manual **`workflow_dispatch`**; the `main` run keeps Sonar's default-branch quality
  gate current after a merge. Actions are pinned to full commit SHAs.
- **`.github/workflows/release.yml`** — the stable release. Manual `workflow_dispatch` with `bump`
  and the `github_release` / `maven_central` target checkboxes; gates, versions, builds, tags and
  publishes the selected channels, then moves `main` to the next `-SNAPSHOT`.
- **`.github/workflows/beta.yml`** — manual beta prerelease from a branch (`vX.Y.Z-beta.N` tag and
  GitHub prerelease; no Maven Central).
- **`.github/workflows/e2e-mock.yml`** — the hermetic Playwright gate. Runs
  `npm run e2e:mock -- --grep-invert @visual` against Vite in mock mode on every pull request, push
  to `main` and manual dispatch; the `@visual` mock specs stay excluded until the `-mock-linux`
  baselines are committed.

There is deliberately no separate plain `mvn clean verify` workflow: it re-ran the same reactor a
second time per commit and analysed nothing. A runner starts from a fresh checkout, so the Sonar
job needs no `clean` either.

The release workflow requires the `MAVEN_CENTRAL_*` credentials and GPG key as repository secrets;
never publish from a pull request. If `maven_central` is selected but `MAVEN_CENTRAL_USERNAME` is
missing, the workflow prints a `::warning::` and builds a plain package instead of staging to
Central; the selected release target still behaves as configured.

## Checksums

Always publish `SHA256SUMS` with the GitHub release. AEM administrators should verify the zip before
uploading it to a production environment:

```bash
shasum -a 256 -c SHA256SUMS
```

## Compatibility

| AEM Job Manager | AEM SDK | Java | React |
| --- | --- | --- | --- |
| 1.0.x | 2026.10+ | 21 toolchain and bytecode (JDK 25 optional, `-Pjava25`) | 19 |

The default build targets Java 21 on both sides. `.cloudmanager/java-version` is `21`, so installing
the package does not opt the environment into the Java 25 runtime; use `-Pjava25` (and move that
file to `25`) only when the environment has deliberately migrated. The 1.x line targets the 2026.10+
SDK.

## Three-stage release gate

The gate is scripted, and each stage fails independently so a broken verify cannot publish and a
broken publish does not hide a green build:

```bash
scripts/release-gate.sh --stage build     # mvn clean package + the analyser strict (zero warnings)
scripts/release-gate.sh --stage verify    # SPA typecheck + Vitest coverage, quarantine list, DTO fixture
scripts/release-gate.sh --stage publish   # version check + SHA-256 manifest; uploads only with AJM_PUBLISH=1
scripts/release-gate.sh --stage all       # the three in order, stopping at the first failure
```

Each stage writes its own log to `target/release-gate/<stage>.log` and appends to
`target/release-gate/stages.jsonl`; only `--stage all` resets `stages.jsonl`, so separate stage runs
accumulate in one history. `target/release-gate/status.json` is written even when a stage fails.
There is **no receipt mechanism between stages**: running
`--stage all` is what guarantees the order, and `--stage publish` refuses a `-SNAPSHOT` when
`AJM_PUBLISH=1`. When `AJM_PUBLISH=1`, `--stage publish` performs the upload itself with
`mvn -B -ntp -Prelease deploy`; without it, the stage only writes the manifest and stops.

### What each stage proves

| Stage | Proves | Does not prove |
| --- | --- | --- |
| `build` | The reactor compiles and packages every module offline, and the analyser reports no warnings | That the SPA type-checks or its coverage gates pass |
| `verify` | The SPA type-checks, Vitest coverage meets `vitest.config.ts`, `scripts/quarantine-list.sh` lists the quarantined tests (it always exits 0, so this is a listing, not a gate), the DTO fixture exists | That the Java suites ran — `build` does that |
| `publish` | Artifacts, checksums and a manifest are produced; a `-SNAPSHOT` is refused when publishing; with `AJM_PUBLISH=1` it runs `mvn -Prelease deploy` | That a consumer can install them |

The live UI gates (`npm run e2e`: console flows, axe scans, API request specs and visual snapshots
against a real instance) are deliberately **not** in `mvn verify` and never run in CI: they need a
running local SDK instance and (for visual) committed OS-specific baselines. Run them before a
release and paste the result into the release notes. CI runs the hermetic `npm run e2e:mock`
project separately in `.github/workflows/e2e-mock.yml`. The generated clientlib is not committed;
the release build regenerates it from `ui.frontend/src`.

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

## Optional: static analysis

The repository carries `sonar-project.properties` for a local SonarQube at `localhost:9000`:

```bash
mvn -o -B -ntp -DskipTests compile          # the scanner needs bytecode for the Java rules
SONAR_TOKEN=<token> sonar-scanner -Dsonar.host.url=http://localhost:9000
```

The token belongs in the environment, never in the file. The gate above does not depend on Sonar;
it is a review aid, and a clean run is not evidence that the console is correct.


---

## Release readiness

A **dated snapshot** of one full gate run on a quiet tree, kept as evidence rather than as a live
dashboard: the counts below are from that run, not from today. Current figures come from the
badges in the README and from `mvn -o -B -ntp clean verify` / `npm run test:coverage`. Every number
below comes from a command that was actually executed; every limitation is one that was observed or
could not be exercised in this environment.

### Status

| | |
| --- | --- |
| Features | **54 of 57** across 8 phases — federation (F8.10), the extension SPI (F8.9) and tenant profiles (F5.5) were removed before release |
| Core tests | **876**, 0 failures, 0 errors (`mvn -o -B -ntp -pl core clean verify`) |
| Frontend tests | **427** across 35 files, `tsc --noEmit` clean (`vitest run --coverage`) |
| Coverage | Java **90.1%** lines (8,194/9,095); frontend **90.2%** lines / 88.1% statements / 80.5% branches. The enforced JaCoCo floors are in `core/pom.xml` (not in `coverage-baseline.properties`, which is the written record); vitest thresholds are in `vitest.config.ts`. |
| Architecture | `ArchitectureRulesTest` 4/4 in **0.2 s** — source scans: no `sling.servlet.paths`, servlets declare resource types, resolver access confined, layer-dependency allowlist |
| Contract | `DtoContractTest` + `dtoContract.test.ts` agree on every field pair in `core/src/test/resources/contract/dto-contract.json` (the test asserts per-DTO equality, so the file is the count) |
| Working tree | **Uncommitted, by design.** Nothing was committed at any point in this work. |

### Review trail

Six adversarial reviews were run against finished code during development, each Critical/High
either fixed and re-verified or explicitly accepted (the review documents themselves were removed
from this tree in the repository-slimming pass; git history retains them):

| Review | Severity mix | Outcome |
| --- | --- | --- |
| Code review | 1C · 7H · 10M · 11L | All C/H/M fixed; re-checked 26/28 |
| Fix verification | 26 VERIFIED · 2 PARTIAL | Both PARTIALs fixed by the orchestrator (C1 marker retention, M1 truncation) |
| Phase 3 review | 1C · 3H · 10M · 8L | All fixed; the Critical (`canRedrive`) moved to the server payload |
| Phase 5 review | 2C · 4H · 7M · 5L | All fixed; the cross-caller topology cache was the worst finding of the project |
| Phase 6 review | 4H · 7M · 9L | All fixed; fix verification 20/20 VERIFIED |
| Phase 6 fix verification | 20 VERIFIED | Three out-of-scope defects fed into Phase 8 |

The recurring defect class was **a control claiming a capability the server would refuse**. It
appeared five times (Redrive, `/meta.features`, topology links, `installPermitted` in a shared cache,
read-only badge wording). The durable fix was structural in each case: derive the affordance from
the same object that makes the decision.

### Proven live, against a running SDK

| Area | Evidence |
| --- | --- |
| Gate chain | JSON POST without CSRF → `403 FORBIDDEN`; with CSRF in read-only → `403 READ_ONLY` with the configured reason |
| Audit durability | JCR commit alone satisfies the gate; a sink acknowledgement cannot (unit-tested both directions) |
| Audit retention | nightly task removes only buckets older than `auditRetentionDays`; a bucket Oak refuses to delete is reported in `failedBuckets`, not silently skipped |
| Service users | 4 subservices, 13/13 permission probes (`read` denied audit, `audit` denied remove, `retention` allowed remove) |
| Idempotency | identical `requestId` replays the stored response with one INTENT/OK pair; a store outage returns `503` and executes nothing |
| Pagination | `nextCursorToken` paging with `hasMore:true, truncated:false` reachable; `cursorExpired` resets to page 1 |
| Command palette | a query returns a job outside the loaded page and outside the current scope; stale answers never replace a newer one |
| Readiness | agent PASS/FAIL/SKIP per check; a deliberately broken group name reads as a FAIL row, not a 403 |
| Observability | `metrics.prom` with bounded series; queue board reports SLO only above 20 samples; a stopped sampler yields `stale:true`, not a sample |
| Diagnostics | admin 200, anonymous 401, allowlisted keys only |

### Proven only by unit test or package inspection

These are stated as limits, not glossed:

- **Publish tier.** Not shipped: `ui.config` carries no `config.publish`, and the container is
  author-only. The descriptor's publish branch is unit-tested and the gate is provable live with
  `topologyOverride=publish` (`403 TIER_READ_ONLY` on every write, reads still 200). No publish
  instance has run it.
- **Playwright E2E, axe and visual snapshots.** Real passes (4 specs, 4 axe surfaces, 4 visual
  baselines) but deliberately outside `mvn verify`; they need a running instance and a browser.
- **Notification delivery.** Slack and Teams payloads are proven against local HTTP servers and email against a mocked Day CQ Mail Service gateway. No real Slack, Teams or SMTP endpoint was available.
- **Group membership grants.** This SDK cannot add group membership over HTTP, so the viewer read
  path was proven with a temporary `viewerGroups=everyone`; the membership grant itself is unproven.
- **Suspension / handler-less topics.** No suspended queue or handler-less topic exists locally.

### Product decisions taken after the first review round

- **Audit records writes and refusals, not successful reads.** `auditReadOperations=false` by
  default; read successes stay visible in `metrics.prom`. The Audit tab is admin-only.
- **Groups come from configuration; the add-on ships no principals.** `managedGroups=false`, no
  `aem-job-manager-*` groups, no group ACLs; permission comes from the customer's
  `adminGroups`/`operatorGroups`/`viewerGroups`, as in aem-groovy-console. The shell is readable by
  `everyone` so the SPA can load and name the keys; data stays gated in Java.
- **`scope=custom` with nothing configured is empty, not everything** — `NO_TOPICS_CONFIGURED` with
  a link to All topics, never a silent full scan.
- **A count that excludes rows says so** — scheduled, parked and job lists carry `filteredOut` and
  the UI prints it instead of subtracting silently.

### Limits of the design, in the product's own words

- The audit trail is **append-only, not tamper-proof**: a principal who can write
  `/var/aem-job-manager/audit` can edit a row. An external copy of the NDJSON sink is what makes an
  edit detectable.
- IMS claims are read from headers; the edge must strip client-supplied copies.
- Quarantine lives in the dedicated `/var/aem-job-manager/quarantine` subtree, created and granted
  by repoinit. A store moved to a new path needs the matching repoinit ACE, or the write user
  cannot create under it.
- A bundle restart is required for `metricsEnabled` to take effect.

### Feature phases (1.0.0)

All planned features are implemented except the three the owner removed before release: federation
(F8.10), the extension SPI (F8.9) and tenant profiles (F5.5). `CHANGELOG.md` carries the per-feature
detail and the removal rationale. The table summarises by phase and names the evidence for each
area, because "built" and "proven" are different claims.

| Phase | What it adds | Verified by |
| --- | --- | --- |
| 1 — Correctness and safety floor | Real `slingState` beside the failure bucket; one `JobActionPolicy` for button, API and executor; stop outcomes observed, not assumed; state filters pushed to Sling query types; `dryRun` + `requestId`; break-glass elevation; traffic-independent metrics sampler; dispatcher deny fragment | Live AEM SDK smoke, core JUnit suite, servlet harness (CSRF, role, 202, replay) |
| 2 — Triage at scale | Requeue lineage + duplicate guard; "why is this not running" (`queueState`); keyset cursor; failure clustering by fingerprint; quarantine + redrive; one-shot scheduled retries | Servlet/unit tests for cursor, clustering, quarantine caps and scheduling; live SDK capture |
| 3 — UX, navigation, accessibility | Deep-linkable routes; sidebar views with live counts; saved views; page-by-page paging; table keyboard model; honest selection; job popup plus deep-linked detail page; command palette; live regions and focus repair | Frontend Vitest suite, browser keyboard walkthrough, axe/Playwright specs (outside `mvn verify`) |
| 4 — Motion | Motion tokens and preference; changed-since-poll tint; progress interpolation; overlay enter/exit; non-hijacking log tail | 240 ms motion-budget test that fails on a hard-coded duration; `canAnimate()` false at subtle/off/reduced; visual specs outside the reactor |
| 5 — Enterprise adoptability | Bring-your-own groups + readiness doctor; topology probe; environment identity; tier detection + capability descriptor; ownership registry | Unit tests for the descriptor, a forced-tier live check (`topologyOverride=publish`), live readiness rows |
| 6 — Observability | Self-instrumentation; structured logs + correlation id; tagged health checks; queue board + wait SLO; diagnostics endpoint; audit sinks (JCR + NDJSON logger) | Endpoint tests, live mock Slack/Teams delivery, diagnostics probes, health status mapping |
| 7 — Audit and access hardening | Four-way service-user split; append-only audit store with NDJSON forwarding; redaction; permission explainer + attestation; IMS org binding and impersonation rows | 13 `hasPermission` probes run as each user, retention tests, contract tests for the audit page |
| 8 — Quality gates and notifications | Coverage ratchet; servlet harness + ArchUnit; DTO↔TS contract; Playwright E2E; axe + visual regression; determinism and flake quarantine; three-stage release gate + rollback drill; outbound Slack/Teams/email notifications after every write | CI gates, recorded rollback drill `20261211T121426Z-6354`, contract test, notification unit tests |

### What the build does not claim

- The audit trail is **append-only, not tamper-proof**. A principal who can write
  `/var/aem-job-manager/audit` can edit a row in place; forwarding the NDJSON sink to an off-instance
  log store is what makes an edit detectable.
- **Notifications are one-way, on by default, and email-first.** Slack, Teams and email are outbound
  only; there is no inbound chat command, and delivery never blocks or fails the write that
  triggered it. Email is the default channel (set `relayEmailRecipients`); Slack and Teams are
  opt-in by setting their webhook URL in OSGi.
- The **publish tier is detected, not shipped.** No `config.publish` is packaged: the console is an
  author tool. The tier probe and the `403 TIER_READ_ONLY` write gate are unit-tested and can be
  exercised with `topologyOverride=publish`, but no publish instance ran in this build.
- **Playwright E2E, axe and visual regression run outside `mvn verify`** — they need a running
  instance and a browser. A green reactor does not prove the deployed UI rendered.
- **Quarantine lives in its own tree** (`/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`),
  created and granted to the write service user by repoinit.
- **IMS claims are trusted from headers.** The org/email binding is sound only when the edge strips
  client-supplied `x-ims-*` copies; with the shipped empty `allowedImsOrg`, no binding is enforced.

### Before the first commit

1. `git status` — expect a large, intentional working tree and no `.env`/credential files.
2. `mvn -o -B -ntp clean verify` and `(cd ui.frontend && npx tsc --noEmit && npx vitest run --coverage)`.
3. `cd ui.frontend && npm run e2e` against a running author instance.
4. Confirm `readOnlyMode=true`, no active elevation, `allowOotbOperations=false`,
   `auditSinks=["jcr"]`, `managedGroups=false`, empty `viewerGroups`/`operatorGroups`/`adminGroups`,
   `auditReadOperations=false`.
5. Delete the local verification leftovers if any remain under `/var/aem-job-manager`.

### What I would not ship without a second pair of eyes

1. **Notification URL handling.** A Slack or Teams URL from a deployment variable is a server-side
   POST primitive. Confirm the HTTPS-only guard and the deployment-variable ACLs before enabling it.
2. **The `everyone` carve-out in the `/apps` deny.** It exists so the clientlib renders; confirm it
   exposes nothing else on a publish dispatcher.
