---
title: "Modules and deployment"
description: "Which modules ship inside the all package and which are build-time only."
category: "Architecture and security"
order: 2
---
# Modules and deployment

What the reactor builds, what the installable package carries, and what is deliberately outside it.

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

The `all` zip contains:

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

So a deployment is: **one package (`all`) carrying one bundle and two content packages.**

Each package declares its own filter roots in `filter.xml`; the platform-provided ancestor roots
are listed once as `validRoots` in the parent POM's FileVault validator settings. There is no
repository-structure package.

Two directories sit beside the modules and are also not part of a deployment:

| Directory | What it is |
| --- | --- |
| `docs/` | Living documentation, diagrams, brand assets and the dispatcher fragment; nothing here is packaged |
| `scripts/` | Release/CI, local-deploy and uninstall helpers (`release-gate.sh`, `deploy-local.sh`, `install-job-manager-package.sh`, `next-version.py`, `quarantine-list.sh`, `rollback-drill.sh`, `cleanup-scheduled-jobs.sh`, `sonar.sh`, `sonar-local.sh`, `test_next_version.py`); nothing here is packaged |

The dispatcher filter fragment is **not** a module: it lives in `docs/dispatcher/` for customers
to copy into their own dispatcher configuration (see that folder's README). Dispatcher
configuration is pipeline code on AEMaaCS and is never installed by uploading the `all` zip.

## Release

`.github/workflows/release.yml` is a **manual** `workflow_dispatch` with a `bump` input (`patch`,
`minor`, `major`) relative to the last stable `v*` tag, two publish targets, `github_release` and
`maven_central` (at least one required), and an optional `release_tag` input to rebuild and stage an
existing stable tag. It runs the frontend and Maven gates first, computes the next version, moves
every POM with `versions:set`, builds (staging on Maven Central when `maven_central` is selected and
credentials exist), verifies that all three deployables are **embedded** in the `all` zip (not
merely referenced), writes `SHA256SUMS` over the `all` zip and the core jar, rewrites the Maven
Central `<version>` snippets in `README.md` and `docs/reference/library-consumers.md`, commits and
tags the release, attaches the `all` zip, core jar and `SHA256SUMS` to the GitHub Release when
`github_release` is selected, then commits the next `-SNAPSHOT` version to `main`. A separate
`.github/workflows/beta.yml` cuts
branch prereleases (`vX.Y.Z-beta.N`) without touching `main` or Maven Central. See
[release.md](../contributing/release.md).

## Publishing to Maven Central

The installable artifact is the `all` zip, published to GitHub Releases beside the source tag and
to Maven Central as `io.github.rohithv16:aem-job-manager.all`; `aem-job-manager.core` is published
alongside it so other AEM projects can compile against the API. Both inherit from the published
parent POM. `ui.apps` and `ui.config` are embedded in `all` and are not published on their own;
`ui.frontend` is build-time only. `1.1.2` is the current tagged release (2026-12-20); `1.0.2` is the latest verified Maven Central publication.

Central needs a verified `io.github.rohithv16` namespace, the `central-publishing-maven-plugin` in
the release profile, a GPG signature per artifact plus sources/javadoc jars for the library, and
credentials in CI as secrets — never in the POM. The full setup is in
[release.md](../contributing/release.md).

## Brand assets

`docs/website-assets/` holds the canonical product icon, banner and dashboard screenshots
(`docs/website-assets/brand/README.md` documents the pack).
