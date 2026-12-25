---
title: "Development"
description: "Toolchain, modules, build and publish loop, frontend workflow and the gates a pull request must pass."
category: "Contributing"
order: 1
---
# Development

Toolchain, module layout, the React console and the gates a pull request has to pass. For what the
system does, read [architecture.md](../architecture/architecture.md); for deployment and runtime
behavior, [operations.md](../operations/operations.md); for the commands themselves, read the
workflow files under `.github/workflows/`.

## Toolchain

| Component | Version | Where it is pinned |
| --- | --- | --- |
| JDK (build) | 21 (JDK 25 also accepted) | `maven-enforcer-plugin`: `requireJavaVersion [21,)` |
| JDK (local AEM SDK runtime) | 21 | the SDK's own requirement, not the build's |
| Maven | 3.9+ | `requireMavenVersion [3.9.0,)` |
| AEM SDK (target instance) | 2026.10+ | not pinned by the build; see [install.md](./install.md) |
| AEM SDK API (compile) | `2026.3.25194.20260330T181734Z-260300` | `aem.sdk.api` in the root `pom.xml` |
| Node | 22.23.3 (CI e2e/release use 24) | `node.version` in the root `pom.xml` |
| npm | 10.9.0 | `npm.version` in the root `pom.xml` |
| React / Vite / TypeScript | 19 / 7 / 5.7 | `ui.frontend/package.json` |

Node is only needed if you work in `ui.frontend` directly. The Maven build downloads its own copy
into `ui.frontend/node/` (gitignored) through `frontend-maven-plugin`. Note that `sonarcloud.yml`
uses Node 22, while `e2e-mock.yml`, `release.yml`, and `scripts/release-gate.sh` use Node 24.

### Quickstart

```bash
mvn -B -ntp clean verify                           # Full reactor gate
./scripts/deploy-local.sh                          # Deploy local SNAPSHOT to http://localhost:4502
(cd ui.frontend && npm run dev)                    # Dev server at http://localhost:5173/?mock
(cd ui.frontend && npm run e2e:mock)               # Hermetic Playwright mock suite (no AEM needed)
```

## Java versions

The build targets Java 21 bytecode — and pins `.cloudmanager/java-version` to `21` — because that
is the combination every AEMaaCS environment runs by default, so Cloud Manager does not opt the
environment into the Java 25 runtime. A JDK 25 installation can build the project locally;
`.cloudmanager/java-version` is the only thing that decides the pipeline's JDK.

| Property / profile | Effect |
| --- | --- |
| `maven.compiler.release` (default `21`) | bytecode level of the bundle |
| Maven profile `java25` | sets `maven.compiler.release=25` |
| Maven profile `java21` | explicit alias for the default |

If `JAVA_HOME` points at a JDK older than 21, the build stops before compiling anything with an
enforcer message naming Java 21.

**The local trap:** a bundle built with the Java 25 profile declares `osgi.ee` `version=25`. An SDK
running on Java 21 keeps that bundle `Installed` and never resolves it: the console page still loads
from `ui.apps`, and every endpoint under `jcr:content/api` answers `404`, because no exporter or
servlet is registered for the resource types. Nothing in the build warns you. Use the default
(Java 21 bytecode) against a local SDK, and the `java25` profile only when the target environment has
opted into the Java 25 runtime.

## Modules

| Module | Produces |
| --- | --- |
| `ui.frontend` | frontend dependency install, build and clientlib publish; output is copied into `ui.apps`' clientlib |
| `core` | `core/target/aem-job-manager.core-<version>.jar`, OSGi metadata written by bnd |
| `ui.apps` | content package: page, components, clientlib, API resource nodes |
| `ui.config` | content package: OSGi configs, repoinit, service-user mapping |
| `all` | `all/target/aem-job-manager.all-<version>.zip` — the installable artifact |

The dispatcher filter fragment is documentation in `docs/dispatcher/`, not a Maven module and not
part of `all`; it is copied into the customer's own dispatcher pipeline (see
[modules.md](../architecture/modules.md)).

