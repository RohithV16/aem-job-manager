# Execution ledger

Chronological record of who built what, and what runs next. Keep this file short; it exists so a
fresh session can resume without re-reading the whole transcript.

## Batch log

| # | Date | Agent(s) | Scope | Outcome |
|---|---|---|---|---|
| B1 | 2026-12-10 | 6 reviewers | Idea generation (80 raw → 74 deduped) | `docs/roadmap-ideas.md`; later trimmed to 57 by the owner |
| B2 | 2026-12-10 | 1 implementer | F1.1 real Sling states | DONE, 26 tests |
| B3 | 2026-12-10 | 1 implementer | F1.2 action-policy matrix | Interrupted mid-verify; completed by orchestrator (request store ACL, read-only restore) |
| B4 | 2026-12-10 | 1 Java + 1 frontend | F1.7 sampler, F4.1 motion grammar | Both DONE; sampler proves 60 s snapshots with no traffic |
| B5 | 2026-12-11 | 1 Java + 1 frontend + 1 docs | F1.3+F1.5, F3.1, F1.8 packaging | All three interrupted; orchestrator finished F1.3/F1.5 (request store, 207, replay), F3.1 verified in browser, F1.8 written from scratch |
| B6 | 2026-12-11 | orchestrator | F1.4 query types, F1.6 break-glass, F1.8 dispatcher+probe | Phase 1 closed 8/8; 60 core tests, 21 frontend tests |
| B7 | 2026-12-11 | 1 website agent | `site/` from the brief | Interrupted with `site/` partially written (index.html + app.js + assets) |
| B8 | 2026-12-11 | 3 agents: Phase 2 implementer, code reviewer, docs+site | F2.1–F2.6; `docs/reviews/code-review.md`; docs accuracy + site | DONE — 86 core tests, site rebuilt |
| B9 | 2026-12-11 | 1 fixer | Review findings C1/H1–H7/M1–M10/L | DONE — 95 core / 31 frontend; C1 later found incomplete |
| B10 | 2026-12-11 | 1 implementer + 1 verifier | Phase 3 F3.1–F3.7; fix verification | F3.2–F3.7 DONE (112 tests); 26 VERIFIED, 2 PARTIAL |
| B11 | 2026-12-11 | orchestrator | C1 residual (markIncomplete), marker scoping, M1 truncation | DONE — 95 core; `hasMore:true, truncated:false` reachable |
| B12 | 2026-12-11 | 1 implementer + 1 reviewer | F3.8 gaps + Phase 4 F4.2–F4.8; Phase 3 review | DONE — 132 tests; 1C/3H/10M/8L |
| B13 | 2026-12-11 | 1 fixer | Phase 3 review findings + server `canRedrive` | DONE — 100 core / 149 frontend |
| B14 | 2026-12-11 | 1 implementer + 1 reviewer | Phase 5 F5.1–F5.6; Phase 4 hands off | DONE — 128 core / 154 frontend; 2C/4H/7M/5L found |
| B15 | 2026-12-11 | 1 implementer + 1 reviewer | Phase 6 F6.1–F6.6; Phase 5 review | DONE — 166 core / 157 frontend; 4H/7M/9L found |
| B16 | 2026-12-11 | 1 fixer | Phase 5 findings + doc claims | DONE — 183 core / 157 frontend |
| B17 | 2026-12-11 | 1 fixer | Phase 6 findings + managedGroups product decision | DONE — 207 core / 157 frontend; groups ship managed, audit fails closed |

## Standing rules

- One Maven owner per batch. Two agents running `mvn` in one module corrupt `target/`.
- File fences per agent; no agent edits another's fence. The orchestrator verifies every claim.
- No git mutations by any agent. The owner commits.
- `mvn clean verify` before any "done"; incremental builds have shipped a class with an embedded
  ECJ error and reported `BUILD SUCCESS`.
- Read-only mode is the shipped default. Write tests use break-glass elevation or a temporary config
  flip that is restored.

## Batches (queue closed — all phases delivered)

| Batch | Scope | Agents |
|---|---|---|
| B20 | Phase 8 extensibility (F8.9–F8.11) + review of F8.1–F8.8 | 1 implementer + 1 reviewer |
| B21 | Final: full-suite review, docs/site truth pass, release-readiness report | 3 agents in parallel (no two build) |

> **Closed 2026-12-11:** all eight phases are `DONE`, so the B20/B21 queue above is complete. The
> current status is the index at [README.md](README.md); the phase tables below it are the
> historical execution record.

## Product decisions recorded

- **Groups come from config; the add-on ships no principals.** `managedGroups` defaults to
  `false`, repoinit creates no `aem-job-manager-*` groups and no group ACLs, and permission comes
  only from the customer's `adminGroups`/`operatorGroups`/`viewerGroups`, as in aem-groovy-console.
  The shell (page + clientlib) is readable by `everyone` so the SPA can load and say which keys to
  configure; the data stays gated in Java. This reverses an earlier "ship managed groups" decision
  that made a first install work but made the add-on own the customer's principals.
- **Audit durability is JCR, never a sink.** A sink acknowledgement cannot satisfy the
  fail-closed gate; sinks fan out after a successful commit.
- **Four service users, not three.** Append-only audit cannot also delete an expired day bucket;
  `read`/`write`/`audit`/`retention` split, and no record-writing path reaches `retention`.
- **The audit chain is tamper-evident, not tamper-proof.** A principal who can write
  `/var/aem-job-manager/audit` can recompute it; the seal or an external copy is what makes forgery
  infeasible. Stated verbatim in `docs/permissions.md`.
- **Audit records writes and refusals, not successful reads.** Read audit does not scale (a JCR
  write per page view at 100+ operators) and buries the writes. `auditReadOperations=false` by
  default; read successes remain visible in `metrics.prom`. The Audit tab is admin-only.
- **`scope=custom` with nothing configured is empty, not everything.** A console with no
  `topicPrefixes` and no vendor topics returns an empty list with a `NO_TOPICS_CONFIGURED` notice
  and a link to All topics, instead of silently scanning Sling's whole queue.
- **Ownership is annotation-only.** It classifies topics for display and scope; it never gates a
  write or hides a job from a caller entitled to see it.

Dependencies that constrain the order: 19 before 18/21 (service-user split before audit chain and
receipts); 42 before 43–49 (motion tokens before the animations); 13 before 12 (topology probe before
the publish profile); 6 before 8/9 (query targeting before cursor and clustering).

## Known traps (learned the hard way)

- `scheduler.concurrent` needs the `:Boolean` type hint, or the whiteboard silently drops the task.
- `sling.servlet.methods=POST,DELETE` did not bind; one method per servlet component.
- A `useCallback` below an early `return` crashes the SPA with React #310. Run the Vite dev build.
- `JobManager.findJobs` takes a `long` limit; `retryJobById` returns a `Job`, not a boolean.
- The stock AEMaaCS dispatcher filters **allow** `*.model.json` under `/content` — the console ships
  a deny fragment for exactly that reason.
- `?depth=n` on a Sling `.json` request does not list children the way you expect; use `.n.json` or
  the QueryBuilder to inspect a large node.
