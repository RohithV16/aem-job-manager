# Development

How to build this project, run a local instance, exercise the frontend on its own, and satisfy the
gates a pull request has to pass. For what the system does, read [architecture.md](../architecture/architecture.md);
for deployment and runtime behaviour, [operations.md](../operations/operations.md).

## Toolchain

| Component | Version | Where it is pinned |
| --- | --- | --- |
| JDK (build) | 21 (JDK 25 also accepted) | `maven-enforcer-plugin`: `requireJavaVersion [21,)` |
| JDK (local AEM SDK runtime) | 21 | the SDK's own requirement, not the build's |
| Maven | 3.9+ | `requireMavenVersion [3.9.0,)` |
| AEM SDK (target instance) | 2026.10+ | not pinned by the build; see [operations.md](../operations/operations.md) |
| AEM SDK API (compile) | `2026.3.25194.20260330T181734Z-260300` | `aem.sdk.api` in the root `pom.xml` |
| Node | 22.23.3 | `node.version` in the root `pom.xml` |
| npm | 10.9.0 | `npm.version` in the root `pom.xml` |
| React / Vite / TypeScript | 19 / 6 / 5.7 | `ui.frontend/package.json` |

Node is only needed if you work in `ui.frontend` directly. The Maven build downloads its own copy
into `ui.frontend/node/` (gitignored) through `frontend-maven-plugin`.

## Java versions

The build targets Java 21 — toolchain and bytecode — because that is the combination every AEMaaCS
environment runs by default. `.cloudmanager/java-version` is `21`, so Cloud Manager builds with the
same JDK and does not opt the environment into the Java 25 runtime. A JDK 25 installation can build
the project locally; `.cloudmanager/java-version` is the only thing that decides the pipeline's JDK.

| Property / profile | Effect |
| --- | --- |
| `maven.compiler.release` (default `21`) | bytecode level of the bundle |
| `-Pjava25` | sets `maven.compiler.release=25` |
| `-Pjava21` | explicit alias for the default |

On macOS with a Homebrew JDK:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export PATH="$JAVA_HOME/bin:$PATH"
```

Check it before blaming the code:

```bash
mvn -v
```

If `JAVA_HOME` points at a JDK older than 21, the build stops before compiling anything:

```
Rule 1: org.apache.maven.enforcer.rules.version.RequireJavaVersion failed with message:
AEM Job Manager targets Java 21. Set JAVA_HOME to a JDK 21 or newer installation (JDK 25 is fine for a local -Pjava25 build).
```

**The local trap:** a bundle built with `-Pjava25` declares `osgi.ee` `version=25`. An SDK running
on Java 21 keeps that bundle `Installed` and never resolves it: the console page still loads from
`ui.apps`, and every endpoint under `jcr:content/api` answers `404`, because no exporter or servlet
is registered for the resource types. Nothing in the build warns you. Use the default (`java21`
bytecode) against a local SDK, and `-Pjava25` only when the target environment has opted into the
Java 25 runtime.

## Build

```bash
mvn -o -B -ntp clean verify
```

`-o` works because the dependencies are cached in `~/.m2`; drop it on a fresh machine or when a
version changes.

| Module | Produces |
| --- | --- |
| `ui.frontend` | `npm ci --ignore-scripts`, `npm run build` (typecheck, Vite build, clientlib publish); output copied into `ui.apps`' clientlib |
| `core` | `core/target/aem-job-manager.core-<version>.jar`, OSGi metadata written by bnd |
| `ui.apps` | content package: page, components, clientlib, API resource nodes |
| `ui.config` | content package: OSGi configs, repoinit, service-user mapping |
| `all` | `all/target/aem-job-manager.all-<version>.zip` — the installable artifact |

The dispatcher filter fragment is documentation in `docs/dispatcher/`, not a Maven module and not
part of `all`; it is copied into the customer's own dispatcher pipeline (see
[modules.md](../architecture/modules.md)).

Module responsibilities and what is deliberately outside the package are in
[modules.md](../architecture/modules.md).

## Local instance

Start the author quickstart with a JDK 21 runtime, and leave it in its own shell:

```bash
java -jar aem-sdk-quickstart-<version>.jar
```

The first run unpacks `crx-quickstart/` (gitignored) and serves
`http://localhost:4502` with `admin:admin`. Wait for `AEM ready` in that console before installing;
installing against a half-started instance produces package-manager errors that read like build
failures.

Logs:

```bash
tail -f crx-quickstart/logs/error.log
```

## Deploy profiles