Module responsibilities and what is deliberately outside the package are in
[modules.md](../architecture/modules.md).

## Build and publish

CI builds and verifies the project. `.github/workflows/release.yml` is manual (`workflow_dispatch`)
and publishes the `all` zip, core jar and `SHA256SUMS` to GitHub Releases and/or publishes the
parent POM, `core` and `all` to Maven Central when `maven_central` is selected (the `release` profile
auto-publishes and waits until live). The channels are independent: GitHub Releases can be ahead
while Maven Central stays at its last published version until a release run selects `maven_central`.
See [release.md](../contributing/release.md) for the release path and [install.md](./install.md) for
consuming an installed package or embedding it in a project.

For local work, `scripts/deploy-local.sh` builds the `all` package and installs the current tree on a
local SDK; `scripts/install-job-manager-package.sh` installs a GitHub release. Both default to
`http://localhost:4502` with `admin:admin` and accept `-p` / `--port` and `--host` flags plus
`AEM_HOST`, `AEM_PORT`, `AEM_USER` and `AEM_PASSWORD` environment overrides (the password is never
printed); see each script's `--help`.

The generated clientlib assets under `ui.apps/.../clientlibs/jobmanager-dashboard/` are not checked
in: the Maven build runs the frontend build before packaging, so a frontend change never needs a
separate copy step.

## Frontend loop

The frontend is React 19 + TypeScript with Vite. `ui.frontend/package.json` scripts cover development
server, typecheck, unit tests, coverage, build, preview and Playwright end-to-end suites; the
[frontend architecture doc](../architecture/frontend.md) explains where code belongs and how the
clientlib is published, and [testing.md](../contributing/testing.md) lists what each suite proves.

Node is provisioned by the Maven build into `ui.frontend/node/`. For a standalone frontend workflow,
use that Node on the path. In development, Vite proxies the console API and CSRF endpoint to
`http://localhost:4502`, so a running SDK is the default target; adding `?mock` (for example
`http://localhost:5173/?mock`) serves the in-memory fixtures from `src/api/mock.ts` with no instance
at all. Mock mode is development-only (the branch is compiled out of production builds), enabled by
query parameter rather than environment variable, and the console preserves `mock` across navigation.

The mock Playwright project is hermetic: it starts Vite and needs no AEM instance. The live projects
need the `all` package installed and **throw instead of skipping** when the instance is unreachable
or has no jobs. They remain outside the Maven build; a green reactor does not prove the deployed UI
rendered. `.github/workflows/e2e-mock.yml` runs the hermetic suite, including the `@visual` specs,
on every pull request and push to `main`; both `-mock-darwin` and `-mock-linux` baselines are
committed so mock visual regression gates in CI (see [testing.md](../contributing/testing.md)).

## Tests

| Suite | Location | Runs in |
| --- | --- | --- |
| JUnit 6 (Jupiter) + AEM Mocks + Mockito | `core/src/test/java` | Maven `verify` |
| Architecture rules (source scans) | `ArchitectureRulesTest` | Maven `verify` |
| DTO ↔ TypeScript contract (Java half) | `DtoContractTest` | Maven `verify` |
| DTO ↔ TypeScript contract (TS half) | `ui.frontend/src/test/dtoContract.test.ts` | Vitest run |
| Vitest component and unit tests | `ui.frontend/src/**/*.test.ts(x)` | Maven `verify` and Vitest |
| Playwright `mock` (hermetic) | `ui.frontend/e2e/mock` | CI (no AEM); outside the reactor |
| Playwright live `normal`/`visual`/`api`/`webkit`/`firefox` | `ui.frontend/e2e` | outside Maven and CI; needs a running AEM instance (defaults to local SDK) |

Surefire pins every test JVM to UTC, `en_US` and UTF-8; `DeterminismTest` guards the UTC/locale pins.
A date assertion must not depend on the workstation's timezone.

