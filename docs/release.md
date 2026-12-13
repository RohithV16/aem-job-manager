# Release and distribution

## Coordinates

| Artifact | Coordinates | Where |
| --- | --- | --- |
| Parent POM | `io.github.rohithv16:aem-job-manager` | Maven Central |
| Core bundle | `io.github.rohithv16:aem-job-manager.core` | Maven Central + GitHub |
| All package | `io.github.rohithv16:aem-job-manager.all` (zip) | GitHub Releases; optional Central |
| UI apps | `io.github.rohithv16:aem-job-manager.ui.apps` (zip) | GitHub / project dependency |
| UI config | `io.github.rohithv16:aem-job-manager.ui.config` (zip) | GitHub / project dependency |

The supported install artifact is the **`all` zip**. Maven Central is used for the Java bundle and
the parent POM so other AEM projects can compile against the API and inherit the build metadata.

## Versioning

- `1.0.0-SNAPSHOT` on `main` while developing.
- Release versions are immutable tags: `1.0.0`, `1.0.1`, `1.1.0`.
- A release changes the POM version, builds with the `release` profile, creates a git tag and a
  GitHub Release, then moves `main` back to the next `-SNAPSHOT`.

Do not deploy a `-SNAPSHOT` to Maven Central. Staging repositories reject it.

## GitHub Release

1. Set the version:

   ```bash
   mvn -B versions:set -DnewVersion=1.0.0 -DgenerateBackupPoms=false
   ```

2. Build and verify:

   ```bash
   export JAVA_HOME=/opt/homebrew/opt/openjdk@25
   mvn -B clean verify
   ```

3. Commit, tag, push:

   ```bash
   git add -A
   git commit -m "Release 1.0.0"
   git tag -a v1.0.0 -m "AEM Job Manager 1.0.0"
   git push origin main v1.0.0
   ```

4. Create the GitHub Release and attach:

   - `all/target/aem-job-manager.all-1.0.0.zip`
   - `core/target/aem-job-manager.core-1.0.0.jar`
   - a `SHA256SUMS` file

   ```bash
   sha256sum all/target/aem-job-manager.all-1.0.0.zip \
             core/target/aem-job-manager.core-1.0.0.jar > SHA256SUMS
   gh release create v1.0.0 \
     all/target/aem-job-manager.all-1.0.0.zip \
     core/target/aem-job-manager.core-1.0.0.jar \
     SHA256SUMS \
     --title "AEM Job Manager 1.0.0" --notes-file CHANGELOG.md
   ```

5. Move `main` to the next snapshot:

   ```bash
   mvn -B versions:set -DnewVersion=1.0.1-SNAPSHOT -DgenerateBackupPoms=false
   git commit -am "Start 1.0.1-SNAPSHOT"
   git push
   ```

## Maven Central

### One-time setup

1. Verify the `io.github.rohithv16` namespace in the Sonatype Central Portal.
2. Create a GPG key and publish the public key:

   ```bash
   gpg --full-generate-key
   gpg --keyserver keyserver.ubuntu.com --send-keys <KEY_ID>
   ```

3. Add a `central` server to `~/.m2/settings.xml`:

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

### Deploy

The release profile attaches the GPG signature and the Central publishing extension. To publish a
resolvable `all` package as a Maven dependency, deploy the **whole reactor**:

```bash
mvn -B -Prelease clean deploy
```

That publishes the parent POM, the core bundle with sources/javadoc, and the content-package zips.
If you only need the core API on Central, `mvn -B -Prelease -pl core -am clean deploy` is enough,
but then `aem-job-manager.all` is not resolvable as a Maven dependency and consumers must use the
GitHub release zip.

The Central plugin is configured with `autoPublish=false`: the deployment is uploaded to the
Central Portal and must be reviewed and published there. That extra click is intentional — it
prevents an accidental release after a CI run.

If the build fails with `401`, check the `central` server credentials. If it fails with
`Invalid signature`, check that the public key was published and that `gpg` is the same binary
Maven uses (`which gpg`, `gpg --version`).

### Publishing content packages

Maven Central is a Java library repository; AEM content packages are not the primary artifact. Two
options:

