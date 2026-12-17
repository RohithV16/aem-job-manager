# Modules and deployment

What the reactor builds, what the installable package carries, and what is deliberately outside it.
Read this before changing a module's packaging or adding a job to CI.

## The five modules

```mermaid
flowchart LR
    FE["ui.frontend<br/>React + Vite build"] -->|"publishes clientlib into"| UA["ui.apps<br/>content package"]
    CORE["core<br/>OSGi bundle"] --> ALL["all<br/>installable content package"]
    UA --> ALL
    UC["ui.config<br/>OSGi configs + repoinit"] --> ALL
    DOCS["docs/dispatcher/<br/>fragment customers copy"] -.->|"included by"| CD["Customer dispatcher<br/>(pipeline code, not packaged)"]
```

| Module | Packaging | Role | Inside the `all` package? |
| --- | --- | --- | --- |
| `core` | OSGi bundle (jar) | services, models, servlets, audit | **yes** — `<app>/install/aem-job-manager.core-<v>.jar` |
| `ui.apps` | content package (zip) | components, clientlib, dashboard page, API resource nodes | **yes** — embedded as a nested package |
| `ui.config` | content package (zip) | OSGi configs, repoinit, service-user mapping | **yes** — embedded as a nested package |
| `ui.frontend` | pom | React build; output is copied into `ui.apps`' clientlib | **no** |
| `all` | content package (zip) | the installable artifact | — |

Verified from the built package:

```
jcr_root/apps/aem-job-manager/install/aem-job-manager.core-<v>.jar
jcr_root/apps/aem-job-manager-packages/application/install/aem-job-manager.ui.apps-<v>.zip
jcr_root/apps/aem-job-manager-packages/application/install/aem-job-manager.ui.config-<v>.zip
META-INF/vault/filter.xml
```

## The one module that is not part of a deployment

**`ui.frontend` is build-time only.** It is a `pom` module that runs the Vite build; its output is
written into `ui.apps/src/.../clientlibs` and travels inside `ui.apps`. Nothing from `ui.frontend`
is installed.

So a deployment is: **one package (`all`) carrying one bundle and two content packages.** The
frontend module is a build step; removing it from the build breaks the clientlib even though it
is never deployed itself.

Filter roots are declared per package (each `filter.xml` inlines the immediate parents it
installs into); the platform-provided ancestor roots are declared once as `validRoots` in the
parent POM's FileVault validator settings. There is no repository-structure package.

Two directories sit beside the modules and are also not part of a deployment:

| Directory | What it is |
| --- | --- |
| `docs/` | Living documentation, diagrams, brand assets and the dispatcher fragment; nothing here is packaged |
| `scripts/` | Release/CI helpers (`release-gate.sh`, `next-version.py`, `quarantine-list.sh`, `rollback-drill.sh`, `sonar.sh`); nothing here is packaged |

The dispatcher filter fragment is **not** a module: it lives in `docs/dispatcher/` for customers
to copy into their own dispatcher configuration (see that folder's README). Dispatcher
configuration is pipeline code on AEMaaCS and is never installed by uploading the `all` zip.

## Building only what the package needs

```bash
# the package and its dependencies only, skipping the rest of the reactor
mvn -B -ntp clean package -pl all -am
```

## Release

`.github/workflows/release.yml` is a **manual** `workflow_dispatch` with a `bump` input (`patch`,
`minor`, `major`) relative to the last stable `v*` tag and two publish targets, `github_release` and
`maven_central` (at least one required). It runs the frontend and Maven gates first, computes the
next version, moves every POM with `mvn versions:set`, builds (staging on Maven Central when
`maven_central` is selected and credentials exist), verifies that all three deployables are
**embedded** in the `all` zip (not merely referenced), writes `SHA256SUMS` over the `all` zip and
the core jar, commits and tags the release, attaches the `all` zip, core jar and `SHA256SUMS` to the
GitHub Release when `github_release` is selected, then commits the next `-SNAPSHOT` version to
`main`. A separate `.github/workflows/beta.yml` cuts branch prereleases (`vX.Y.Z-beta.N`) without
touching `main` or Maven Central. See [release.md](../contributing/release.md).

`scripts/sonar.sh` re-publishes the static-analysis and coverage figures to a local SonarQube; it
passes absolute report paths because Sonar resolves this repository as a multi-module project and
silently drops relative coverage paths.

## Brand assets

`docs/website-assets/` holds the canonical product icon, banner and dashboard screenshots
(`docs/website-assets/brand/README.md` documents the pack). The marketing page that once consumed
them was removed in the repository-slimming pass; the assets stay as the canonical brand material
for the dashboard and any future site.

## Publishing to Maven Central

A private repository does not prevent publishing. Central needs:

1. A **verified namespace**. `io.github.<username>` is proven once, with a public throwaway repository
   named after the verification key; that proof is per account, not per project, so an account that
   already publishes under `io.github.rohithv16` is done.
2. `distributionManagement` pointing at the Central Portal, and the publishing plugin.
3. A GPG signature for every artifact, plus `sources` and `javadoc` jars for library artifacts.
4. Credentials in CI as secrets — never in the POM.

The installable artifact here is the `all` zip, which belongs on GitHub Releases beside the source
tag and is published to Maven Central as `io.github.rohithv16:aem-job-manager.all`; the `core` jar
is published alongside it so other AEM projects can compile against the API, with the parent POM
both inherit from. `ui.apps` and `ui.config` are embedded in `all` and are not published on their
own; `ui.frontend` is build-time only. All of them are produced by the same release run.
`1.0.2` is the current Central release (verified 2026-12-17). GitHub Release tags are also buildable
through JitPack from the first tag that includes `jitpack.yml` — the next release onward; `v1.0.1`
and `v1.0.2` predate it.
