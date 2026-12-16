# Release and distribution

## Coordinates

| Artifact | Coordinates | Where |
| --- | --- | --- |
| Parent POM | `io.github.rohithv16:aem-job-manager` | Maven Central (Maven needs it to read the child POMs) |
| Core bundle | `io.github.rohithv16:aem-job-manager.core` | Maven Central; also attached to the GitHub Release |
| All package | `io.github.rohithv16:aem-job-manager.all` (zip) | Maven Central; GitHub Releases (zip + core jar + `SHA256SUMS`) |
| UI apps | `io.github.rohithv16:aem-job-manager.ui.apps` (zip) | embedded in the `all` package; not published |
| UI config | `io.github.rohithv16:aem-job-manager.ui.config` (zip) | embedded in the `all` package; not published |
| UI frontend | `io.github.rohithv16:aem-job-manager.ui.frontend` (pom) | build-time only; not published |

The supported install artifact is the **`all` zip**, attached to the GitHub Release with
`SHA256SUMS`. The **core jar** is attached beside it (the same jar the zip embeds) for teams
that install bundles directly. Maven Central carries the parent POM, the Java bundle and the `all`
package so other AEM projects can depend on them; `ui.apps` and `ui.config` ride inside the `all`
zip and are not separate coordinates, and `ui.frontend` exists only to build the client library.

## Versioning

- `main` carries a `-SNAPSHOT` development version (`1.0.0-SNAPSHOT`) that is never published by
  itself.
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

## Releasing: one dispatch, chosen channels

Releases are **manual only** — no push and no tag starts one. The dispatch takes two checkboxes,
`github_release` and `maven_central`, both **unchecked by default**: select at least one, or the
run fails immediately (before the gate) with "Select at least one publish target". The version
commit and tag land on `main` either way — the tag drives the next version calculation and Central
versions are immutable, so a Maven-only run without a tag would make the next release recompute
the same version and collide.

```bash
# Both channels:
gh workflow run release.yml -f bump=patch -f github_release=true -f maven_central=true
# GitHub Release only:
gh workflow run release.yml -f bump=patch -f github_release=true
# Maven Central only (still commits and tags vX.Y.Z):
gh workflow run release.yml -f bump=patch -f maven_central=true
gh run watch "$(gh run list --workflow=release.yml --limit 1 --json databaseId -q '.[0].databaseId')"
```

What the run does, in order (and why in that order):

1. **Gate** — `npm ci`, typecheck, `test:coverage`, then `mvn -B -ntp clean verify` on `main`.
2. **Identify** — `scripts/next-version.py release <last-tag> <pom> <bump>`; refuses a tag that
   already exists, before anything is built.
3. **Version POMs** — `mvn versions:set`, so every module and the parent reference move together.
4. **Build** — `mvn -Prelease -DskipTests clean deploy` only when `maven_central` was selected
   **and** the Central credentials exist (signs, then stages on the Portal); otherwise
   `mvn -DskipTests clean package`. Selecting Maven Central without credentials warns and stages
   nothing. The tests already ran in the gate; this build only has to produce the publishable set.
5. **Inspect** — the `all` zip must contain the install containers, the vault filter, and the three
   deployables *embedded* (not merely referenced); the core jar is copied beside it and
   `SHA256SUMS` is written over both.
6. **Commit and tag** — `release: vX.Y.Z` + annotated tag, pushed to `main` (every run, whichever
   channels were selected).
7. **GitHub Release** — only when `github_release` was selected: the all zip, the core jar and
   `SHA256SUMS` attached (`--verify-tag`, `--generate-notes`). The generated notes are pinned with
   `--notes-start-tag` to the previous **stable** tag, so beta tags never shift the range.
8. **Next snapshot** — `chore: begin X.Y.Z+1-SNAPSHOT` pushed to `main`.

A failure in steps 1–5 leaves `main`, the tags and GitHub untouched. A failed Central upload is
recoverable: `autoPublish` is `false`, so nothing is public until someone presses Publish in the
Portal.

