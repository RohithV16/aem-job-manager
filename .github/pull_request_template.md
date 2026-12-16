<!--
One concern per pull request. Fill every section; delete a section only when it truly
does not apply. Keep the headings — reviewers and automation scan for them.
Title convention: type(scope): imperative summary, e.g. `fix(release): ...`, `feat(ci): ...`.
-->

## Summary

<!-- One or two sentences: what a reviewer sees in the diff, in their terms
     (which module, endpoint, component or workflow). -->

## Why

<!-- The failure this prevents, the number it moves, or the ticket.
     "Refactor" / "cleanup" is not a reason — name the concrete problem. -->

## Type of change

- [ ] Bug fix
- [ ] Feature
- [ ] Refactor (no behavior change)
- [ ] Build / CI / release pipeline
- [ ] Documentation only
- [ ] Dependency update (Dependabot — most sections below do not apply)

## Scope

- [ ] `core` (bundle, API, servlets, services)
- [ ] `ui.frontend` (React source; clientlib is rebuilt by Maven — never commit generated JS/CSS)
- [ ] `ui.apps` (page, components, content nodes, filter.xml)
- [ ] `ui.config` (OSGi config, repoinit, service users)
- [ ] `dispatcher` (**not** in the `all` package — needs its own pipeline step)
- [ ] `all` / build files / CI / scripts / workflows

## Gate output

Paste the real tail, not a claim. Run the smallest command covering the change;
escalate to the full gate when targeted results require it.

```
$ mvn -B -ntp clean verify
...
[INFO] BUILD SUCCESS

$ cd ui.frontend && npm run typecheck && npm run test:coverage
...
Statements   : 96.21% ( 3684/3829 )
Branches     : 90.44% ( 3030/3350 )
Functions    : 96.94% ( 985/1016 )
Lines        : 98.01% ( 3202/3267 )
```

<!-- For workflow/script-only changes, paste the equivalent evidence instead:
     YAML parse, unit tests (e.g. `cd scripts && python3 -m unittest test_next_version`),
     version-logic simulation against the real tags, or a dispatch/run link. -->

## Tests

- [ ] New or changed behavior is covered by tests (name the test files):
- [ ] Existing tests updated where behavior intentionally changed:
- [ ] No tests needed, because:

## Contract and coverage

- [ ] No response shape changed
- [ ] DTO shape changed: `core/.../model/JobDtos.java`, `contract/dto-contract.json` and
      `ui.frontend/src/api/types.ts` changed together; both contract tests pass
      (`DtoContractTest`, `dtoContract.test.ts`)
- [ ] Coverage floors unchanged (`core/pom.xml` JaCoCo ratchet, `ui.frontend/vitest.config.ts`)
- [ ] Floors recalibrated: measured values, reason, and `coverage-baseline.properties` updated:

## Docs

- [ ] `CHANGELOG.md` — entry added under `Unreleased`
- [ ] `docs/` updated (which file):
- [ ] `AGENTS.md` updated (module list / build commands changed):
- [ ] Not needed, because:

## UI / AEM verification

- [ ] Not a UI change
- [ ] Screenshots attached: default, empty, error and narrow width as touched
- [ ] Keyboard path exercised (the table has its own model)
- [ ] `npm run e2e` run against a live instance (or say why skipped):
- [ ] Installed the built `all` zip on a local SDK and exercised the change:

## Dispatcher impact

- [ ] None — nothing under `dispatcher/` changed
- [ ] Changed: describe the filter/rule and how it was verified, since the `all` package does not
      carry it

## Release impact

- [ ] None — no workflow, versioning or artifact changes
- [ ] `release.yml` changed: gate/publish behavior, inputs, or artifacts (all zip + core jar):
- [ ] `beta.yml` changed: version scheme, tagging, or prerelease contents:
- [ ] `scripts/next-version.py` changed: stable outputs verified unchanged (unit tests):

## Review and Sonar

- [ ] SonarQube check green (or findings addressed below):
- [ ] Review comments addressed (link the resolving commit):

## Not verified

<!-- What you did not run and why. "Not run against a live SDK" is useful; silence is not. -->
