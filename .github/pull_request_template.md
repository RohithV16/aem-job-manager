<!--
One concern per pull request. Title: type(scope): imperative summary
(e.g. `fix(release): ...`, `feat(ci): ...`). Delete a section only when it truly
does not apply.
-->

## Summary

<!-- What a reviewer sees in the diff (module / endpoint / component / workflow), 1-2 sentences. -->

## Why

<!-- The failure this prevents, the number it moves, or the ticket. "Refactor" is not a reason. -->

## Scope

- [ ] `core` (bundle, API)
- [ ] `ui.frontend` (React; clientlib rebuilt by Maven — never commit generated JS/CSS)
- [ ] `ui.apps` (page, components, filter.xml)
- [ ] `ui.config` (OSGi config, repoinit, service users)
- [ ] `dispatcher` (**not** in `all` — own pipeline step)
- [ ] `all` / build / CI / scripts / workflows

## Gate output

Paste the real tail, not a claim. Smallest command covering the change; escalate when needed.

```
$ mvn -B -ntp clean verify
...
[INFO] BUILD SUCCESS

$ cd ui.frontend && npm run typecheck && npm run test:coverage
...
```

<!-- Workflow/script-only changes: paste equivalent evidence (YAML parse, unit tests,
     version simulation, or a run link) instead. -->

## Tests, contract and coverage

- [ ] New/changed behavior covered by tests (name files):
- [ ] No response shape changed — or DTO changed in `JobDtos.java` + `contract/dto-contract.json`
      + `ui.frontend/src/api/types.ts` together, both contract tests pass
- [ ] Coverage floors unchanged — or recalibrated to measured values with
      `coverage-baseline.properties` updated:

## Docs and verification

- [ ] `CHANGELOG.md` entry under `Unreleased`; `docs/` / `AGENTS.md` updated if affected
- [ ] UI change: screenshots (default/empty/error/narrow), keyboard path, e2e or SDK install noted
- [ ] Dispatcher changed: filter/rule and verification described (`all` does not carry it)

## Not verified

<!-- What you did not run and why. "Not run against a live SDK" is useful; silence is not. -->
