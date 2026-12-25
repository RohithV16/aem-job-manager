---
title: "Testing"
description: "Which test layer proves what and how the Java, frontend and Playwright harnesses are wired."
category: "Contributing"
order: 9
---
# Testing

Which test layer proves what, how each harness is wired, and which gate runs it. CI
(`.github/workflows/sonarcloud.yml` and `e2e-mock.yml`) runs the gates; the same layers run inside
the Maven and frontend builds locally.

## Quick reference

| Goal | Command |
| --- | --- |
| Full Maven reactor gate (compile, Java tests, JaCoCo ratchet, frontend build/typecheck/Vitest coverage, `aemanalyser`) | `mvn -B -ntp clean verify` |
| Frontend typecheck and unit tests with coverage | `cd ui.frontend && npm run typecheck && npm run test:coverage` |
| Hermetic Playwright mock suite (no AEM) | `cd ui.frontend && npm run e2e:mock` |
| One live Playwright project (running local SDK) | `cd ui.frontend && npx playwright test --project=normal` |
| Quarantined tests | `mvn -Pquarantine test` |
| List quarantined tests | `./scripts/quarantine-list.sh` |
| Three-stage release gate | `./scripts/release-gate.sh --stage all` |
| Deploy current tree to local SDK | `./scripts/deploy-local.sh` |

| Layer | Lives in | Proves |
| --- | --- | --- |
| Plain JUnit (Jupiter 6) | `core/src/test/java` | Pure logic: parsing, mapping, policy decisions, cursors, formatting |
| JUnit + wcm.io AEM Mocks | `core/src/test/java` | Sling Models exporters and servlets resolve by **resource type**, and the response envelope/status is what the browser keys on |
| Vitest + Testing Library | `ui.frontend/src/test` | Component rendering, hooks, and every `src/lib/*` module |
| Playwright `mock` (hermetic) | `ui.frontend/e2e/mock` | Console flows, journeys, axe, responsive and visual specs against `src/api/mock.ts` through Vite with `?mock=1` — runs in CI |
| Playwright `normal`/`visual`/`api`/`webkit`/`firefox` (live) | `ui.frontend/e2e` | Console flows, axe scans, request specs, WebKit, Firefox and committed screenshot baselines against a real AEM instance (local SDK) |

The Maven build runs the Java tests and the frontend unit layer: `ui.frontend/pom.xml` binds
dependency install and the frontend build to `generate-resources`, typecheck and coverage
(`test:coverage`) to `test`, and the high-severity dependency audit to `verify`, so a red frontend
test or coverage regression fails the build. The live Playwright projects are deliberately **not** in
the Maven build (they need a running SDK); the hermetic `mock` project runs in CI, not in the
reactor.

## What exists

