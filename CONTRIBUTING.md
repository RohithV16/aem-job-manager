# Contributing

## Before you start

Read [docs/getting-started/development.md](./docs/getting-started/development.md) for the toolchain,
module layout and what each CI gate covers, and
[docs/getting-started/configuration.md](./docs/getting-started/configuration.md) if your change touches
an OSGi key. This file covers what a change has to satisfy before it can merge.

## Before opening a PR

```bash
# Full Maven reactor gate (compile, Java tests, JaCoCo floor, frontend tests, aemanalyser)
mvn -B -ntp clean verify

# Local frontend checks and hermetic mock E2E suite (no AEM required)
cd ui.frontend && npm run typecheck && npm run test:coverage && npm run e2e:mock

# Deploy current SNAPSHOT to a local AEM SDK author instance (http://localhost:4502)
./scripts/deploy-local.sh
```

## What must pass

CI (`.github/workflows/sonarcloud.yml`) runs two distinct jobs: `pr-gate` executes the Maven `verify`
lifecycle (with no OIDC token and no `sonar:sonar` upload — an intentional boundary so untrusted fork
PRs cannot obtain OIDC credentials) on pull requests and uploads the installable `all` package as an
artifact; `main-analysis` runs SonarCloud OIDC analysis only on manual `workflow_dispatch` against
`main`. Merges to `main` do not trigger either job automatically. The `pr-gate` job covers:

