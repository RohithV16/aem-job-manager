# Website brief — AEM Job Manager

Hand this file to the chat that builds the site. It is self-contained: what the product is, what is
shipped today (verified), what is *not* shipped yet, the design language, and the assets.

## 1. What it is

**AEM Job Manager** is an operations console for Adobe Experience Manager as a Cloud Service: a
single page inside AEM that makes Sling jobs — the asynchronous work queue behind asset processing,
replication, workflows and vendor integrations — visible and controllable.

One-liner for the hero: **"See every Sling job, know why it is stuck, and act on it without opening
five browser tabs."**

Audience, in order of urgency:

1. **Support / on-call engineers** who get "our publish is stuck" at 02:00.
2. **Platform owners** who need to prove what happened and who did it.
3. **Release managers** who ask "was it the release?".
4. **Security / compliance** reviewers who ask "prove that log was not edited".

## 2. What is shipped today (all verified on a running AEM SDK)

Write only these as *available*. Each was exercised against the live instance, not just compiled.

**Job visibility**
- Job list across every topic, with scope (application / platform / all), topic, state, time window
  and free-text filters; sortable; 500-row window with honest truncation warnings.
- **Real Sling state vs the bucket**: `slingState` carries `ERROR`, `GIVEN_UP`, `DROPPED`, `UNKNOWN`
  next to the normalised `FAILED`, so "the consumer threw" is distinguishable from "the retry budget
  is spent" and from "there was no consumer at all".
- **State filters push down to Sling query types** (`ACTIVE`, `QUEUED`, `SUCCEEDED`, `STOPPED`,
  `ERROR`+`GIVEN_UP`+`DROPPED`), so a filtered list is complete instead of "the newest 250 rows".
- Full-page job detail: **phase cards** derived from the job's own progress step counter (not only
  from log markers — jobs that never log "Phase N:" used to show an empty tab), progress log with
  copy/download, properties table, metadata sidebar.
- KPI strip, 24-hour trend sparklines, per-topic statistics.
- **Metrics sampling runs on a timer**, so the trend keeps filling while nobody has the console open
  (it used to sample only when someone loaded the page).

**Control, with a policy that cannot lie**
- Stop / retry / requeue / remove, bulk actions with a mandatory reason.
- **One action-policy matrix** (`JobActionPolicy`) is the single source of truth for the button, the
  API and the executor; every job carries `allowedActions[]` and `blockedReasons{}`
  (`READ_ONLY`, `ROLE_TOO_LOW`, `OOTB_PROTECTED`, `RETRIES_EXHAUSTED`, `UNKNOWN_STATE`, …).
  No button is rendered that the endpoint would refuse.
- **Stop is an observation, not a hope**: the outcome is `STOPPED`, `CANCELLED_OTHER` (it finished
  another way), `STOP_REQUESTED` (still running) or `VANISHED` — never a false success.
- **Plan → apply**: `dryRun` returns exactly what would happen and writes nothing; `requestId` (UUID)
  makes submit idempotent, so a timed-out client replays the first result instead of stopping twice;
  mixed batches answer `207` with per-item outcomes and a summary.

**Safety**
- **Read-only by default.** A fresh install cannot act on jobs.
- **Break-glass elevation**: an admin enables writes for a bounded window from the UI — reason,
  optional ticket, expiry, countdown in the header, scheduled expiry that is audited. `allowElevation:false`
  makes read-only a hard lock. Effective write mode is one field (`capabilities.writable`) that every
  write path consults.
- **Tamper-evident-intent audit trail**: every write writes an `INTENT` record before it mutates, and
  an `OK`/`FORBIDDEN` after; purge is fail-closed (no intent → no purge).
- **Edge protection**: the stock AEMaaCS dispatcher filter set allows `*.model.json` under `/content`,
  so the console ships a deny fragment and an **anonymous-reachability probe** that reports
  `OK` / `FAIL` / `WARN` / `SKIPPED` — and never reports "protected" for a URL it could not reach.
- Roles from AEM groups (viewer / operator / administrator), service user with narrowed ACLs,
  `deny jcr:read for everyone` on the console tree plus group allows.

**Interface**
- React 19 + TypeScript, no framework dependencies beyond TanStack Query; ~110 kB gzipped JS.
- Light and dark themes, density-minded tables, keyboard-first, **motion preference** (full / subtle /
  off) with OS reduced-motion winning over the stored choice.
