<!-- One concern per pull request. Fill every section; delete a section only when it truly does not apply. -->

## What changed

<!-- The change, in the terms a reviewer needs: which module, which endpoint, which component. -->

## Why

<!-- The failure this prevents, the number it moves, or the ticket. "Refactor" is not a reason. -->

## Scope

- [ ] `core` (bundle, API)
- [ ] `ui.frontend` (React, rebuilt clientlib)
- [ ] `ui.apps` (page, components, content nodes)
- [ ] `ui.config` (OSGi config, repoinit, service users)
- [ ] `dispatcher` (**not** in the `all` package — needs its own pipeline step)
- [ ] `all` / build files / CI / scripts

## Gate output

Paste the real tail, not a claim.

```
$ mvn -o -B -ntp clean verify
...
[INFO] BUILD SUCCESS

$ cd ui.frontend && npm run typecheck && npm run test:coverage
...
```

## Docs

- [ ] `CHANGELOG.md` — entry added under `1.0.0 — unreleased`
- [ ] `docs/` updated (which file):
- [ ] Not needed, because:

## Contract and coverage

- [ ] No response shape changed
- [ ] `contract/dto-contract.json`, `JobDtos` and `ui.frontend/src/api/types.ts` changed together
- [ ] Coverage floors in `core/pom.xml` / `vitest.config.ts` unchanged
- [ ] New branches are covered by tests

## UI

- [ ] Not a UI change
- [ ] Screenshots attached: default, empty, error and narrow width as touched
- [ ] Keyboard path exercised (the table has its own model)
- [ ] `npm run e2e` run against a live instance (not required, say if you skipped it)

## Dispatcher impact

- [ ] None — nothing under `dispatcher/` changed
- [ ] Changed: describe the filter/rule and how it was verified, since the `all` package does not
      carry it

## Not verified

<!-- What you did not run and why. "Not run against a live SDK" is useful; silence is not. -->
