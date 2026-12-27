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
| `core` | OSGi bundle (jar) | services, models, servlets, audit (exports `api`, `audit`, `config`, `model`, `security`, `service`) | **yes** — `/apps/aem-job-manager/install/aem-job-manager.core-<v>.jar` |
| `ui.apps` | content package (zip) | components, clientlib, dashboard page, API resource nodes, Tools nav entry | **yes** — embedded as a nested package |
| `ui.config` | content package (zip) | OSGi configs (queue, author logger, repoinit, service-user mapping) | **yes** — embedded as a nested package |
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
written into `ui.apps/src/.../clientlibs` and travels inside `ui.apps`. No separate `ui.frontend`
artifact is installed — only its compiled assets inside `ui.apps`.

So a deployment is: **one package (`all`) carrying one bundle and two content packages.**
`all/pom.xml` sets `<cloudManagerTarget>author</cloudManagerTarget>`; `ui.apps` and `ui.config` set
`none`, so they install only as nested packages inside `all`. To embed `aem-job-manager.all` in your
own Cloud Manager project, declare the `<type>zip</type>` dependency (in `all/pom.xml` or inherited
from the parent POM), add a FileVault `<embedded>` entry in the consumer `all` module targeting an
install folder under `/apps/<project>-packages/application/install`, and add a matching
`<filter root>` in `filter.xml`; see
[install.md — Embed in your AEM project](../getting-started/install.md#embed-in-your-aem-project).

Each package declares its own filter roots in `filter.xml`; the ancestor roots are listed once as
`validRoots` in the parent POM's FileVault validator settings. There is no repository-structure
package.

Two top-level directories covered here sit beside the modules and are also not part of a deployment
(the repository also contains `site/`, `.github/` and `.cloudmanager/`, which are never packaged):

| Directory | What it is |
| --- | --- |
| `docs/` | Living documentation, diagrams, brand assets and the dispatcher fragment; nothing here is packaged |
| `scripts/` | Release/CI, local-deploy and uninstall helpers (`release-gate.sh`, `deploy-local.sh`, `install-job-manager-package.sh`, `next-version.py`, `quarantine-list.sh`, `rollback-drill.sh`, `cleanup-scheduled-jobs.sh`, `sonar.sh`, `sonar-local.sh`, `test_next_version.py`); nothing here is packaged |

The dispatcher filter fragment is **not** a module: it lives in `docs/dispatcher/` for customers
to copy into their own dispatcher configuration (see
[docs/dispatcher/README.md](../dispatcher/README.md)). Dispatcher configuration is pipeline code on
AEMaaCS and is never installed by uploading the `all` zip.

## Release

`.github/workflows/release.yml` is a **manual** `workflow_dispatch` with a `bump` input (`patch`,
`minor`, `major`) relative to the last stable `v*` tag and the `github_release` / `maven_central`
publish targets (at least one required). The workflow runs the frontend and Maven gates, versions
the POMs, publishes the selected channels (Central publication waits until live and fails on missing
or rejected credentials before the build), verifies the `all` zip embeddings and checksums, updates
the changelog and docs, commits and tags, creates the GitHub Release when selected, and advances
`main` to the next `-SNAPSHOT`. Backfilling an already-tagged version on Maven Central is
out-of-band — `release.yml` only releases the version it computes from `bump`. A separate
`.github/workflows/beta.yml` cuts branch prereleases (`vX.Y.Z-beta.N`) without touching `main` or
Maven Central.

The full step-by-step workflow, channel independence, secrets and Maven Central setup are in
[release.md](../contributing/release.md) and
[release-reference.md](../contributing/release-reference.md).

## Publishing to Maven Central

The installable artifact is the `all` zip, published to each selected channel: GitHub Releases
beside the source tag and/or Maven Central as `io.github.rohithv16:aem-job-manager.all`;
`aem-job-manager.core` is published
alongside it so other AEM projects can compile against the API. Both inherit from the published
parent POM. `ui.apps` and `ui.config` are embedded in `all` and are not published on their own;
`ui.frontend` is build-time only. GitHub Releases and Maven Central are independent channels and can
be at different versions: `1.1.5` is the current tagged release (2026-12-26);
`1.1.5` is the latest Maven Central release (Maven Central can lag GitHub Releases).

Central needs a verified `io.github.rohithv16` namespace, the `central-publishing-maven-plugin` in
the release profile, a GPG signature per artifact plus sources/javadoc jars for the library, and
credentials in CI as secrets — never in the POM. The full setup is in
[Release reference — Maven Central](../contributing/release-reference.md#maven-central).

## Upgrade and uninstall persistence

In Cloud Manager pipelines and local package upgrades, replacing `aem-job-manager.all` preserves
runtime data under `/var/aem-job-manager` and shared views under `/conf/aem-job-manager`. Full
uninstall requires removing scheduled jobs and any retained `/var` or `/conf` data manually if
desired (see [Operations](../operations/operations.md)).

## Brand assets

`docs/website-assets/` holds the canonical product icon, banner, dashboard and console screenshots
and videos ([brand README](../website-assets/brand/README.md) and
[console media README](../website-assets/console/README.md) document the packs).