`core/src/test/java` holds 93 `*Test.java` classes plus the `api/ServletHarness.java` helper;
`ui.frontend/src/test` holds 53 `*.test.ts(x)` files plus `setup.ts`, `fixtures.ts` and
`apiClientMock.ts`. `QuarantineMechanismTest` is tagged and excluded by default (see
[Quarantine](#quarantine)). Treat counts as a snapshot, not assertions.

## The Java suite

### Two styles, one rule for choosing

* **`AemContext` (wcm.io AEM Mocks)** when the class under test is reached through Sling: a Sling
  Models exporter (`request.adaptTo(Model.class)`), a servlet, a JCR read, or an OSGi service that
  needs a `ResourceResolver`. The mock gives you a real resource tree, a bundle context and a
  response object without an instance.
* **Plain JUnit** for anything that takes arguments and returns a value: `PhaseLog.parse`,
  `JobMapper`, `CursorCodec`, `JobActionPolicy`, pure client helpers. No container, no mocks,
  milliseconds per test.

A class named `*AemContextTest` is always the first style — `ReadModelsAemContextTest`,
`WriteServletsAemContextTest`, `JobActionServletAemContextTest`, `QuarantineServletAemContextTest`,
`DiagnosticsModelAemContextTest`, `ExplainModelAemContextTest`, `TriggerJobServletAemContextTest`,
`ViewsServletAemContextTest`. Keep that naming: it tells a reader which harness a failure came from.

### A model (exporter) test

Read endpoints are Sling Models exporters whose whole body runs in `@PostConstruct`, so the test
drives the model through a request; the getters only replay the map `initialize()` built. The shape
is: register the services the model injects, register the models under test with
`context.addModelsForClasses(...)`, create a resource carrying the `sling:resourceType` constant,
adapt the request, and assert status plus the envelope fields.

Three mechanics are worth copying:

* **The resource type is the entry point.** A model not registered for that type returns `null` from
  `adaptTo` — that is the assertion that proves the wiring, and why
  `assertNotNull(model, "the model must be registered for its resource type")` appears in the suite.
* **The request carries an authenticated user.** AemContext's own request has none, so the helper
  wraps the mock resolver with `AdditionalAnswers.delegatesTo(delegate)` and stubs only
  `getUserID()`; the rest of the resolver stays real.
* **Replacing a service another test registered needs a high `service.ranking`**, or the original
  keeps winning.

Cover the exported envelope, not the getters: status code, the section names of the JSON body, and
the one value that would be wrong if the model mis-derived it. `ReadModelsAemContextTest` asserts
403/500/503 envelopes because the browser keys on those envelopes.

### A servlet test

Sling's own `ServletResolver` is part of the engine, which AemContext + Sling Mocks do not run. The
harness `core/src/test/java/io/github/rohithv16/aem/jobmanager/api/ServletHarness.java` resolves a
servlet the way Sling wires it — from the OSGi registry, by the generated `sling.servlet.resourceTypes`
property, filtered on `sling.servlet.methods` and `sling.servlet.extensions`.
`@SlingServletResourceTypes` and `@SlingServletFilter` are the Apache Sling R6 annotations that
generate those properties; raw routing/registration properties (`sling.servlet.resourceTypes`,
`resourceSuperType`, `methods`, `extensions`, `selectors` and `sling.filter.*`) are not used by
`ArchitectureRulesTest.servlets_have_a_resource_type`; `sling.servlet.description` is allowed in
`@Component(property = ...)` because the annotation has no description attribute.

* `resolve` returns `null` when nothing matches and throws `IllegalStateException` when more than one
  servlet claims the same type+method+extension; it also applies Sling's rule that a servlet
  declaring no `sling.servlet.extensions` is bound to *every* extension.
* `invoke` resolves, sets `context.currentResource(...)` and the path extension, stubs only
  `getUserID()` = `"admin"`, `getResourceResolver()`, `getResource()`, `getRequestPathInfo()` and
  `getMethod()`, then calls `servlet.service(request, response)`.

Register the servlet as an OSGi service with its `@Component` + `@SlingServletResourceTypes`
annotations and inject its `@Reference` fields (`context.registerInjectActivateService`). Goldens live
in `core/src/test/resources/golden/`: `queue.csv` is compared as text and `queue-error-403.json` with
`JSONAssert ... JSONCompareMode.NON_EXTENSIBLE`, so an added field in the error envelope is a
deliberate contract change rather than a silent one.

A servlet registered under `sling.servlet.paths`, or not matching the requested resource type, simply
does not resolve here. `ArchitectureRulesTest` forbids path-bound servlets and requires every
concrete servlet/filter to use `@SlingServletResourceTypes` / `@SlingServletFilter` at the source
level, so the harness and architecture test cover the two halves of the same rule.

### Cross-cutting guards

| Class | What it locks down |
| --- | --- |
| `ArchitectureRulesTest` | Reads sources, not class files. Six rules: no `sling.servlet.paths` / `@SlingServletPaths`; every concrete servlet/filter uses `@SlingServletResourceTypes` / `@SlingServletFilter` (no raw routing properties: `sling.servlet.resourceTypes`, `resourceSuperType`, `methods`, `extensions`, `selectors` or `sling.filter.*`; `sling.servlet.description` is allowed); `methods` is one array entry per verb (never comma-joined); `JOB_TOPIC` constants use slash-separated OSGi EventAdmin topic syntax (no dots); `model`/`config`/`util` never touch a `ResourceResolver`; no new edge between the frozen layers (`api`, `audit`, `config`, `security`, `service`, `util`) beyond `ALLOWED_LAYER_DEPENDENCIES`, and a stale allowlist entry fails too |
| `DeterminismTest` | The test JVM is UTC and `Locale.US`, so a date assertion cannot pass on one workstation and fail on another |
| `DtoContractTest` | The Java side of the DTO contract (below) |
| `QuarantineMechanismTest` | The quarantine mechanism itself, and the template for tagging a flaky test |

Surefire enforces the determinism contract from the root `pom.xml`: the test JVM carries
`-Duser.language=en -Duser.country=US -Duser.timezone=UTC -Dfile.encoding=UTF-8`, excludes the
`quarantine` group, and `core/src/test/resources/junit-platform.properties` disables parallel
execution and sets a 60 s timeout per test and per testable method. Do not add a test that depends on
execution order.

The Maven enforcer requires Maven ≥ 3.9.0 and Java ≥ 21 (`requireJavaVersion [21,)`), and the
bytecode target is 21 (`maven.compiler.release`).

### Quarantine

A flaky test is tagged `@Tag("quarantine")` and excluded from the PR run. The tag carries an owner and
an expiry in the javadoc above the class — `QuarantineMechanismTest` is the reference shape. The
release gate prints the quarantined tests (`scripts/quarantine-list.sh`); the listing is not a gate.
Run them explicitly with `mvn -Pquarantine test` (which overrides `excludedGroups` and sets
`rerunFailingTestsCount=1`).
Promotion rule: green in the quarantine run for 10 consecutive days, then drop the tag.

## The frontend suite

`ui.frontend/src/test/setup.ts` is one line: `import '@testing-library/jest-dom/vitest';`.
`globals: true` is on, but test files still import `describe/it/expect/vi` from `vitest` — keep doing
that.

### Shared fixtures and the client mock

`src/test/fixtures.ts` exports `capabilities` and `job(index, over)`. `job(index, over)` returns a
terminal failure with the actions an operator can take on it (`allowedActions: ['RETRY', 'REQUEUE',
'REMOVE']`) and merges `over` last, so a suite states only the fields its case is about. The file
exists because four suites used to carry four copies of `capabilities` and two carried `job()`.

`src/test/apiClientMock.ts` exports `apiClientMock(options)` covering the client surface the suites
use, with most client functions stubbed by `vi.fn()` and a few URL/helper functions returning plain
values. `vi.mock` factories are **hoisted above the imports**, so the factory has to
`await import(...)` the shared module itself; writing the factory synchronously fails with an
uninitialized binding. Mock at the client boundary, never at the hook boundary: `hooks.test.tsx` and
the page suites keep the real TanStack Query cache, so what the test proves is the query behavior
(polling, invalidation, cursor reset) and not a stub of it.

### Rendering pattern

Create a `QueryClient` with `defaultOptions.queries.retry = false`, wrap the UI in
`QueryClientProvider`, and render. `shell.test.tsx` mounts `App` whole (Header → JobsPage → table →
detail → audit → about) and proves the parts compose: one URL selects the tab and the job, and the
filters arrive from console state. Component suites (`jobsPage.test.tsx`, `jobDetail.test.tsx`,
`filters.test.tsx`, ...) mount one component with the props `App` would pass.

Standalone `src/lib/*` modules have matching tests in `src/test/` (`route.test.ts`, `views.test.ts`,
`columns.test.ts`, `actions.test.ts`, ...); hooks and stores are exercised through component/modal
suites such as `modalHooks.test.tsx`, `aboutAudit.test.tsx` and `libBranches.test.ts`. `query.ts` and
`storage.ts` are exercised indirectly through `consoleState.test.ts`, `urlState.test.ts` and
`views.test.ts`. Component suites
also pin the console UI contracts: the read-only KPI strip versus the single Status chip row,
ConfirmDialog live announcements and single validation hint, persistent error toasts with
controls outside live regions, the command-palette Tab trap, filter label structure, audit
human-label/tone mapping, ErrorBoundary focus/landmark semantics, and polling cadence scaled by
`autoRefresh`. Regenerate the mock Audit/About visual baselines when those surfaces change (`AJM_E2E_MOCK=1 npx playwright test --project=mock --update-snapshots`
regenerates only the 6 mock baselines without needing a live AEM instance).

### Playwright

Six projects in `playwright.config.ts`; each runs only what its environment can answer. The full
scenario-by-scenario inventory — what is covered, what is Unit-only, and what remains — lives in
`ui.frontend/e2e/SCENARIOS.md`; keep it in sync when adding specs.

| Project | Test match | Needs |
| --- | --- | --- |
| `mock` | `e2e/mock/*.spec.ts` (console, flows, journeys, axe, responsive, visual) | Vite dev server; `?mock=1` serves `src/api/mock.ts` — **no AEM**; runs in CI |
| `normal` | `console`, `axe` | a real instance with the `all` package |
| `api` | `api.spec.ts` | the real instance's HTTP API (no browser) |
| `visual` | `visual.spec.ts` | the real instance + committed baselines |
| `webkit` | same as `normal`, `Desktop Safari` | WebKit browser installed |
| `firefox` | same as `normal`, `Desktop Firefox` | Firefox browser installed |

The `mock` project is hermetic: Playwright starts the Vite dev server and the specs open `/?mock=1`
(which requires `import.meta.env.DEV`, so a production preview disables it). It sets
`fullyParallel: true`, though the shared Playwright config still caps `workers` at 1, and it never
boots Vite for the live projects. CI runs it in `.github/workflows/e2e-mock.yml` on every
pull request and push to `main`; it carries its own console, flows, journeys, axe, responsive and
visual specs on deterministic fixtures, with both `-mock-darwin` and `-mock-linux` baselines
committed so `@visual` gates too. Role/read-only journeys use query variants on the same fixtures
(`&role=viewer`, `&role=operator`, `&readonly=1` — see `SCENARIOS.md`).

The live projects read `AJM_E2E_BASE_URL` (default `http://localhost:4502`), `AJM_E2E_USER` and
`AJM_E2E_PASS` (both default to `admin`), authenticate with basic auth (or `AJM_E2E_AUTH_HEADER` for
token/IMS environments), and need the `all` package installed. They **fail fast instead of
skipping**: `requireLiveInstance` and `requireJob` in `e2e/support.ts` throw rather than report a
green test that ran nothing. Visual snapshots use `maxDiffPixelRatio: 0.002` and `threshold: 0.2`,
freeze animations/caret, and are OS-suffixed: mock baselines commit both `-mock-darwin.png` and
`-mock-linux.png`, while live visual baselines currently commit `-visual-darwin.png` only.
Regenerate on each platform — never copy a PNG across platforms.

## Coverage

Two ratchets; both floors are measured values rounded down and fail on regression, not aspiration.

### Java — JaCoCo, bound to `package`

`core/pom.xml`, execution `coverage-ratchet`, scoped to `service/**` and `util/**` only:

| Counter | Floor |
| --- | --- |
| `INSTRUCTION` | `0.95` |
| `BRANCH` | `0.84` |

The whole-bundle instruction ratio is lower because the exporters, servlets and models are not in the
gate's `includes`. It is bound to `package`, not `verify`, because Cloud Manager runs `package`.

### Frontend — Vitest thresholds

`ui.frontend/vitest.config.ts`, provider `v8`, `reportsDirectory: 'coverage'`, excluding
`src/test/**`, `*.test.*`, `src/main.tsx` and `src/api/mock.ts`:

```ts
thresholds: { lines: 98, branches: 90, functions: 96, statements: 96 }
```

The branches figure is the tight one: cover the false arm of a guard and the `catch` of a `try`
before chasing uncovered lines.

### Why `lcov` must stay in the reporter list

`vitest.config.ts` emits `['text', 'json-summary', 'html', 'lcov']`. `lcov` is what the Sonar scripts
feed to the server; `scripts/sonar.sh` refuses to run without `ui.frontend/coverage/lcov.info` (and
`core/target/site/jacoco/jacoco.xml`), and passes both as absolute paths because Sonar treats this
repository as multi-module and would otherwise resolve them relative to each module.

## The DTO contract loop

One checked-in fixture is read by both sides, so a field rename fails the contract test on whichever
side drifts and cannot be half-applied.

```
core/src/test/resources/contract/dto-contract.json
   ├── core/src/test/java/.../model/DtoContractTest.java        (reflects JobDtos records)
   └── ui.frontend/src/test/dtoContract.test.ts                  (parses types.ts with the TS compiler)
```

Shape of the fixture:

```json
{
  "generatedFrom": "core/src/main/java/io/github/rohithv16/aem/jobmanager/model/JobDtos.java",
  "measuredOn": "2026-12-13",
  "dtos": [
    { "dto": "Topic", "ts": "Topic", "fields": ["topic", "label"] },
    { "dto": "AuditPage", "ts": "AuditPage", "fields": ["records", "total", "truncated"],
      "tsExtras": ["generatedAt"] }
  ],
  "excluded": [
    { "dto": "ActionRequest", "reason": "request/API-only shape not consumed by the SPA; add a TS interface and move it into dtos when consumed" }
  ]
}
```

* `dto` is the nested record name in `JobDtos`; `ts` is the interface name in `types.ts` (the same
  for every entry today). Fields a Sling model adds on top are listed in `tsExtras` (e.g.
  `AuditPage.generatedAt`).
* `fields` must equal the record components **in declaration order** — `DtoContractTest` compares the
  two lists with `assertEquals`.
* `tsExtras` are fields the Sling model adds on top of the DTO; the TS side compares the union of
  `fields` + `tsExtras` against the interface, **sorted**, so order does not matter on that side.
* `excluded` entries need a `reason` longer than 10 characters; `dtoContract.test.ts` enforces it.
  Every public record in `JobDtos` must appear in `dtos` or `excluded` — an unclassified record fails
  `everyPublicRecordIsClassified`.

### Worked example: add a field to `Topic`

1. **Java record** — `JobDtos.java`: add the component to `public record Topic(...)`.
2. **Fixture** — the `Topic` entry's `fields` gains the name in the same position as the record
   component.
3. **TypeScript** — the `Topic` interface in `src/api/types.ts` gets the field (`description?: string;`
   if optional).
4. **Producers** — whatever builds the DTO (`JobMapper`, a model, the servlet) now has to supply the
   value; the compiler points at every call site.
5. **Contract tests** — `DtoContractTest` and `dtoContract.test.ts` both run in CI.

Order of failure is the point: skip step 1 and `DtoContractTest` fails against the Java record; skip
step 2 and both tests fail (the Java message names `dto-contract.json` and the DTO); skip step 3 and
`dtoContract.test.ts` fails with the two field lists diffed. A brand-new record additionally needs to
be classified in `dtos` or `excluded` before the Java test/build goes green.

## Conventions that will bite you

* **No `@Test` without a claim.** Tests here assert the status code, the envelope section or the one
  value that would be wrong if the logic inverted — not "the method did not throw".
* **Do not re-derive a rule in the test.** `src/lib/actions.ts` and the server policy matrix are the
  single source; a test that re-implements the mapping proves only that the test agrees with itself.
* **Goldens are contract, not snapshots.** Updating `core/src/test/resources/golden/*` is a deliberate
  review item; `NON_EXTENSIBLE` exists so an added JSON field cannot slip through.
* **Time and locale are pinned.** Use `Instant`/ISO strings in fixtures; an assertion that depends on
  the box's zone fails `DeterminismTest` (or, worse, passes locally and fails in CI).
* **Frontend tests never touch a real network.** If a suite reaches `fetch`, the client mock is
  missing, not the network.