`@Tag("quarantine")` excludes a test from the default run. A quarantined test carries an owner and an
expiry in the javadoc above the tag; it rejoins the default suite by losing the tag, not by being
deleted. `scripts/quarantine-list.sh` lists the current quarantined tests. Run them deliberately with
`mvn -Pquarantine test`.

## Gates

The Maven `verify` lifecycle in CI is the gate. It covers compilation at the enforcer's JDK level,
the Java test suite, the JaCoCo ratchet in `core/pom.xml`, `ArchitectureRulesTest` (6 rules: no
`sling.servlet.paths` / `@SlingServletPaths`, every servlet/filter using
`@SlingServletResourceTypes` / `@SlingServletFilter`, one HTTP verb per array entry in
`methods`, legal slash-separated `JOB_TOPIC` values, `ResourceResolver` banned in `config` and
`util` — `model` is intended too but currently skipped because it is not in `LAYERS` — and no new
layer dependency), `DtoContractTest`, FileVault package validation, HTL validation with
warnings as errors, the `aemanalyser` `project-analyse` run in `all`, and the frontend dependency
audit, build, typecheck, Vitest coverage thresholds and contract test.

`.github/workflows/sonarcloud.yml` runs that build with the Sonar scan on pull requests and manual
dispatches (merges to `main` do not trigger it). `.github/workflows/release.yml` runs the same
frontend gate and the Maven `verify` lifecycle before versioning and publishing.

Floors are hardcoded in the two build configs; `coverage-baseline.properties` records the measurement
they came from and changes nothing. Details are in [CONTRIBUTING.md](../../CONTRIBUTING.md) and
[testing.md](../contributing/testing.md).

`scripts/release-gate.sh` writes `target/release-gate/<stage>.log` plus
`target/release-gate/status.json`: `build` runs offline `mvn -o -B -ntp clean package` (tests and
the JaCoCo ratchet — note `aemanalyser` is bound to `verify`, so the warning grep in `stage_build`
is currently a no-op), `verify` checks the SPA typecheck/coverage, quarantine list and DTO fixture,
and `publish` builds the unsigned SHA-256 manifest and uploads only with `AJM_PUBLISH=1`. Each
stage can run on its own and exits with its own status; `--stage all` runs them in order and stops
at the first failure.

## Adding an endpoint

The API is a resource tree with no path-bound servlets: a new endpoint needs a resource node under
`<api>` in `ui.apps/src/main/content/jcr_root/apps/aem-job-manager/content/dashboard/.content.xml`,
a constant in `api/ApiResources.java`, and either a Sling Models exporter (read) or a
resource-type servlet (write). Only five resource types (`list`, `detail`, `elevation`,
`quarantine`, `views`) have a `cq:Component` marker node under `components/api/`; it is not required
for a new endpoint to resolve.

If the response shape changes, update
`core/src/test/resources/contract/dto-contract.json`, `ui.frontend/src/api/types.ts`,
[api.md](../reference/api.md) and `CHANGELOG.md` in the same commit. The full recipe — role check,
`RequestGuard`, CSRF, audit record, tests — is in [extending.md](../contributing/extending.md).

## Where to look

| Question | Document |
| --- | --- |
| What talks to what, and in which package | [architecture.md](../architecture/architecture.md) |
| What each module carries, what is not deployed | [modules.md](../architecture/modules.md) |
| Every OSGi key, default and when to change it | [configuration.md](./configuration.md) |
| Endpoint parameters and payloads | [api.md](../reference/api.md) |
| The checklist for a new endpoint or service | [extending.md](../contributing/extending.md) |
| Logs, health, readiness, freeze | [operations.md](../operations/operations.md) |
| Roles, groups, elevation, topic scope | [access-control.md](../security/access-control.md) |
| Console features, shortcuts and workflows | [console.md](./console.md) |
| Console URL and storage state | [frontend.md — Console state](../architecture/frontend.md#console-state) |
| Phase log grammar and JobExecutor guidance | [phase-log-format.md](../architecture/phase-log-format.md) |
| Release, CI, Maven Central, rollback | [release.md](../contributing/release.md) |
