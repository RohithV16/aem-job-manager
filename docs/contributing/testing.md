# Testing

Which test layer proves what, how each harness is wired, and how to run one test instead of the
whole reactor.

| Layer | Lives in | Runs with | Proves |
| --- | --- | --- | --- |
| Plain JUnit 5 | `core/src/test/java` (80 classes) | `mvn -o -B -ntp -pl core test` | Pure logic: parsing, mapping, policy decisions, cursors, formatting |
| JUnit + wcm.io AEM Mocks | `core/src/test/java` (15 classes) | same | Sling Models exporters and servlets resolve by **resource type**, and the response envelope/status is what the browser keys on |
| Vitest + Testing Library | `ui.frontend/src/test` (46 test files) | `npm test` | Component rendering, hooks, and every `src/lib/*` module |
| Playwright `mock` (hermetic) | `ui.frontend/e2e/mock` | `npm run e2e:mock` (CI) | Console flows against `src/api/mock.ts` through Vite with `?mock=1` |
| Playwright `normal`/`visual`/`api`/`webkit` (live) | `ui.frontend/e2e` | `npm run e2e` (local SDK only) | Console flows, axe scans, request specs, WebKit, committed screenshot baselines against a real AEM instance |

The Maven build already runs both unit layers: `ui.frontend/pom.xml` binds `npm ci --ignore-scripts`,
`npm run build`, `npm run typecheck` and `npm run test:coverage` across `generate-resources`/`test`,
and `npm audit --audit-level=high` at `verify`, so `mvn clean install` fails on a red frontend test
or a coverage regression. The live Playwright projects are deliberately **not** in the Maven build
(they need a running SDK); the hermetic `mock` project runs in CI, not in the reactor.

## What exists, verified

```
core/src/test/java   96 .java files = 95 test classes + 1 helper (api/ServletHarness.java)
                     1209 @Test annotations, 1208 executed by the default profile
                     run `mvn -o -B -ntp -pl core test` for the current pass/fail summary
ui.frontend/src/test 49 files = 46 *.test.ts(x) + setup.ts + fixtures.ts + apiClientMock.ts
                     run `npm test` for the current test count and result
```