- **Deep links**: `?job=<id>` opens a job, Back restores the list with filters and scroll, unknown ids
  degrade to a recoverable panel.
- Every surface has an empty state that says what is missing and what to do next.

## 3. What is NOT shipped (do not claim it)

48 features are planned across seven further phases. Site copy may say "on the roadmap", never "available":

- Triage at scale: failure clustering, quarantine + redrive, keyset pagination, requeue lineage,
  "why is this queued job not running", **scheduled/delayed retries**.
- UX: triage-first views, command palette, table keyboard model, column chooser, i18n + white-label.
- Motion: changed-since-poll row flash, interpolated progress, reduced-motion preference.
- Adoptability: publish tier, topology probe, ownership registry, BYO groups.
- Observability: self-instrumentation, structured logs, health checks, queue SLO board, diagnostics.
- Audit hardening: append-only audit with structured-log forwarding, split service users,
  access attestation.
- Quality: coverage ratchet, contract tests, E2E, a11y + visual regression, load/soak, release gate.

## 4. Design language

The console is an *enterprise operations surface*, not a marketing dashboard: neutral, dense, flat,
one accent, tabular numbers. The website should feel like the product, not like a theme park.

| Token | Light | Dark |
|---|---|---|
| background | `#f7f8fa` | `#0b0e14` |
| surface | `#ffffff` | `#11151c` |
| border | `#e4e7ec` | `#232b36` |
| text | `#101828` | `#e6eaf0` |
| muted | `#475467` | `#a4b0c2` |
| accent | `#175cd3` | `#84adff` |
| success | `#067647` | `#75e0a7` |
| warning | `#b54708` | `#fdb022` |
| danger | `#b42318` | `#fda29b` |

- Type: system stack (`-apple-system, Segoe UI, Roboto…`), base 13 px in the console, 16 px on the
  site; mono is `ui-monospace, SFMono-Regular, Menlo` for ids, topics and code.
- Radii 6–8 px, 1 px borders, shadows only at `0 1px 2px rgb(16 24 40 / 4%)`.
- Motion: 90 ms / 160 ms / 260 ms, `cubic-bezier(.2,0,0,1)`; nothing bounces.
- Copy: short, declarative, no exclamation marks, no "revolutionise". State behaviour, not adjectives.

## 5. Assets

- `docs/website-assets/job-detail.png` — full-page job detail, 1440 px, light theme (phase cards,
  metadata sidebar, progress bar).
- `docs/website-assets/job-detail-900.png` — the same view at 900 px, showing the responsive collapse.

Ask the product owner for fresh captures of the list, the audit trail and the elevation banner.

## 6. Suggested site structure

1. **Hero** — the one-liner, a screenshot of the job detail, two actions: "Read the docs", "See the
   API".
2. **The problem** — Sling jobs are invisible until they are an incident; `/system/console/slingevent`
   shows state, not cause; the audit trail lives in log files.
3. **What you get** — three columns: *See* (real state, phases, logs), *Act* (policy-gated actions,
   dry run, idempotent submit), *Prove* (intent-first audit, elevation with expiry, edge protection).
4. **Feature detail** — one section per capability group, each with a screenshot and a one-sentence
   behavioural claim ("Stop reports the state it observed, never the state it hoped for").
5. **Safety by default** — read-only install, break-glass with an expiry and an audit record, the
   policy matrix as one table.
6. **Integrate** — endpoints (`/api/meta|list|detail|stats|audit|action|elevation|health`), CSV export,
   the requestId idempotency contract.
7. **Roadmap** — grouped, honest, no dates.
8. **Docs / footer** — links to `docs/api.md`, `docs/permissions.md`, `docs/operations.md`,
   `docs/architecture.md`, `docs/plans/`.

## 7. Technical constraints for the site

- Static output, no build step required to host; one page or a handful of pages, all self-contained.
- No tracking scripts, no external fonts, no cookie banner needed because nothing is collected.
- Ship the dark theme as a real alternative (`prefers-color-scheme` plus a toggle), not as a screenshot.
- Accessibility: real headings, focus states, 4.5:1 contrast on body text, `prefers-reduced-motion`
  honoured — the product claims this, the site must demonstrate it.
- Every screenshot must be the running console, never a mock-up.