| Command | Installs | Profile defined in | Run from |
| --- | --- | --- | --- |
| `mvn clean install -PautoInstallSinglePackage` | the `all` package: bundle + `ui.apps` + `ui.config` | `all/pom.xml` | repository root |
| `mvn clean install -pl core -PautoInstallBundle` | the core bundle only, through `/system/console` | root `pom.xml` | repository root |
| `mvn clean install -pl ui.apps -PautoInstallPackage` | the `ui.apps` content package only | root `pom.xml` | repository root |
| `mvn clean install -PautoInstallPackagePublish` | the same packages, to the publish instance | root `pom.xml` | repository root |

`-PautoInstallSinglePackage` lives in `all/pom.xml`, so it only does anything when the `all` module
is in the reactor — run it from the root, as above, not from inside `all/`.

Defaults: author `http://localhost:4502`, publish `http://localhost:4503`, user `admin`/`admin`.
Override with:

```bash
mvn clean install -PautoInstallSinglePackage -Daem.host=aem.local -Daem.port=4502
```

For the publish target the properties are `-Daem.publish.host` and `-Daem.publish.port`. Credentials
are not parameterised: the bundle profile pins `admin`/`admin`, and the content-package profiles fall
back to the plugin's default, which is the same pair. These profiles are for a local SDK only, and
nothing that reaches a shared instance belongs in the build.

Manual upload, when the deploy profile is not usable:

```bash
curl -u admin:admin \
  -F file=@all/target/aem-job-manager.all-1.0.0-SNAPSHOT.zip \
  -F name=aem-job-manager.all.zip \
  -F force=true -F install=true \
  http://localhost:4502/crx/packmgr/service.jsp
```

### Bundle-only installs leave the API surface missing

The API is a resource tree, not a set of path-bound servlets. Those resource nodes
(`jcr:content/api/meta`, `…/list`, …) ship in `ui.apps`. A core-bundle-only install therefore gives
you a resolving bundle and 404s: the exporters and servlets are registered against resource types
that no resource carries.

| Installed | Page loads | `jcr:content/api/*` answers |
| --- | --- | --- |
| `core` bundle only | no | 404 — resource nodes absent |
| `ui.apps` only | yes | 404 — no bundle to answer |
| `all` package | yes | yes |

Use `-PautoInstallBundle` for a fast bundle iteration loop, but verify endpoints only after
`-PautoInstallSinglePackage`.

## Post-install checks

```bash
curl -u admin:admin \
  http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/health.model.json
curl -u admin:admin \
  http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/meta.model.json
curl -o /dev/null -w '%{http_code}\n' -u admin:admin \
  http://localhost:4502/apps/aem-job-manager/content/dashboard.html
```

Expected: `health.model.json` reports `status: UP` (`DEGRADED` carries HTTP 200 or 503 depending on
the failing check), `meta.model.json` returns the caller's role and capability set, and the page
answers `200`. A `401` from either endpoint means you sent no credentials; a `403` means the user is
in none of `viewerGroups` / `operatorGroups` / `adminGroups` — see
[access-control.md](../security/access-control.md).

Endpoint-level checks with real payloads are in [api.md](../reference/api.md); the readiness rows, metrics and
log lines are in [operations.md](../operations/operations.md).

## Frontend loop

The Maven build already provisions Node. To iterate without a full reactor:

```bash
mvn -pl ui.frontend generate-resources
```

That downloads `ui.frontend/node/` and runs `npm ci` and `npm run build`. After it, work inside the
module with that Node on the path:

```bash
cd ui.frontend
export PATH="$PWD/node:$PATH"
npm test
```

| Script | Does |
| --- | --- |
| `npm run dev` | Vite on `http://localhost:5173` |
| `npm run typecheck` | `tsc --noEmit --pretty false` |
| `npm test` | `vitest run` |
| `npm run test:coverage` | `vitest run --coverage`, enforces the thresholds in `vitest.config.ts` |
| `npm run test:ui` | Vitest watch mode |
| `npm run build` | `tsc --noEmit && vite build && node scripts/publish-clientlib.mjs` |
| `npm run preview` | serve the built `dist/` |
| `npm run e2e:mock` | Playwright hermetic console tests against Vite + `?mock=1` — no AEM (see below) |
| `npm run e2e` | All Playwright projects: hermetic mock plus live normal/api/visual/webkit |
| `npm run e2e:update` | Rewrite visual baselines (`--project=mock --project=visual --update-snapshots`) |