The 1209-vs-1208 difference is the quarantine group: `QuarantineMechanismTest` is tagged and
excluded by default (see [Quarantine](#quarantine)). Recompute the counts from the tree rather than trusting
this snapshot after adding tests:

```bash
find core/src/test/java -name '*.java' | wc -l
grep -rE '^[[:space:]]*@Test([[:space:]]|$|\()' core/src/test/java | wc -l
find ui.frontend/src/test -name '*.test.ts*' | wc -l
```

## The Java suite

### Two styles, one rule for choosing

* **`AemContext` (wcm.io AEM Mocks)** when the class under test is reached through Sling: a Sling
  Models exporter (`request.adaptTo(Model.class)`), a servlet, a JCR read, or an OSGi service that
  needs a `ResourceResolver`. The mock gives you a real resource tree, a bundle context and a
  response object without an instance.
* **Plain JUnit** for anything that takes arguments and returns a value: `PhaseLog.parse`,
  `JobMapper`, `CursorCodec`, `JobActionPolicy`, `views.ts`-style clients. No container, no mocks,
  milliseconds per test. Most of the suite is this (`JobMapperPhasesTest`, `QueueHealthServiceTest`,
  `JobQueryScopeTest`, `AuditQueryTest`, ...).

A class named `*AemContextTest` is always the first style — `ReadModelsAemContextTest`,
`WriteServletsAemContextTest`, `JobActionServletAemContextTest`, `QuarantineServletAemContextTest`,
`DiagnosticsModelAemContextTest`, `ExplainModelAemContextTest`. Keep that naming: it tells a reader
which harness a failure came from.

### A model (exporter) test

Read endpoints are Sling Models exporters whose whole body runs in `@PostConstruct`, so the test
drives the model through a request; the getters only replay the map `initialize()` built.

```java
@ExtendWith(AemContextExtension.class)
class ReadModelsAemContextTest {

    private final AemContext context = new AemContext();

    @BeforeEach
    void setUp() {
        // 1. services the model injects, registered as OSGi services
        context.registerService(JobManagerSettings.class, settings);
        context.registerService(QueueHealthService.class, queues);
        // 2. the models under test, so adaptTo() can find them by resource type
        context.addModelsForClasses(QueueModel.class, MetricsModel.class, StatsModel.class,
                ScheduledModel.class, AuditModel.class, HealthModel.class, MetaModel.class);
    }

    @Test
    void theQueueModelReportsTheSnapshotAgeAndNeverAPassForAnEmptyQueue() {
        when(queues.board()).thenReturn(board("NO_DATA", false));
        MockSlingHttpServletRequest request = request(ApiResources.QUEUE, Map.of());

        QueueModel model = request.adaptTo(QueueModel.class);

        assertEquals(200, context.response().getStatus());
        assertEquals("NO_DATA", model.getData().get("sloState"));
    }
}
```

Three mechanics from that class are worth copying:

* **The resource type is the entry point.**
  `context.create().resource(path, "sling:resourceType", ApiResources.QUEUE)`. A model that is not
  registered for that type returns `null` from `adaptTo` — that is the assertion that proves the
  wiring, and it is the reason `assertNotNull(model, "the model must be registered for its resource
  type")` appears in the suite.
* **The request carries an authenticated user.** AemContext's own request has none, so the helper
  wraps the mock resolver with `AdditionalAnswers.delegatesTo(delegate)` and stubs only
  `getUserID()` — the API deliberately refuses an anonymous caller, and the rest of the resolver
  must stay real.
* **Replacing a service another test registered needs a ranking.** `context.registerService(type,
  service, Map.of("service.ranking", 1000))` — registering a second instance without it leaves the
  original winning.

Cover the exported envelope, not the getters: status code, the section names of the JSON body, and
the one value that would be wrong if the model mis-derived it. `ReadModelsAemContextTest` asserts
403/500/503 envelopes for the same reason a browser does.

### A servlet test

Sling's own `ServletResolver` is part of the engine, which AemContext + Sling Mocks do not run. The
harness `core/src/test/java/io/github/rohithv16/aem/jobmanager/api/ServletHarness.java` resolves a
servlet the way Sling wires it — from the OSGi registry, by `sling.servlet.resourceTypes`, filtered on
`sling.servlet.methods` and `sling.servlet.extensions`.

```java
public static Servlet resolve(AemContext context, Resource resource, String method, String extension)
public static MockSlingHttpServletResponse invoke(AemContext context, Resource resource,
                                                  String method, String extension)
```

* `resolve` returns `null` when nothing matches and throws `IllegalStateException` when more than one
  servlet claims the same type+method+extension (an ambiguous registration is a real defect, not a
  test failure to work around).
* `resolve` applies Sling's rule that a servlet declaring no `sling.servlet.extensions` is bound to
  *every* extension.
* `invoke` resolves, sets `context.currentResource(...)`, sets the path extension, stubs only
  `getUserID()` = `"admin"` and `getResource()`/`getRequestPathInfo()`/`getMethod()`, then calls
  `servlet.service(request, response)` and returns the mock response.

```java
@ExtendWith(AemContextExtension.class)
class QueueCsvServletHarnessTest {

    private final AemContext context = new AemContext();

    @BeforeEach
    void setUp() {
        context.registerService(QueueHealthService.class, queues);
        // registers the servlet as an OSGi service with its @Component properties
        // (sling.servlet.resourceTypes/methods/extensions) and injects its @Reference fields
        context.registerInjectActivateService(new QueueCsvServlet());
    }

    @Test
    void theCsvServletResolvesByResourceTypeAndWritesTheGoldenBody() throws Exception {
        Resource resource = context.create().resource(
                "/content/aem-job-manager/dashboard/jcr:content/api/queue",
                "sling:resourceType", ApiResources.QUEUE);

        var response = ServletHarness.invoke(context, resource, "GET", "csv");

        assertEquals(200, response.getStatus());
        assertEquals(golden("golden/queue.csv"), response.getOutputAsString());
    }

    @Test
    void aDifferentResourceTypeDoesNotResolveTheServlets() {
        Resource wrongType = context.create().resource("/content/elsewhere",
                "sling:resourceType", "aem-job-manager/components/api/meta");
        assertNull(ServletHarness.resolve(context, wrongType, "GET", "csv"));
    }
}
```

Goldens live in `core/src/test/resources/golden/` (`queue.csv`, `queue-error-403.json`) and are
compared with `JSONAssert ... JSONCompareMode.NON_EXTENSIBLE`, so an added field in the error envelope
is a deliberate contract change rather than a silent one. The same pattern is used by
`AuditCsvServletHarnessTest`.

A servlet registered under a `sling.servlet.paths` value, or under the wrong resource type, simply
does not resolve here. `ArchitectureRulesTest` forbids both at the source level, so the harness and
the architecture test cover the two halves of the same rule.

### Cross-cutting guards

| Class | What it locks down |
| --- | --- |
| `ArchitectureRulesTest` | Reads sources, not class files (the ArchUnit importer was removed: minutes vs milliseconds). Four rules: no `sling.servlet.paths` / `@SlingServletPaths`; every concrete servlet declares `sling.servlet.resourceTypes`; `model`/`config`/`util` never touch a `ResourceResolver`; no new edge between the frozen layers (`api`, `audit`, `config`, `security`, `service`, `util`) beyond `ALLOWED_LAYER_DEPENDENCIES`, and a stale allowlist entry fails too |
| `DeterminismTest` | The test JVM is UTC and `Locale.US`, so a date assertion cannot pass on one workstation and fail on another |
| `DtoContractTest` | The Java side of the DTO contract (below) |
| `QuarantineMechanismTest` | The quarantine mechanism itself, and the template for tagging a flaky test |

Surefire enforces the determinism contract from the root `pom.xml`: `argLine` carries
`-Duser.language=en -Duser.country=US -Duser.timezone=UTC -Dfile.encoding=UTF-8`,
`<excludedGroups>quarantine</excludedGroups>`, and `core/src/test/resources/junit-platform.properties`
sets `junit.jupiter.execution.parallel.enabled = false` plus a 60 s timeout per test and per testable
method. Do not add a test that depends on execution order.

## Running the Java suite

```bash
# whole core module (offline, the normal loop)
mvn -o -B -ntp -pl core test

# one class
mvn -o -B -ntp -pl core test -Dtest=ReadModelsAemContextTest

# one method
mvn -o -B -ntp -pl core test -Dtest=QueueCsvServletHarnessTest#theCsvServletResolvesByResourceTypeAndWritesTheGoldenBody

# one package
mvn -o -B -ntp -pl core test -Dtest='io.github.rohithv16.aem.jobmanager.audit.*Test'

# the coverage gate (bound to package, which is what Cloud Manager runs)
mvn -o -B -ntp -pl core package
```

The Maven enforcer requires Maven ≥ 3.9.0 and Java ≥ 21 (`requireJavaVersion [21,)`), and the
bytecode target is 21 (`maven.compiler.release`). Set `JAVA_HOME` to a JDK 21 or newer before
blaming the build.

### Quarantine

A flaky test is tagged `@Tag("quarantine")` and excluded from the PR run. The tag carries an owner and
an expiry in the javadoc above the class — `QuarantineMechanismTest` is the reference shape.

```bash
mvn -o -B -ntp -pl core test -Pquarantine   # runs only the quarantined group, rerunFailingTestsCount=1
bash scripts/quarantine-list.sh             # prints the current list; exit code stays 0 (listing is not a gate)
```

Verified today: `-Pquarantine` runs exactly one test (`QuarantineMechanismTest`), and
`scripts/quarantine-list.sh` reports `Total: 1`. Promotion rule: green under `-Pquarantine` for 10
consecutive days, then drop the tag.

## Coverage

Two ratchets, both measured values rounded down, both failing on regression rather than aspiration.

### Java — JaCoCo, bound to `package`

`core/pom.xml`, execution `coverage-ratchet`, scoped to `service/**` and `util/**` only:

| Counter | Floor | Measured now |
| --- | --- | --- |
| `INSTRUCTION` | `0.95` | 96.67 % (19 232 / 19 895) |
| `BRANCH` | `0.84` | 85.61 % (2 231 / 2 606) |

The whole-bundle instruction ratio is 94.46 % — lower because the exporters, servlets and models are
not in the gate's `includes`. It is bound to `package`, not `verify`, because Cloud Manager runs
`package`. `mvn -o -B -ntp -pl core package` prints `All coverage checks have been met.`

### Frontend — Vitest thresholds

`ui.frontend/vitest.config.ts`, provider `v8`, `reportsDirectory: 'coverage'`, excluding
`src/test/**`, `*.test.*`, `src/main.tsx` and `src/api/mock.ts`:

```ts
thresholds: { lines: 98, branches: 90, functions: 96, statements: 96 }
```

Recorded in the config comment (measured 2026-12-15): lines 98.01 %, branches 90.44 %, functions
96.94 %, statements 96.21 % — all above the floor, and the branches figure is the tight one (opt for
the false arm of a guard and the `catch` of a `try` before hunting for an uncovered line).

### Why `lcov` must stay in the reporter list

`vitest.config.ts` emits `['text', 'json-summary', 'html', 'lcov']` and the comment says why: `lcov`
is what the Sonar scripts feed to the server. `scripts/sonar.sh` refuses to run without
`ui.frontend/coverage/lcov.info` (and `core/target/site/jacoco/jacoco.xml`), and passes both as
absolute paths because Sonar treats this repository as multi-module and would otherwise resolve them
relative to each module. Removing `lcov` from the reporter list breaks the local scan before it
starts.

## The frontend suite

`ui.frontend/src/test/setup.ts` is one line: `import '@testing-library/jest-dom/vitest';`
(`setupFiles` in `vitest.config.ts`). `globals: true` is on, but test files still import
`describe/it/expect/vi` from `vitest` — keep doing that.

### Shared fixtures

`src/test/fixtures.ts` exports exactly two things, both used across suites:

```ts
export const capabilities = { role: 'admin' as const, canView: true, /* ... */ writable: true };
export function job(index: number, over: Partial<Job> = {}): Job
```

`job(index, over)` returns a terminal failure with the actions an operator can take on it
(`allowedActions: ['RETRY', 'REQUEUE', 'REMOVE']`) and merges `over` last, so a suite states only the
fields its case is about. The file exists because four suites used to carry four copies of
`capabilities` and two carried `job()` — a new required field on `Job` then had to be added in four
places.

### The shared client mock, and why the factory is async

```ts
// src/test/apiClientMock.ts
export function apiClientMock(options: ApiClientMockOptions = {}) { /* 24 keys, all vi.fn() */ }
```

```ts
// in every suite that renders a component
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock());
// with overrides:
vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock({ apiBase: '/api' }));
```

`vi.mock` factories are **hoisted above the imports**, so the factory cannot close over a normal
import — it has to `await import(...)` the shared module itself. That is the whole reason for the
async form; writing `vi.mock('../api/client', () => apiClientMock())` fails with an uninitialised
binding. The options exist because three suites need a different `apiBase`, two need a fixed
`auditCsvUrl`, and the bulk-action suites pin `newRequestId`.

Mock at the client boundary, never at the hook boundary: `hooks.test.tsx` and the page suites keep the
real TanStack Query cache, so what the test proves is the query behaviour (polling, invalidation,
cursor reset) and not a stub of it.

### Rendering pattern

```tsx
const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
render(<QueryClientProvider client={client}>{ui}</QueryClientProvider>);
```

`shell.test.tsx` mounts `App` whole (Header → JobsPage → table → detail → audit → about) and is the
only test that proves the parts compose: one URL selects the tab and the job, and the filters arrive
from console state. Component suites (`jobsPage.test.tsx`, `jobDetail.test.tsx`, `filters.test.tsx`, ...) mount
one component with the props `App` would pass.

`src/lib/*` modules are tested directly, one co-located `*.test.ts` per module
(`route.test.ts`, `views.test.ts`, `columns.test.ts`, `actions.test.ts`, ...). `query.ts` and
`storage.ts` have no file of their own; they are exercised through `consoleState.test.ts`,
`urlState.test.ts` and `views.test.ts`.

### Commands

```bash
npm test                 # vitest run
npm run test:coverage    # vitest run --coverage, enforces the four thresholds
npm run test:ui          # vitest watch
npm run typecheck        # tsc --noEmit --pretty false
```

### Playwright

Five projects in `playwright.config.ts`; each runs only what its environment can answer:

| Project | Test match | Needs | Command |
| --- | --- | --- | --- |
| `mock` | `e2e/mock/*.spec.ts` (console, axe, visual) | Vite dev server; `?mock=1` serves `src/api/mock.ts` — **no AEM** | `npm run e2e:mock` (runs in CI) |
| `normal` | `console`, `axe` | a real instance with the `all` package | `npm run e2e` |
| `api` | `api.spec.ts` | the real instance's HTTP API (no browser) | `npm run e2e` |
| `visual` | `visual.spec.ts` | the real instance + committed baselines | `npm run e2e` |
| `webkit` | same as `normal`, `Desktop Safari` | WebKit browser installed | `npm run e2e` |

```bash
npm run e2e                                                   # everything: mock + normal + api + visual + webkit
npm run e2e:mock                                              # hermetic subset only; what CI runs
npm run e2e:update                                            # rewrite visual baselines (review the PNGs)
npm run e2e:report                                            # open the last HTML report

# One project / tag at a time, via Playwright's own flags:
npx playwright test --project=normal                          # or api / visual / webkit / mock
npx playwright test --grep @smoke                             # or @a11y / @visual
npx playwright test --project=visual --repeat-each=3          # flake check
```

The `mock` project is hermetic: Playwright starts Vite (`npm run dev -- --port 5173 --strictPort`,
`reuseExistingServer: true`) — but only for runs that include the project (`AJM_E2E_MOCK=1`, set by
`e2e`/`e2e:mock`, or `--project=mock` / `--project mock` / a positional `e2e/mock/...` path on
the command line); live runs never boot Vite. The mock project runs fully parallel (no shared
server state); the live projects keep `workers: 1`. The dev
server is load-bearing, not a convenience: `?mock=1` requires `import.meta.env.DEV`, so a production
preview would disable the mock branch. CI runs it in `.github/workflows/e2e-mock.yml` (every PR and
push to `main`), after installing Chromium with `npx playwright install --with-deps chromium`. The
mock project carries its own axe and visual specs (`e2e/mock/axe.spec.ts`, `e2e/mock/visual.spec.ts`)
on the deterministic fixtures, so accessibility and layout regressions gate without an instance; the
mock visual baselines are named `*-mock.png` and platform-suffixed like the live ones. The workflow
excludes `@visual` until the `-mock-linux` baselines are generated on ubuntu and committed.

The live projects read `AJM_E2E_BASE_URL`, `AJM_E2E_USER`, `AJM_E2E_PASS` (default `admin`),
authenticate with basic auth because AEM answers an unauthenticated HTML request with a login page
rather than a 401 (token/IMS environments can replace the header via `AJM_E2E_AUTH_HEADER`), and
need the `all` package installed. They **fail fast instead of skipping**:
`requireLiveInstance` and `requireJob` in `e2e/support.ts` throw a message (no instance, no jobs)
rather than reporting a green test that ran nothing. Visual snapshots compare with
`maxDiffPixelRatio: 0.002` and `threshold: 0.2`, freeze animations/caret, and are OS- and
project-suffixed (`<name>-visual-darwin.png` / `-linux.png`) — never copy a PNG across platforms,
regenerate it there with `npm run e2e:update`.

### Clientlib freshness

The generated clientlib (`js/`, `css/`, `js.txt`, `css.txt` under
`ui.apps/.../clientlibs/jobmanager-dashboard`) is gitignored and rebuilt on every Maven build:
`ui.frontend` runs `npm run build`, which writes the bundle through
`ui.frontend/scripts/publish-clientlib.mjs` before `ui.apps` is packaged. Only the hand-written
`.content.xml` is tracked, so there is no committed copy that can go stale; a local `npm run build`
produces the same files.

## The DTO contract loop

One checked-in fixture is read by both sides, so a field rename fails the Java build before the SPA
build and cannot be half-applied.

```
core/src/test/resources/contract/dto-contract.json
   ├── core/src/test/java/.../model/DtoContractTest.java        (reflects JobDtos records)
   └── ui.frontend/src/test/dtoContract.test.ts                  (parses types.ts with the TS compiler)
```

Shape of the fixture (real entries):

```json
{
  "generatedFrom": "core/src/main/java/io/github/rohithv16/aem/jobmanager/model/JobDtos.java",
  "measuredOn": "2026-12-12",
  "dtos": [
    { "dto": "Topic", "ts": "Topic", "fields": ["topic", "label", "vendorId"] },
    { "dto": "ScheduledPage", "ts": "ScheduledResponse",
      "fields": ["items", "filteredOut", "scopedToConsole"],
      "tsExtras": ["total", "generatedAt", "readOnlyMode", "writable", "canCancel", "horizonDays", "note"] }
  ],
  "excluded": [
    { "dto": "ActionRequest", "reason": "request/API-only shape not consumed by the SPA; add a TS interface and move it into dtos when consumed" }
  ]
}
```

* `dto` is the nested record name in `JobDtos`; `ts` is the interface name in `types.ts` (they differ
  when the model composes extra fields, e.g. `ScheduledPage` → `ScheduledResponse`).
* `fields` must equal the record components **in declaration order** — `DtoContractTest` compares the
  two lists with `assertEquals`.
* `tsExtras` are fields the Sling model adds on top of the DTO; the TS side compares the union of
  `fields` + `tsExtras` against the interface, **sorted**, so order does not matter on that side.
* `excluded` entries need a `reason` longer than 10 characters; `dtoContract.test.ts` enforces it.
  Every public record in `JobDtos` must appear in `dtos` or `excluded` — an unclassified record fails
  `everyPublicRecordIsClassified`.

### Worked example: add a field to `Topic`

1. **Java record** — `JobDtos.java`:
   `public record Topic(String topic, String label, String vendorId, String description) { }`
2. **Fixture** — the `Topic` entry's `fields` becomes
   `["topic", "label", "vendorId", "description"]`, appended in the same position as the record
   component.
3. **TypeScript** — the `Topic` interface in `src/api/types.ts` gets `description?: string;`.
4. **Producers** — whatever builds the DTO (`JobMapper`, a model, the servlet) now has to supply the
   value; the compiler points at every call site.
5. **Tests** — `mvn -o -B -ntp -pl core test -Dtest=DtoContractTest` and
   `npx vitest run src/test/dtoContract.test.ts`.

Order of failure is the point: skip step 1 and the TypeScript test fails; skip step 2 and the Java test
fails first (the Java message names `dto-contract.json` and the DTO); skip step 3 and
`dtoContract.test.ts` fails with the two field lists diffed. A brand-new record additionally needs to
be classified in `dtos` or `excluded` before either build goes green.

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
