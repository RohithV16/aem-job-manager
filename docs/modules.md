# Modules and deployment

What the reactor builds, what the installable package carries, and what is deliberately outside it.
Read this before changing a module's packaging or adding a job to CI.

## The seven modules

| Module | Packaging | Role | Inside the `all` package? |
| --- | --- | --- | --- |
| `core` | OSGi bundle (jar) | services, models, servlets, audit | **yes** — `<app>/install/aem-job-manager.core-<v>.jar` |
| `ui.apps` | content package (zip) | components, clientlib, dashboard page, API resource nodes | **yes** — embedded as a nested package |
| `ui.config` | content package (zip) | OSGi configs, repoinit, service-user mapping | **yes** — embedded as a nested package |
| `ui.apps.structure` | content package (zip) | repository structure / filter rules used to *validate* the above | **no** |
| `ui.frontend` | pom | React build; output is copied into `ui.apps`' clientlib | **no** |
| `dispatcher` | pom | dispatcher configuration, deployed by Cloud Manager | **no** |
| `all` | content package (zip) | the installable artifact | — |

Verified from the built package:

```
jcr_root/apps/aem-job-manager/install/aem-job-manager.core-<v>.jar
jcr_root/apps/aem-job-manager-packages/application/install/aem-job-manager.ui.apps-<v>.zip
jcr_root/apps/aem-job-manager-packages/application/install/aem-job-manager.ui.config-<v>.zip
META-INF/vault/filter.xml
```

## The three modules that are not part of a deployment

**`dispatcher` is a separate deployment, not part of this package.** Cloud Manager reads the
dispatcher configuration from its own artifact; nothing under `dispatcher/` can be installed by
uploading the `all` zip. A change there goes live only through the pipeline's dispatcher step.

**`ui.frontend` is build-time only.** It is a `pom` module that runs the Vite build; its output is
written into `ui.apps/src/.../clientlibs` and travels inside `ui.apps`. Nothing from `ui.frontend`
is installed.

**`ui.apps.structure` is a validation input.** It is declared as `repositoryStructurePackage` so the
FileVault plugin can check that the filter rules of `ui.apps` and `ui.config` do not collide with
the platform or with each other (`NON_EXTENSIBLE`). It is not embedded, and installing it would add
only filter metadata.

So a deployment is: **one package (`all`) carrying one bundle and two content packages.** The other
three modules are build steps, and removing any of them from the build breaks something even though
none of them is deployed.

Two directories sit beside the modules and are also not part of a deployment:

| Directory | What it is |
| --- | --- |
| `load/` | The load-test harness and its own README; run it against a throwaway instance |
| `ci/` | Helper scripts for CI (for example `quarantine-list.sh`); nothing here is packaged |

## Building only what the package needs

```bash
# everything except the dispatcher configuration (the package, plus its build prerequisites)
mvn -B -ntp clean verify -pl '!dispatcher'

# the package and its dependencies only, skipping the rest of the reactor
mvn -B -ntp clean package -pl all -am
```

`-pl '!dispatcher'` is safe for a package build and is what a package-only CI job should use; the
dispatcher still needs its own pipeline step, because a dispatcher change that never reaches the
pipeline silently does nothing.

## Release

`.github/workflows/release.yml` is a **manual** `workflow_dispatch` with a `bump` input (`patch`,
`minor`, `major`) relative to the last `v*` tag. It runs the full gate first, computes the next
version, moves every POM with `mvn versions:set`, builds (staging on Maven Central when credentials
exist), verifies that all three deployables are **embedded** in the `all` zip (not merely
referenced), writes `SHA256SUMS`, commits and tags the release, attaches the `all` zip and
`SHA256SUMS` to the GitHub Release, then commits the next `-SNAPSHOT` version to `main`. It refuses
a tag that already exists; there is no separate tag/POM disagreement gate because the workflow
derives the version itself from the last tag and the POM.

`scripts/sonar.sh` re-publishes the static-analysis and coverage figures to a local SonarQube; it
passes absolute report paths because Sonar resolves this repository as a multi-module project and
silently drops relative coverage paths.

## The website

`site/` is the product page: static HTML, CSS and two PNGs, no build step and no external requests.
It is deployed to Vercel by `.github/workflows/deploy-site.yml` on any change under `site/`. The
served URL is the Vercel project's domain (it is not recorded in this repository); the page itself
links to `../docs/*`, which only resolves when the docs are served from the same root, so those
links are intentionally kept in-page — the docs ship with the repository.

GitHub Pages is not used: it does not serve **private** repositories on the Free plan. The Pages
deployment would succeed, the artifact would be correct, and the URL would still 404 — a plan limit,
not a pipeline bug. Vercel's free tier serves the same directory from a private repository.

Deployment needs three repository secrets: `VERCEL_TOKEN`, `VERCEL_ORG_ID` and `VERCEL_PROJECT_ID`.
Until they exist the workflow skips with a notice rather than failing every push.

## Publishing to Maven Central

A private repository does not prevent publishing. Central needs:

1. A **verified namespace**. `io.github.<username>` is proven once, with a public throwaway repository
   named after the verification key; that proof is per account, not per project, so an account that
   already publishes under `io.github.rohithv16` is done.
2. `distributionManagement` pointing at the Central Portal, and the publishing plugin.
3. A GPG signature for every artifact, plus `sources` and `javadoc` jars for library artifacts.
4. Credentials in CI as secrets — never in the POM.

The installable artifact here is the `all` zip, which belongs on GitHub Releases beside the source
tag; the `core` jar is the piece worth publishing to Central for other AEM projects to compile
against. Both can be produced by the same release run.