### Beta releases: test a feature branch before it merges

`.github/workflows/beta.yml` cuts a **pre-release** from any branch — the way to prove a feature
actually installs and works before merging to `main`. It never touches `main`, the stable tags,
or Maven Central.

```bash
gh workflow run beta.yml --ref feat/my-feature -f bump=minor
gh run watch "$(gh run list --workflow=beta.yml --limit 1 --json databaseId -q '.[0].databaseId')"
```

- **Version** — `<next>-beta.<n>` from the last *stable* tag (`scripts/next-version.py beta`):
  with `v1.0.0` released, `bump=minor` cuts `v1.1.0-beta.1`; re-dispatching cuts `beta.2`, and
  so on. Beta tags never feed stable versioning — `release.yml` discovers the highest stable
  tag explicitly, ignoring `*-beta.*`.
- **Gate** — the same full gate as a stable release (frontend coverage + `mvn clean verify`),
  run on the dispatched branch.
- **Publish** — a plain `package` build (no signing, no Central), verified to embed all three
  deployables, then a GitHub **prerelease** carrying the all zip, the core jar and
  `SHA256SUMS`. Install it on a throwaway instance to test the branch.
- **Release notes** — supported by explicit `--notes-start-tag`: `beta.1` diffs from the last
  stable tag, later betas from the previous beta of the same base. Prerelease notes are disposable
  and never enter `CHANGELOG.md`; the stable release's notes diff from the previous stable tag.
- **Tagging** — the annotated tag points at the branch HEAD and **no commit is pushed to the
  branch**: the POM version bump happens only in the runner, so the artifacts carry the beta
  version while a checkout of the tag still shows `-SNAPSHOT` POMs. The branch is left exactly
  as it was, ready to re-dispatch or merge.
- The workflow file must exist on the dispatched branch (GitHub only offers branches containing
  it), so dispatch betas from branches cut after `beta.yml` landed on `main`.

### Required repository secrets

| Secret | Used for |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal user token name — also the switch that enables the upload |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal user token |
| `GPG_PRIVATE_KEY` | armoured private key that signs every artifact and POM |
| `GPG_PASSPHRASE` | passphrase for that key (`MAVEN_GPG_PASSPHRASE` for the plugin) |

`actions/setup-java` does not copy the secret values into `~/.m2/settings.xml`: it writes
`${env.MAVEN_CENTRAL_USERNAME}` and `${env.MAVEN_CENTRAL_PASSWORD}`, which Maven resolves from the
environment of the Maven process itself. Both variables are therefore passed to the
`Build (and stage on Maven Central)` step as well as to `Set up JDK 25`; missing them there makes
the publishing plugin send the literal placeholder and Central rejects the upload with `401`.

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

Missing `MAVEN_CENTRAL_USERNAME` does not fail the run: the workflow degrades to a GitHub-only
release and prints a `::warning::` saying so.

### Manual fallback

If the workflow cannot run, the same steps by hand:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
mvn -B versions:set -DnewVersion=1.0.1 -DgenerateBackupPoms=false
mvn -B clean verify
mvn -B -Prelease -DskipTests clean deploy     # signs and stages on Central
git add -A && git commit -m "release: v1.0.1"
git tag -a v1.0.1 -m "AEM Job Manager v1.0.1"
git push origin main v1.0.1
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

If the build fails with `401`, check the `central` server credentials. If it fails with
`Invalid signature`, check that the public key was published and that `gpg` is the same binary
Maven uses (`which gpg`, `gpg --version`).

### Publishing content packages

Maven Central is a Java library repository; AEM content packages are not the primary artifact. The
release workflow:

- attaches `aem-job-manager.all-<version>.zip`, `aem-job-manager.core-<version>.jar` and
  `SHA256SUMS` (covering both) to the GitHub Release;
- when `MAVEN_CENTRAL_USERNAME` is configured, stages the parent POM, the core bundle (with
  sources/javadoc) and the `all` package on the Central Portal. The `ui.apps` and `ui.config`
  packages are embedded in `all` and are not published on their own.