1. **Recommended:** attach the `all`, `ui.apps` and `ui.config` zips to the GitHub Release and let
   consumers download or use a package dependency.
2. If a team needs a Maven coordinate, deploy the `all` zip to an internal Nexus/Artifactory or
   GitHub Packages, with `<type>zip</type>` and `<classifier>package</classifier>` in the consuming
   POM.

## GitHub Actions

Two workflows, and the build happens **once**:

- **`.github/workflows/sonarcloud.yml`** — the gate. Job *Build and analyze* runs
  `mvn -B verify org.sonarsource.scanner.maven:sonar-maven-plugin:sonar`, so the full reactor
  (frontend `npm ci`, typecheck, Vitest, JaCoCo ratchet, ArchUnit, DTO contract) and the Sonar
  analysis come from the same build, then uploads the installable `all` zip. It runs on every pull
  request and on pushes to `main`.
- **`.github/workflows/release.yml`** — the release. A tag (or a manual dispatch naming one) runs
  its own gate and publishes the `all` package, so a release never depends on a green PR run.

There is deliberately no separate plain `mvn clean verify` workflow: it re-ran the same reactor a
second time per commit and analysed nothing. A runner starts from a fresh checkout, so the Sonar
job needs no `clean` either.

```yaml
name: SonarQube
on:
  push:
    branches: [main]
  pull_request:
    types: [opened, synchronize, reopened]
jobs:
  build:
    name: Build and analyze
    runs-on: ubuntu-latest
    timeout-minutes: 30
    steps:
      - uses: actions/checkout@v4
        with: { fetch-depth: 0 }
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '25' }
      - uses: SonarSource/sonarqube-auth-action@v1.2
        id: auth
      - run: >-
          mvn -B verify org.sonarsource.scanner.maven:sonar-maven-plugin:sonar
          -Dsonar.organization=${{ steps.auth.outputs.organization }}
          -Dsonar.projectKey=${{ steps.auth.outputs.project-key }}
```

A release workflow should be `workflow_dispatch` only, with a `version` input, and should require
the `central` credentials and GPG key as repository secrets. Never publish from a pull request.

Required secrets for a Central release:

| Secret | Purpose |
| --- | --- |
| `CENTRAL_USERNAME` | Central Portal token user |
| `CENTRAL_PASSWORD` | Central Portal token |
| `MAVEN_GPG_PRIVATE_KEY` | Armoured signing key |
| `MAVEN_GPG_PASSPHRASE` | Key passphrase |

## Checksums

Always publish `SHA256SUMS` with the GitHub release. AEM administrators should verify the zip before
uploading it to a production environment:

```bash
shasum -a 256 -c SHA256SUMS
```

## Compatibility

| AEM Job Manager | AEM SDK | Java | React |
| --- | --- | --- | --- |
| 1.0.x | 2026.10+ | 25 toolchain, 21 bytecode | 19 |

The default build targets Java 21 bytecode for AEM SDK compatibility while using the Java 25
toolchain. Use `-Pjava25` when every target environment is on the Java 25 runtime. The 1.x line
targets the 2026.10+ SDK.

## Three-stage release gate

The gate is scripted, and each stage fails independently so a broken verify cannot publish and a
broken publish does not hide a green build:

```bash
scripts/release-gate.sh build     # clean install, no deploy
scripts/release-gate.sh verify    # full reactor: tests, coverage ratchet, ArchUnit, contract, axe-free unit gate
scripts/release-gate.sh publish   # SHA256SUMS + manifest into target/release/
```

Stages are sequential and each writes its own log under `target/release-gate/`. `publish` refuses to
run unless `verify` produced a receipt for the same commit, so a hand-run publish after a failed
verify is not possible by accident.

### What each stage proves

| Stage | Proves | Does not prove |
| --- | --- | --- |
| `build` | The reactor compiles and packages every module offline | That behaviour is correct |
| `verify` | Tests pass, coverage is at or above the measured floor, no `sling.servlet.paths` exists, DTO↔TS agree | That the UI renders on a real instance |
| `publish` | Artifacts, checksums and a manifest are produced | That a consumer can install them |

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