- Java 21 bytecode compilation (the enforcer accepts JDK 21+; CI runs JDK 25 and
  `.cloudmanager/java-version` pins the pipeline JDK to 21 — see
  [development.md — Java versions](./docs/getting-started/development.md#java-versions));
- the full Java suite (JUnit 6/Jupiter, AEM Mocks, Mockito);
- the JaCoCo floors in `core/pom.xml` at `package`;
- `ArchitectureRulesTest` and `DtoContractTest`;
- FileVault package and HTL validation (warnings are errors);
- the `aemanalyser` `project-analyse` goal;
- frontend dependency audit, build, typecheck, Vitest coverage thresholds and the DTO contract test.

`.github/workflows/e2e-mock.yml` runs the hermetic `mock` Playwright project (console, flows,
journeys, axe, responsive and `@visual` specs) on every pull request and push to `main`, with both
`-mock-darwin` and `-mock-linux` baselines committed so mock visual regression gates in CI; only
the live `normal`/`api`/`visual`/`webkit`/`firefox` specs need a local AEM SDK and remain outside
CI.
`scripts/release-gate.sh` is the stricter release script: `--stage build` runs offline
`mvn -o -B -ntp clean verify` (compile, Java tests, JaCoCo ratchet, frontend bindings and
`aemanalyser`, failing when the analyzer reports warnings), `--stage verify` runs frontend
typecheck/coverage, lists quarantined tests and checks that `dto-contract.json` exists, and
`--stage publish` prepares checksums (uploading only when `AJM_PUBLISH=1`). It is a release tool,
not a development loop.

## Coverage rules

Floors are hardcoded in the build files. `coverage-baseline.properties` records the measurement they
came from — editing it changes no gate.

| Scope | Floor | File |
| --- | --- | --- |
| `core` `service` + `util`, instruction | 0.95 | `core/pom.xml` |
| `core` `service` + `util`, branch | 0.84 | `core/pom.xml` |
| `ui.frontend/src`, lines / branches / functions / statements | 98 / 90 / 96 / 96 | `vitest.config.ts` |

- A new branch needs a test that takes it, or the branch floor drops.
- Do not lower a floor to get a change in. Do not add an exclusion to dodge a floor; the Java
  ratchet's `service` + `util` scope and the frontend's test/mock exclusions are deliberate and
  already minimal.
- DTOs, model exporters, configuration and the audit layer are outside the Java ratchet because
  they are shape, not behaviour. That is not a licence to leave a service untested.
- A floor moves up after a release that exceeds it, never ahead of the tests that would support it.

## The DTO contract loop

`core/src/test/resources/contract/dto-contract.json` is checked in and read by both sides:
`DtoContractTest` reflects the Java records in
`core/src/main/java/io/github/rohithv16/aem/jobmanager/model/JobDtos.java`, and
`ui.frontend/src/test/dtoContract.test.ts` parses `types.ts`. A rename on one side fails the build;
that is the point.

When you change a response shape:

1. Change the Java record.
2. Change `ui.frontend/src/api/types.ts` to match.
3. Update `core/src/test/resources/contract/dto-contract.json` — add, rename or remove the field, in
   the same commit.
4. Add a new record to the fixture's `dtos` list, or to `excluded` with a reason. `DtoContractTest`
   fails on any public record in `JobDtos` that is neither.
5. Let CI run both halves — the Java contract test and the Vitest suite.
6. Update [docs/reference/api.md](./docs/reference/api.md) for anything a caller can see.

Do not regenerate the fixture from the code without reading the diff — the fixture is the
independent copy; regenerating it from the thing it checks turns the test into a tautology.

## Tests

- Every behaviour change carries a test that fails without it. A test that passes against the old
  code proves nothing.
- JUnit 6 (Jupiter) with AEM Mocks (`io.wcm.testing.aem-mock.junit5`) and Mockito. Servlet behaviour is
  exercised by the servlet harness tests, not only by unit tests of the service underneath.
- The suite runs in UTC, `en_US`, UTF-8. Do not assert on a formatted date without pinning the zone
  the way the existing tests do; `DeterminismTest` fails if those properties are removed.
- `@Tag("quarantine")` is for a test that is genuinely flaky: owner, expiry and the promotion rule in
  the javadoc above the tag, as `QuarantineMechanismTest` shows. It is not a way to land a red test;
  the default suite excludes the group and the release gate lists it.
- Frontend: Vitest + Testing Library, `src/**/*.test.ts(x)`. A component change needs a test at the
  level the user operates it, not a snapshot of internals.
- The hermetic Playwright `mock` suite (`ui.frontend/e2e/mock`) needs no running instance and runs
  in CI (`e2e-mock.yml`); the live projects under `ui.frontend/e2e` need a local SDK and remain
  outside the main Maven reactor. If your change affects layout, keyboard behaviour or
  accessibility, exercise it against a local SDK and say so in the pull request.

## Documentation and the changelog

Both are part of the change, not a follow-up.

- **`CHANGELOG.md`** — required for any behaviour change, fix, new endpoint, configuration key or
  compatibility break. Add the entry under `## Unreleased`, in the section that matches the kind of
  change, in the voice the file already uses: what changed, why, and what was wrong before. A
  release heading is not created by hand; the release workflow owns versioning.
- **`docs/`** — an endpoint change updates [docs/reference/api.md](./docs/reference/api.md); a role,
  group or permission change updates [docs/security/access-control.md](./docs/security/access-control.md);
  a configuration key or default updates [docs/getting-started/configuration.md](./docs/getting-started/configuration.md);
  a log line or console health check updates [docs/operations/operations.md](./docs/operations/operations.md);
  a package or module boundary change updates [docs/architecture/modules.md](./docs/architecture/modules.md);
  architecture changes also update [docs/architecture/architecture.md](./docs/architecture/architecture.md)
  and, when the shape moves, `docs/diagrams/01-architecture.drawio` (plus `build_diagrams.py`).
- Comments in the code explain why, not what. The existing code carries the reason a decision was
  made and the failure it prevents; match that.

## Commit style

From `git log`, the convention is a conventional-commit prefix, an optional scope, and a lowercase
sentence that says what the commit does. The body explains the failure it prevents or the number it
changes.

```
fix(core): route the shared resolver helper through tryOpen
refactor(core): split the api package and give every collaborator an interface
ci: run Sonar on pull requests only (#12)
chore: make the local Sonar scan usable and clear what it found
```

| Prefix | Used for |
| --- | --- |
| `feat` | a new capability |
| `fix` | a defect, including the ones an audit found |
| `refactor` | a move or a split with no behaviour change |
| `test` | test-only change |
| `ci` | workflows, scripts that only CI uses |
| `docs` | documentation only |
| `chore` | build, tooling, dependency housekeeping |

Example scopes: `core`, `console`, `scripts`, `site`, `release`, `sonar`, `ui`, `config`,
`changelog`. A sweep that touches several areas uses the prefix alone. One commit per coherent
change; a rename and the behaviour change it enables do not belong in the same commit if either can
be reviewed on its own.

## Pull requests

Open against `main`. The template asks for what changed, why, the gate output and the doc/changelog
entries; fill it in rather than deleting the sections.

- One concern per pull request. A refactor that also fixes a bug goes in as two, in that order.
- Link or paste the CI result for the head commit. A claim that the gate passed, without evidence, is
  not evidence.
- Say what you did not verify. "Not run against a live SDK" is useful; silence is not.
- UI changes need a screenshot of the affected state, including the empty, error and narrow-width
  states you touched.
- Dispatcher fragment changes (`docs/dispatcher/`) need an explicit note: customers copy that
  fragment into their own dispatcher configuration; it is not in the `all` package.

CI on a pull request runs `sonarcloud.yml` (`pr-gate`, no Sonar upload) and `e2e-mock.yml` (see [What must pass](#what-must-pass)). Run `bash scripts/sonar-local.sh --no-start` locally or dispatch `main-analysis` on `main` for Sonar analysis.
`.github/workflows/release.yml` is manual (`workflow_dispatch` with the required `bump` input and the
`github_release` / `maven_central` checkboxes; at least one publish target is required, and Central
auto-publishes when selected and credentials exist); `.github/workflows/beta.yml` cuts branch
prereleases. Central backfill for an already-tagged version is out-of-band and cannot be driven by
`release.yml`. Do not add a second plain full-build workflow.

## Do not

- **Publish a `-SNAPSHOT`.** Releases go through the manual `release` workflow, which sets the
  version, tags it and publishes the artifacts when `maven_central` is selected (the release profile
  auto-publishes and waits until live). The publish stage of `scripts/release-gate.sh` refuses a
  snapshot when `AJM_PUBLISH=1`.
- **Commit a secret.** No tokens, passwords, keystores or `.env` files; `.gitignore` already covers
  the usual shapes. Local AEM credentials are `admin:admin` and belong nowhere else. The Sonar token
  is read from the environment (`SONAR_TOKEN`) or `~/.sonar-token`, never from the repository.
- **Tune the code to quiet a scanner.** Do not add a `@SuppressWarnings`, a Sonar exclusion, a
  widened catch, a null-check that cannot fail, or a test with no assertion to make a finding go
  away. Fix the finding or state why it is wrong in the pull request; the same applies to an
  analyser warning that the release gate treats as fatal.
- **Weaken a gate to land a change** — no lowered coverage floor, no skipped test, no
  `-DskipTests` in a workflow, no `@Tag("quarantine")` without an owner and a date.
- **Touch a generated or vendored file by hand.** The clientlib under
  `ui.apps/.../clientlibs/jobmanager-dashboard/` (`js/app.js`, `css/app.css`, `js.txt`, `css.txt`;
  `.content.xml` is hand-written and tracked) is produced by the frontend build; `ui.frontend/node/` and `node_modules/` are outputs. Edit the TypeScript and rebuild.
- **Add `sling.servlet.paths` / `@SlingServletPaths`.** `ArchitectureRulesTest` fails the build, because path-bound
  servlets cannot be permission-checked per resource the way the API tree can.