If a team needs a content-package coordinate from another repository, deploy the `all` zip to an
internal Nexus/Artifactory or GitHub Packages, with `<type>zip</type>` and
`<classifier>package</classifier>` in the consuming POM.

## GitHub Actions

Three workflows, with one full build per analysis run (plus the manual beta workflow):

- **`.github/workflows/sonarcloud.yml`** — the gate. Job *Build and analyze* runs
  `mvn -B verify org.sonarsource.scanner.maven:sonar-maven-plugin:sonar`, so the full reactor
  (frontend `npm ci`, typecheck, Vitest, JaCoCo ratchet, ArchUnit, DTO contract) and the Sonar
  analysis come from the same build, then uploads the installable `all` zip. It runs on **pull
  requests** (`opened`, `synchronize`, `reopened`), **pushes to `main`** and manual
  **`workflow_dispatch`**; the `main` run keeps Sonar's default-branch quality gate current after a
  merge. Its actions are pinned to full commit SHAs.
- **`.github/workflows/release.yml`** — the release. One manual dispatch with a `bump` input and
  the `github_release` / `maven_central` target checkboxes gates, versions, publishes the selected
  channels and moves `main` on; a release never depends on a green PR run.
- **`.github/workflows/beta.yml`** — the pre-release. One manual dispatch from any branch with a
  `bump` input gates and publishes a GitHub prerelease (`v<next>-beta.<n>`, all zip + core jar +
  checksums) without touching `main`, stable tags or Central. See *Beta releases* above.

There is deliberately no separate plain `mvn clean verify` workflow: it re-ran the same reactor a
second time per commit and analysed nothing. A runner starts from a fresh checkout, so the Sonar
job needs no `clean` either.

```yaml
name: SonarQube
on:
  pull_request:
    types: [opened, synchronize, reopened]
  push:
    branches: [main]
  workflow_dispatch:
jobs:
  build:
    name: Build and analyze
    runs-on: ubuntu-latest
    timeout-minutes: 30
    steps:
      - uses: actions/checkout@34e114876b0b11c390a56381ad16ebd13914f8d5 # v4.3.1
        with: { fetch-depth: 0 }
      - uses: actions/setup-java@c1e323688fd81a25caa38c78aa6df2d33d3e20d9 # v4.8.0
        with: { distribution: temurin, java-version: 25 }
      - uses: SonarSource/sonarqube-auth-action@b372e2c2930aadfcc4f4399446da1e12772709ad # v1.2.0
        id: auth
      - run: >-
          mvn -B verify org.sonarsource.scanner.maven:sonar-maven-plugin:sonar
          -Dsonar.organization=${{ steps.auth.outputs.organization }}
          -Dsonar.projectKey=${{ steps.auth.outputs.project-key }}
```

The release workflow is `workflow_dispatch` only, with a `bump` input (`patch`, `minor` or `major`)
relative to the last `v*` tag; it computes the version, runs `mvn versions:set`, builds and tags, and
requires the `central` credentials and GPG key as repository secrets. Never publish from a pull
request.

Required secrets for a Central release:

| Secret | Purpose |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal token name. Also the switch: when it is empty the workflow degrades to a GitHub-only release |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal token value |
| `GPG_PRIVATE_KEY` | Armoured signing key |
| `GPG_PASSPHRASE` | Key passphrase |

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
| `verify` | The SPA type-checks, Vitest coverage meets `vitest.config.ts`, `ci/quarantine-list.sh` lists the quarantined tests (it always exits 0, so this is a listing, not a gate), the DTO fixture exists | That the Java suites ran — `build` does that |
| `publish` | Artifacts, checksums and a manifest are produced; a `-SNAPSHOT` is refused when publishing; with `AJM_PUBLISH=1` it runs `mvn -Prelease deploy` | That a consumer can install them |

The UI gates that need a browser (`npm run e2e`, axe, visual snapshots) are deliberately **not** in
`mvn verify`: they need a running instance and a browser build. Run them before a release and paste
the result into the release notes.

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