`npm run dev` proxies `/apps/aem-job-manager/content/dashboard` and `/libs/granite/csrf` to
`http://localhost:4502`, so a running SDK is the default target. Add `?mock` to the URL to serve the
in-memory fixtures from `src/api/mock.ts` instead, with no instance at all:

```
http://localhost:5173/?mock
```

Mock mode is a query parameter, not an environment variable (`client.ts` tests
`window.location.search`), and the console deliberately preserves `mock` across navigation.

`npm run build` writes `dist/js/app.js` and `dist/css/app.css`, then copies them into
`ui.apps/src/main/content/jcr_root/apps/aem-job-manager/clientlibs/jobmanager-dashboard/`. That
directory is checked in — a frontend change that is not followed by a build reaches the package as
stale JavaScript.

Playwright projects split by what they need (full table in [testing.md](../contributing/testing.md)):

```bash
npm run e2e:mock                                   # hermetic: Vite + ?mock=1, no AEM — what CI runs
AJM_E2E_BASE_URL=http://localhost:4502 npm run e2e # all projects (includes live normal/api/visual/webkit)
npx playwright test --project=normal               # live console + axe only
npx playwright test --project=visual               # live visual snapshots only
npx playwright test --project=api                  # live API request specs only
npx playwright test --project=webkit               # normal specs on WebKit
npm run e2e:update                                 # rewrite visual baselines (review the PNGs)
```

`npm run e2e:mock` starts the Vite dev server (`--port 5173 --strictPort`) itself and needs no
instance. The live projects need the `all` package installed and **throw instead of skipping** when
the instance is unreachable or has no jobs (`requireLiveInstance` / `requireJob` in `e2e/support.ts`).
They remain outside `mvn verify`; a green reactor does not prove the deployed UI rendered.
`.github/workflows/e2e-mock.yml` runs `npm run e2e:mock -- --grep-invert @visual` on every pull
request and push to `main` (the `@visual` specs run locally until the linux mock baselines are
committed). The generated clientlib under `ui.apps` is gitignored: `npm run build` writes it from
`ui.frontend/src`, and the Maven build runs that before packaging, so there is no committed bundle
to keep in sync.

## Tests

| Suite | Location | Runs in |
| --- | --- | --- |
| JUnit 5 + AEM Mocks + Mockito | `core/src/test/java` | `mvn verify` |
| Architecture rules (source scans) | `ArchitectureRulesTest` | `mvn verify` |
| DTO ↔ TypeScript contract (Java half) | `DtoContractTest` | `mvn verify` |
| DTO ↔ TypeScript contract (TS half) | `ui.frontend/src/test/dtoContract.test.ts` | `npm test` |
| Vitest component and unit tests | `ui.frontend/src/**/*.test.ts(x)` | `mvn verify` and `npm test` |
| Playwright `mock` (`npm run e2e:mock`) | `ui.frontend/e2e/mock` | CI (no AEM); outside the reactor |
| Playwright live `normal`/`visual`/`api`/`webkit` (`npm run e2e`) | `ui.frontend/e2e` | outside both, local SDK only |

Surefire pins every test JVM to UTC, `en_US` and UTF-8, and `DeterminismTest` fails if that contract
is removed. A date assertion must not depend on the workstation's timezone.

`@Tag("quarantine")` excludes a test from the default run. Run the quarantined set deliberately with
one automatic rerun, and list what is in it:

```bash
mvn -o -B -ntp -pl core test -Pquarantine
./scripts/quarantine-list.sh
```

A quarantined test carries an owner and an expiry in the javadoc above the tag; it rejoins the
default suite by losing the tag, not by being deleted.

## Gates

The one command a change has to pass:

```bash
mvn -o -B -ntp clean verify
```

It covers: compilation at the enforcer's JDK level, the Java test suite, the JaCoCo ratchet in
`core/pom.xml`, `ArchitectureRulesTest` (no `sling.servlet.paths`, every servlet resource-type
bound, repository access confined to the service tier, no new layer dependency), `DtoContractTest`,
FileVault package validation, HTL validation with warnings as errors, the `aemanalyser`
`project-analyse` run in `all`, and the frontend's `npm ci --ignore-scripts` / `npm run build` /
`npm run typecheck` / `npm run test:coverage` (enforcing the Vitest thresholds) plus
`npm audit --audit-level=high` at `verify`.

`.github/workflows/release.yml` runs the same frontend gate pair and `mvn clean verify`;
`.github/workflows/sonarcloud.yml` runs `mvn verify` plus the Sonar scan on pull requests, pushes to
`main` and manual dispatches. `.github/workflows/e2e-mock.yml` runs the hermetic Playwright suite
separately.

