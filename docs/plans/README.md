# Execution plans — index

Source of truth for *what* to build: [`../roadmap-ideas.md`](../roadmap-ideas.md) (57 surviving ideas after your deletions).
This directory is the source of truth for *how and in what order*.

**Status: all eight phases complete — 2026-12-11.** Every retained feature row is `DONE` and
verified against a running AEM SDK or by the named test gate. Three rows were removed by owner
decision before release (F5.5 tenant profiles, F8.9 extension SPI, F8.10 federation); F8.11 was kept
and extended to Slack, Teams and email. `CHANGELOG.md` carries the per-feature record.

> The status columns **inside** the `phase-*.md` files are the execution record and a few still show
> their interim value (for example the phase 2 rows marked `TODO`). Those files are not rewritten
> after the fact; this index, the code and `CHANGELOG.md` are the current state.

## Phases

| Phase | Plan | Ideas | Goal | Status |
|---|---|---|---|---|
| 1 | [phase-1-correctness.md](phase-1-correctness.md) | 1, 2, 3, 5, 6, 24, 25, 27 | The console tells the truth about state, actions and its own environment | **8/8 DONE** |
| 2 | [phase-2-triage.md](phase-2-triage.md) | 4, 7, 8, 9, 10, 75 | Operators can triage a production incident without leaving the console | **6/6 DONE** |
| 3 | [phase-3-ux.md](phase-3-ux.md) | 33, 34, 35, 36, 37, 38, 39, 40 | It behaves like a modern enterprise console: links, keyboard, honest counts, reflow | **8/8 DONE** |
| 4 | [phase-4-motion.md](phase-4-motion.md) | 42–49 | Motion answers "what changed / where did I come from / is it working" | **8/8 DONE** |
| 5 | [phase-5-adoptability.md](phase-5-adoptability.md) | 11, 12, 13, 14, 15, 16 | Another enterprise can install it without forking code | **5/6 DONE** (F5.5 removed) |
| 6 | [phase-6-observability.md](phase-6-observability.md) | 26, 28, 29, 30, 31, 32 | The console is itself observable, and it explains its own failures | **6/6 DONE** |
| 7 | [phase-7-audit-security.md](phase-7-audit-security.md) | 18, 19, 21, 22, 23 | The audit trail is provable and access is explainable | **5/5 DONE** |
| 8 | [phase-8-quality-extensibility.md](phase-8-quality-extensibility.md) | 17, 54, 57, 58–65 | Release safety and outbound notifications | **9/11 DONE** (F8.9/F8.10 removed; F8.11 extended) |

**Total: 58 feature rows; 55 shipped, 3 removed by owner decision (F5.5, F8.9, F8.10).** The phase
tables contain one row beyond the 57 surviving ideas: F2.6 (scheduled and delayed retries, idea #75)
was added from the API-gap review after the idea cut, and is shipped too.

## Notes on the completed set

- Phase 1 also closed the store tests deferred from F1.5; F3.1's route test landed under F8.2.
- Phase 4 motion is CSS and the Web Animations API only; no motion library was added.
- Phase 6 sinks fan out after the durable JCR audit commit; the commit, not a sink, gates a write.
- Phase 7 splits the service path four ways (read / write / append-only audit / retention) and proves
  it with `hasPermission` probes in `diagnostics.model.json`.
- Phase 8's browser gates (Playwright, axe, visual) run outside `mvn verify` by design; the rollback
  drill `20261211T121426Z-6354` is recorded in `docs/release.md`.

## Dependency rules (as executed)

- **Phase 1 before everything.** 1 → 2 → 5 was the strict chain: the raw state is what policy
  evaluates, and policy is what `dryRun` renders.
- **6 before 8 and 9** — clustering and cursor pagination both depend on honest truncation reporting.
- **2 before 37** — honest selection needs per-item `blockedReason` to explain why a selected job was skipped.
- **42 before 43–49** — motion tokens and the reduced-motion gate came first.
- **13 before 12**, **16 before 11**, **19 before 18 and 21** — topology before the publish profile,
  configurable groups before CA-Config resolution, and the service-user split before the chain and receipts.
- **66 (ledger) was cut** and is not part of this plan set.

## Rules every subagent must follow

1. **No git operations** — no `git add`, no commit, no branch, no stash. The user commits.
2. **Toolchain:** `export JAVA_HOME=/opt/homebrew/opt/openjdk@25` and `export PATH=/opt/homebrew/opt/node@24/bin:$PATH`. JDK 21 is rejected by the enforcer; Node 21 breaks Vitest.
3. **Always `clean` when reinstalling a bundle** — incremental `-PautoInstallBundle` has shipped an ECJ-internal-error class with `BUILD SUCCESS` before.
4. **No `sling.servlet.paths`.** New endpoints bind to a resource type under `.../content/dashboard/jcr:content/api` and their content node ships in `ui.apps`.
5. **Additive JSON only.** Never rename or remove an existing DTO field.
6. **Every write** passes role → CSRF → read-only mode → policy, and writes an INTENT audit record first.
7. **Verify, don't assert.** Each feature must be exercised against the local instance (`http://localhost:4502`, `admin:admin`) and the output pasted into the report.
8. **Read-only mode is ON by default.** Features that need a write test flip `readOnlyMode` in `ui.config/.../JobManagerConfig.cfg.json`, test, then restore `true`.
9. **Idempotent config.** Changes to `RepositoryInitializer~aem-job-manager.cfg.json` must not duplicate existing ACEs or groups on re-import.
10. **Update docs with the code** — `docs/api.md`, `docs/permissions.md`, `docs/operations.md`, `README.md`, `CHANGELOG.md` as applicable.

## Status legend

`TODO` · `WIP` · `DONE` (built + verified) · `BLOCKED` (reason recorded in the plan)