### Coverage ratchet

Floors are hardcoded in the two build files. `coverage-baseline.properties` records the measurement
they came from; editing it changes nothing.

| Scope | Counter | Floor | Where |
| --- | --- | --- | --- |
| `core` `service` + `util`, at `package` | instruction | 0.95 | `core/pom.xml` |
| `core` `service` + `util`, at `package` | branch | 0.84 | `core/pom.xml` |
| `ui.frontend/src`, excluding tests, `mock.ts`, `main.tsx` | lines | 98 | `vitest.config.ts` |
| same | branches | 90 | `vitest.config.ts` |
| same | functions | 96 | `vitest.config.ts` |
| same | statements | 96 | `vitest.config.ts` |

DTOs, models, config, audit and the API layer are outside the Java ratchet on purpose: shape code is
not behaviour. A floor moves up after a release that exceeds it, never down to accommodate a change;
a regression fails the build at `package`, which is also the phase Cloud Manager runs.

### The release gate script

`scripts/release-gate.sh` bundles the same checks with the analyser treated as strict, and writes
`target/release-gate/<stage>.log` plus `target/release-gate/status.json`. Single-stage runs append to
`target/release-gate/stages.jsonl`; `--stage all` resets that file. `status.json` is written even
when a stage fails.

| Command | Actually runs |
| --- | --- |
| `scripts/release-gate.sh --stage build` | `mvn -o -B -ntp clean package`, then fails if the analyser section reports any warnings |
| `scripts/release-gate.sh --stage verify` | `npm run typecheck && npm run test:coverage` in `ui.frontend`, `./scripts/quarantine-list.sh` (lists quarantined tests; exits 0), and a check that `core/src/test/resources/contract/dto-contract.json` exists |
| `scripts/release-gate.sh --stage publish` | computes the SHA-256 manifest under `target/release-gate/publish/`; when `AJM_PUBLISH=1` it refuses a `-SNAPSHOT` and runs `mvn -B -ntp -Prelease deploy` |
| `scripts/release-gate.sh --stage all` | the three stages in order, stopping at the first failure |
| `scripts/release-gate.sh` | `--stage` defaults to `all` |

The script defaults `JAVA_HOME` to `/opt/homebrew/opt/openjdk@21` and prepends
`/opt/homebrew/opt/node@24/bin` when it is present, so it works from a shell with neither set. Use
`--stage build` (not bare `build`); omitting `--stage` runs all three stages.

`verify` is frontend-only plus the fixture check — it does not re-run the Java suite. Run
`mvn clean verify` first, or use `--stage all`.

## Adding an endpoint

The API is a resource tree with no path-bound servlets: a new endpoint needs a resource node under
`<api>` in `ui.apps/src/main/content/jcr_root/apps/aem-job-manager/content/dashboard/.content.xml`,
a constant in `api/ApiResources.java`, and either a Sling Models exporter (read) or a
resource-type servlet (write). Six resource types (`list`, `detail`, `elevation`, `quarantine`,
`scheduled`, `views`) also carry an optional `cq:Component` node under `components/api/`.

If the response shape changes, update
`core/src/test/resources/contract/dto-contract.json`, `ui.frontend/src/api/types.ts`,
[api.md](../reference/api.md) and `CHANGELOG.md` in the same commit. The full recipe — role check,
`RequestGuard`, CSRF, audit record, tests — is in [extending.md](../contributing/extending.md).

## Where to look

| Question | Document |
| --- | --- |
| What talks to what, and in which package | [architecture.md](../architecture/architecture.md) |
| What each module carries, what is not deployed | [modules.md](../architecture/modules.md) |
| Endpoint parameters and payloads | [api.md](../reference/api.md) |
| The checklist for a new endpoint or service | [extending.md](../contributing/extending.md) |
| Logs, metrics, health, readiness, freeze | [operations.md](../operations/operations.md) |
| Roles, groups, elevation, topic scope | [access-control.md](../security/access-control.md) |
| Vendor mapping | [operations.md — Vendor mapping](../operations/operations.md#vendor-mapping) |
| Console URL and storage state | [frontend.md — Console state](../architecture/frontend.md#console-state) |
| Phase log grammar | [phase-log-format.md](../architecture/phase-log-format.md) |
| Release, CI, Maven Central, rollback | [release.md](../contributing/release.md) |
| What is proven and what is not | [release.md — Release readiness](../contributing/release.md#release-readiness) |
