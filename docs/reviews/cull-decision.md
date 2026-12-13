# Cull review — consolidated decision document

**Status:** decision record, partly superseded. Phase 1 of the enterprise-hardening plan removed the
audit hash chain, its seals, legal holds and purge receipts outright, so the "keep/simplify" verdicts
for F7.2 and F7.3 below describe the state at review time, not the shipped state.

**Earlier status:** a decision record. The consolidated verdicts were advisory; the owner decisions in §8
superseded two of them and were then executed in the working tree (the removals, the relay extension
and the palette rework). Nothing was removed while the review itself was being written; the only
change at that time was that the five source reviews were consolidated here and deleted.

**Sources (consolidated, then deleted):** `cull-adoption.md`, `cull-coherence.md`,
`cull-duplication.md`, `cull-maintenance.md`, `cull-risk.md`. The three cross-cutting defects they
raised were verified by hand in [`verified-defects.md`](verified-defects.md), which is retained.

**Scope:** all 58 shipped feature rows, F1.1–F8.11. The plans carry 58 IDs (8 + 6 + 8 + 8 + 6 + 6 +
5 + 11); `README.md` says "57" because F2.6 was added after the idea cut. This document uses **58**
throughout and treats F3.8 as partially shipped.

**Method:** synthesis of five independent static reviews, each with a different lens — adoption
reality, product coherence, duplication/scale, maintenance cost, and security/operational risk. They
read the code, plans, config, docs and SPA; none ran a build. Where they disagree, the disagreement
is preserved and the final recommendation states its confidence.

---

## 1. The answer in one paragraph

The product's core is right: real Sling state, one action policy, observed stop outcomes, keyset
paging, the readiness doctor, diagnostics, the service-user split. **20 rows keep as built, 7 keep
with a named fix, 15 simplify, 5 are removed, 8 are engineering hygiene rather than features, 1 is
deferred, 1 is kept and reworked (F3.6), and 1 is kept and extended (F8.11).** The five removals are
**F8.10 federation, F8.9 extension SPI, F5.5 tenant profiles, F4.5 KPI deltas and F4.8
shared-element handoff.** The owner rejected the review recommendation for two rows: the command
palette (rework it to search the whole dataset) and the chat-ops relay (extend it to Slack, Teams and
email after every write). Those two decisions are recorded in §8 and supersede the review verdicts
in the table.

The largest savings are not the line counts; they are three recurring background jobs (the 60 s
metrics commit, the 60 s queue `findJobs` fan-out, the quarantine sweep) and the outbound credential
surfaces that remain: the notification webhooks and the audit HMAC sink.

---

## 2. Validity check on the source reviews

The five reviews were checked against the working tree before consolidation. They are substantially
accurate; three corrections matter:

1. **The console is mounted at `/apps`, not `/content`.** `ui.apps/.../vault/filter.xml` installs
   `/apps/aem-job-manager/content`, and `docs/architecture.md:10` confirms
   `/apps/aem-job-manager/content/dashboard.html`. Two source reviews (coherence and duplication)
   claimed the API is `*.model.json` under `/content`; that is wrong. The adoption review caught the
   discrepancy. Consequences: the dispatcher fragment and the edge-probe sample URL point at a path
   this package never installs, and `FederationServiceImpl.LIST_PATH` asks peers for the same
   nonexistent path. The federation defect is real; the dispatcher argument in the two reviews is
   overstated for this package (though still useful if a customer mounts the page under `/content`).
2. **The IMS org gate defect on `list`/`detail`/`scheduled` has been fixed since the reviews were
   written.** Both `JobApiExportModel` and `ScheduledModel` now call `ApiSupport.requireView(...)`,
   which runs `Identity.bind()`. Now the test should assert `403 IMS_ORG_DENIED` on both endpoints; the
   fix is in the working tree, not committed.
3. **The other two verified defects are closed.** `ScheduledJobs.cancel(...)` now refuses a
   non-operable topic (`ScheduledJobsTest.aPlatformTopicIsNeverUnscheduled`), and the federation
   peer-path defect disappeared with the removal of F8.10.

The reviews also differ by design, not error: the risk lens recommends keeping 45 rows because risk
alone rarely justifies removal; the duplication lens recommends cutting 8 because duplication and
scale do. This document treats those as inputs, not votes to average.

**What none of the reviews could verify:** no usage data, no second instance, no publish instance, no
build. "No consumer" means no reference in this repository (tests, docs, UI, shipped config), not
that no customer uses it.

---

## 3. All 58 rows

`A` = adoption, `C` = coherence, `D` = duplication, `M` = maintenance, `R` = risk. `Final` is this
document's recommendation; `K+F` = keep with a named fix. Every REMOVE/SIMPLIFY says what is lost.

| ID | Feature | A | C | D | M | R | Final | Why |
|---|---|---|---|---|---|---|---|---|
| F1.1 | Real Sling states | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | `ERROR` vs `GIVEN_UP` vs `DROPPED`; every triage decision rests on it. |
| F1.2 | Action-policy matrix | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | One gate for button, API and executor; the product's trust contract. |
| F1.3 | Verified stop outcomes | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | `STOP_REQUESTED` ≠ `STOPPED`; honesty baseline, no new surface. |
| F1.4 | Query-type targeting | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | A state filter that queries the wrong type invents an empty queue. |
| F1.5 | Plan → intent → apply | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | `dryRun` + `requestId` is what stops a double-clicked bulk stop. |
| F1.6 | Break-glass elevation | KEEP | KEEP | KEEP | KEEP | SIMPLIFY | **K+F** | Keep the window; make INTENT fail-closed and state that the grant is instance-wide. |
| F1.7 | Traffic-independent sampler | KEEP | KEEP | REMOVE | KEEP | KEEP | **SIMPLIFY** | Real cost (1,440 commits/day, ~10 k nodes); keep only if trends are wanted, make it opt-in and short-retention. |
| F1.8 | Dispatcher deny + anonymous probe | SIMPLIFY | KEEP | KEEP | KEEP | KEEP | **K+F** | Keep `no-store`/`nosniff`; fix the probe path and either target `/apps` or document a `/content` mount. |
| F2.1 | Requeue lineage + duplicate guard | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | Cheap local properties prevent the duplicate clone an operator creates. |
| F2.2 | Why-not-running explanation | KEEP | KEEP | SIMPLIFY | KEEP | KEEP | **KEEP** | Highest-value sentence in the product; the list badge can move to detail. |
| F2.3 | Keyset cursor | KEEP | KEEP | SIMPLIFY | KEEP | KEEP | **K+F** | Keep the server cursor; drop the client auto-sentinel and use an explicit Load more. |
| F2.4 | Failure clustering | KEEP | KEEP | SIMPLIFY | KEEP | KEEP | **SIMPLIFY** | Keep the fingerprint; group the loaded rows client-side, drop the server `group=` branch. |
| F2.5 | Quarantine + redrive | SIMPLIFY | KEEP | SIMPLIFY | KEEP | SIMPLIFY | **SIMPLIFY** | Keep evidence/redrive; stop capturing full properties by default and reduce the sweep cost. |
| F2.6 | Scheduled jobs + delayed retry | KEEP | DEFER | KEEP | KEEP | SIMPLIFY | **K+F** | Keep the retry; add the missing catalog/`allowOotbOperations` guard to `cancel`. |
| F3.1 | Deep-linkable routes | KEEP | KEEP | SIMPLIFY | KEEP | KEEP | **KEEP** | Paste-a-link shift handover; optionally merge the three filter serialisers. |
| F3.2 | Triage IA + saved views | KEEP | SIMPLIFY | SIMPLIFY | KEEP | KEEP | **SIMPLIFY** | Keep the three presets and landing behaviour; drop browser-local saved views (the URL is the view). |
| F3.3 | Cursor pagination in the UI | KEEP | KEEP | SIMPLIFY | KEEP | KEEP | **KEEP** | Keep the explicit "N of M · Load more"; drop multi-page merging with F2.3's fix. |
| F3.4 | Table keyboard model | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | A 500-row grid with 500 tab stops is not a table. |
| F3.5 | Honest selection | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | "10 applied of 20 selected" is the bulk-write trust requirement. |
| F3.6 | Command palette | KEEP | REMOVE | REMOVE | KEEP | KEEP | **KEEP+REWORK** | Owner decision: keep it, but search the whole dataset server-side (`scope=all&q=…`, debounced) instead of only loaded rows. |
| F3.7 | Live regions + focus repair | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | A table that repaints must announce; Back must land somewhere. |
| F3.8 | Reflow, density, column control | KEEP | SIMPLIFY | SIMPLIFY | SIMPLIFY | KEEP | **SIMPLIFY** | Keep container reflow and compact/comfortable; drop the column chooser and the three-density machinery. |
| F4.1 | Motion grammar + preference | KEEP | SIMPLIFY | KEEP | KEEP | KEEP | **KEEP** | Keep tokens and the reduced-motion gate; move the Full/Subtle/Off control to About. |
| F4.2 | Changed-since-poll row flash | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | The only motion that answers "what changed"; keep. |
| F4.3 | Progress interpolation | KEEP | SIMPLIFY | REMOVE | KEEP | KEEP | **SIMPLIFY** | Keep the labelled true percentage; drop the WAAPI interpolation and warning pulse. |
| F4.4 | Overlay enter/exit | KEEP | HYGIENE | REMOVE | KEEP | KEEP | **HYGIENE** | Two CSS rules; keep them, stop counting them as a feature. |
| F4.5 | KPI value deltas | KEEP | REMOVE | REMOVE | KEEP | KEEP | **REMOVE** | Documentation correction: the chip no longer exists in source. Remove the plan row and claims; no code change. |
| F4.6 | Bulk bar reveal | KEEP | HYGIENE | REMOVE | KEEP | KEEP | **HYGIENE** | One grid technique; keep the `inert` accessibility half, drop the feature row. |
| F4.7 | Log tail without scroll hijack | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | Behaviour, not decoration; it stops a stack trace being yanked away. |
| F4.8 | Row → detail shared-element handoff | KEEP | REMOVE | REMOVE | DEFER | KEEP | **REMOVE** | Documentation correction: the handoff no longer exists in source. Remove the plan row and claims; no code change. |
| F5.1 | BYO groups + readiness doctor | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | The first install fails on empty `viewerGroups`; the doctor turns a 403 into a config fix. |
| F5.2 | Topology probe | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | Stops the UI linking to consoles AEMaaCS removed; ~300 lines, no config. |
| F5.3 | Environment identity | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | The only way to tell two consoles apart in a CSV or SIEM row. |
| F5.4 | Publish tier + capability descriptor | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | Cloud Manager deploys the same package to both tiers; read-only publish is a safety property. |
| F5.5 | Tenant profiles via CA-Config | REMOVE | REMOVE | DEFER | SIMPLIFY | KEEP | **REMOVE** | "Filtering, not isolation" invites false assurance; `?tenant=` has no UI control; two BUs on one author is the precondition. |
| F5.6 | Ownership registry | SIMPLIFY | SIMPLIFY | SIMPLIFY | SIMPLIFY | KEEP | **SIMPLIFY** | Keep `site`/`owner` as annotations; drop the `/conf` tree, SLA/cost-centre fields and `scope=site:`. |
| F6.1 | Self-instrumentation | SIMPLIFY | SIMPLIFY | KEEP | KEEP | KEEP | **SIMPLIFY** | Keep request counters and the access log; reduce the 225-series Prometheus surface with no scraper. |
| F6.2 | Structured logs + correlation id | KEEP | KEEP | KEEP | KEEP | KEEP | **KEEP** | One id in log, header and audit row; done correctly. |
| F6.3 | Tagged health checks | KEEP | KEEP | SIMPLIFY | KEEP | KEEP | **K+F** | Keep the two-tag split; cache the report so one About load does not compute readiness three times. |
| F6.4 | Queue health board + wait SLO | SIMPLIFY | SIMPLIFY | SIMPLIFY | KEEP | SIMPLIFY | **SIMPLIFY** | Keep depth/oldest/stall; drop per-topic p50/p95 fan-out, burn shares and the unset 5-minute SLO. |
| F6.5 | Diagnostics endpoint | KEEP | SIMPLIFY | SIMPLIFY | SIMPLIFY | KEEP | **SIMPLIFY** | Keep the service-user/probe matrix and role derivation; merge the duplicate health/queue/settings blocks into `health`. |
| F6.6 | Pluggable sinks / SIEM feed | REMOVE | SIMPLIFY | SIMPLIFY | SIMPLIFY | SIMPLIFY | **SIMPLIFY** | Keep JCR (the fail-closed gate) and the NDJSON logger; drop or harden the HMAC webhook sink. |
| F7.1 | Read/write/audit service-user split | KEEP | KEEP | KEEP | KEEP | SIMPLIFY | **K+F** | Remove the legacy `aem-job-manager-service` write ACEs and narrow `/home/users`; the split itself is right. |
| F7.2 | Tamper-evident audit chain | SIMPLIFY | KEEP | KEEP | KEEP | SIMPLIFY | **K+F** | Keep the chain + verify; drop the HMAC seal, or refuse to seal with the dev-derived key. |
| F7.3 | Legal hold, receipts, redaction | REMOVE | KEEP | KEEP | SIMPLIFY | SIMPLIFY | **SIMPLIFY** | Keep purge, retention, redaction and the receipt; decide whether hold is a UI feature or API-only, and audit release/expiry. |
| F7.4 | Permission explainer + attestation | REMOVE | SIMPLIFY | SIMPLIFY | SIMPLIFY | SIMPLIFY | **SIMPLIFY** | Keep `explain` (it runs the real gate); drop the attestation export, or fix its CSV escaping and signing claim. |
| F7.5 | IMS binding + impersonation | REMOVE | SIMPLIFY | SIMPLIFY | DEFER | SIMPLIFY | **SIMPLIFY** | Keep impersonation transparency; drop the IMS org allowlist or require an edge that strips client headers. |
| F8.1 | Coverage ratchet | KEEP | HYGIENE | KEEP | KEEP | KEEP | **HYGIENE** | Build gate; fix the floor (46% floor vs 93% measured) instead of calling it a feature. |
| F8.2 | Servlet harness + ArchUnit | KEEP | HYGIENE | KEEP | KEEP | KEEP | **HYGIENE** | Test infrastructure; keep. |
| F8.3 | DTO ↔ TS contract | KEEP | HYGIENE | KEEP | KEEP | KEEP | **HYGIENE** | Build-time schema check; keep. |
| F8.4 | Playwright E2E | KEEP | HYGIENE | KEEP | KEEP | KEEP | **HYGIENE** | The only proof the clientlib renders; keep. |
| F8.5 | axe + visual regression | SIMPLIFY | HYGIENE | SIMPLIFY | KEEP | KEEP | **SIMPLIFY** | Keep axe; drop browser-pinned screenshot baselines. |
| F8.6 | Load and soak profile | DEFER | HYGIENE | KEEP | DEFER | KEEP | **DEFER** | Keep the script; stop calling it a gate until it runs against a seeded instance (recorded baseline: 9 jobs). |
| F8.7 | Determinism + flake quarantine | KEEP | HYGIENE | KEEP | KEEP | KEEP | **HYGIENE** | Clock/timezone/timeout hygiene; keep. |
| F8.8 | Release gate + rollback drill | KEEP | HYGIENE | KEEP | KEEP | KEEP | **HYGIENE** | Process, not runtime; keep. |
| F8.9 | Extension SPI | REMOVE | REMOVE | DEFER | SIMPLIFY | SIMPLIFY | **REMOVE** | 584–959 lines for hooks the SPA cannot render (`meta.extensions` has no `types.ts` field; `columns.ts` is closed); no provider is registered. |
| F8.10 | Federation (read-only peers) | REMOVE | REMOVE | REMOVE | REMOVE | SIMPLIFY | **REMOVE** | No SPA caller, no default-on config, cross-instance credential, SSRF-shaped egress, and the peer path is wrong. |
| F8.11 | Chat-ops relay | REMOVE | REMOVE | DEFER | DEFER | REMOVE | **KEEP+EXTEND** | Owner decision: keep and extend to Slack, Teams and email after every write. Delivery moves off the write thread, endpoints must be HTTPS, and a bounded queue replaces the 3 s stall. |

**Counts:** 20 KEEP · 7 KEEP+FIX · 15 SIMPLIFY · 5 REMOVE · 8 HYGIENE · 1 DEFER · 1 KEEP+REWORK · 1 KEEP+EXTEND = **58**.

---

## 4. The five removals and two owner reworks

Ranked by confidence. Each removal names what goes and what is actually lost; the two reworks record the owner's decision instead of a removal.

### 4.1 F8.10 — Federation (highest confidence)

**Evidence.** `federation/FederationServiceImpl.java` (455), `api/FederationModel.java` (146),
`api/FederationService.java` (54), one endpoint, six config keys, ~1,550 lines of code + tests.
`grep -ri federation ui.frontend/src` returns nothing; `types.ts` has no `federation` field. The peer
URL is hardcoded to `/content/aem-job-manager/.../list.model.json` while the package installs under
`/apps`; the tests mock the same wrong URL. It is also an SSRF-shaped surface: config-supplied URL,
`http://` allowed, Basic credential attached, private ranges not blocked.

**What goes.** The three classes, the endpoint and resource node, six keys, `meta.federation` (keep an
empty object if the additive-JSON rule is enforced), three test classes, the operations/API doc
sections, and the federation rows in readiness/release docs.

**What is lost.** One page showing dev + stage + prod together. The replacement is two browser tabs;
the peer rows were only ever deep links. **Cost:** low; no UI to change.
**If kept:** fix `LIST_PATH` first and add host/private-range/HTTPS checks — more work than removal.

### 4.2 F8.11 — Chat-ops relay (kept and extended, owner decision)

**Evidence.** `relay/ChatOpsRelayImpl.java` (292) + `api/ChatOpsRelay.java` (56), called only from
`JobActionServlet` after an applied batch; six keys; no UI. It posts actor, role, reason and up to ten
job rows; HMAC covers the body only (no timestamp/nonce), redaction is a keyword regex that misses
key/JWT/PEM shapes, the cap is per-JVM, and the POST runs synchronously on the write thread with a 3 s
timeout.

**Owner decision.** Keep it and make it the console's one notification path: Slack incoming webhooks
(`{"text": ...}`), Microsoft Teams Workflows adaptive cards, and email through the Day CQ Mail
Service. It fires after **every** successful write, not only an action batch, so schedule cancels,
redrives, holds, elevation changes, purges and seals are announced too. The defects the reviews found
are fixed rather than carried: delivery runs on one daemon thread behind a bounded queue (the write
thread only builds a redacted payload), webhook URLs must be HTTPS, and the per-interval cap refuses
with an audit row instead of blocking. The old HMAC signing is dropped because Slack and Teams do not
verify it and the URL itself is the secret.

**What goes.** The synchronous path, the HMAC signing secret, the single-webhook assumption and the
"applied batch only" wiring. **What is gained.** One governed outbound channel for operators who do
not watch the console; no inbound endpoint and no chat command is added.

### 4.3 F8.9 — Extension SPI

**Evidence.** `ExtensionRegistry` (376), `spi/` (6 files, 208), four guard/backing-action call sites,
`meta.extensions`, and seven exported packages; maintenance counts 584 LOC/15 tests for the feature,
the adoption lens counts ~959 with its tests. The two headline hooks cannot render: `types.ts` has
no `extensions` field and `columns.ts` is a closed union of 11 column ids. `JobMapper` never merges
provider actions into `allowedActions`; the list DTO never merges columns. A provider can only narrow
a policy decision — the platform promise is not delivered. No provider is registered.

**What goes.** Registry, SPI package and export, `meta.extensions`, guard call sites, two test classes,
`docs/extending.md`, and the "core decision is the ceiling" narrative. **What is lost.** Customer
columns/actions without forking; the honest replacement is "fork, or ask us". **Cost:** low; no UI.

### 4.4 F5.5 — Tenant profiles

**Evidence.** `TenantRegistry` (214), `ConfigurationResolver` (65), per-request resolution in four
read paths, a `/conf/aem-job-manager/tenants` repoinit path and ACLs, `meta.tenants`/`?tenant=`, and a
readiness row. The docs themselves say "tenancy is filtering, not isolation"; `?tenant=` has no UI
control. It needs two business units sharing one author and a repository admin to grant `/conf` ACEs
that the package does not ship.

**What goes.** Both services, four call sites, the `/conf` path and ACL rows, `meta.tenants`, tenant
CSV columns, three test classes, and the tenant doc sections. `?tenant=` is ignored or returns 400;
`meta.tenants` stays an empty array under the additive rule. **What is lost.** One author serving two
brand filters side by side — which two instances or `topicPrefixes` already do. **Cost:** low.

### 4.5 F3.6 — Command palette (kept and reworked, owner decision)

**Evidence.** `CommandPalette.tsx` (174), `lib/palette.ts` (141), the ⌘K wiring and CSS, 28 tests
(~355 LOC). It ranked only jobs already loaded, while `/` focuses the search box and searches the
whole window server-side; it was a second, weaker search in that respect. The static commands all
have visible controls, and the keyboard-first case is real.

**Owner decision.** Keep the palette and remove its one structural weakness: every non-empty query is
answered by `list.model.json` with `scope=all&q=…&limit=8`, debounced by 200 ms and with stale
requests aborted. The loaded rows are merged in and deduped by id, so the first keystrokes still feel
instant and an older server without server-side `q` still produces results. The local command ranker,
the listbox keyboard model and Enter-to-open are unchanged. **What is gained.** ⌘K now finds a job in
any scope, not only the page on screen.

### 4.6 F4.5 — KPI value deltas (documentation correction)

**Evidence.** The reviews describe a `+3 since last poll` chip on each KPI card. It is not in the
working tree: `KpiStrip` has no delta computation or chip. The `F4.5` label in the motion plan now
refers to progress truthfulness, and the code comment at that budget refers to the 240 ms motion
rule. **What goes.** Nothing in code; the plan row and the README/CHANGELOG claims. **What is lost.**
Nothing. **Cost:** documentation only.

### 4.7 F4.8 — Row → detail shared-element handoff (documentation correction)

**Evidence.** The reviews describe a `view-transition-name` handoff between the virtualized table and
the detail page. It is not in the working tree: the table and detail view share no view-transition
name and the row→detail path is a plain route change. **What goes.** Nothing in code; the plan row
and the docs that still list the handoff. **What is lost.** Nothing. The 240 ms motion budget and the
overlay enter/exit rules remain. **Cost:** documentation only.

---

## 5. The simplifications that matter

Grouped by reason. These keep the operator value and cut the scaffolding; they are the second wave,
not the first.

### 5.1 Security and audit (fix or shrink, do not delete the core)

- **F7.1 service users — K+F.** Delete the legacy `aem-job-manager-service` ACEs on audit/holds/
  receipts (a standing bypass of append-only) and narrow the read user's `/home/users` grant.
- **F7.2 audit chain — K+F.** Keep `prevHash`/`recordHash`, day-bucket heads, `UNCHAINED` and the chain verification endpoint;
  drop the HMAC seal, or at minimum refuse to seal when the key is dev-derived.
- **F7.3 legal hold — SIMPLIFY.** Keep purge, retention, receipts and redaction. Decide explicitly:
  a console feature (give it UI, a release reason and an expiry row) or an API for compliance tooling
  (say so and stop counting it as a feature). Today it is neither.
- **F7.4 explain + attestation — SIMPLIFY.** Keep `explain` (it runs the real gate); drop the
  attestation export, which is an unsigned principal/email/last-activity file whose CSV lacks the
  formula guard the other exports have.
- **F7.5 IMS — SIMPLIFY.** Keep `actor`/`authenticatedAs`/`effectiveUser` and the impersonation
  banner; drop `allowedImsOrg`/`allowedEmailDomains` or enforce that the edge strips client-supplied
  `x-ims-*`. The gate is now on the data path (fixed), but the header trust remains unsound.
- **F6.6 sinks — SIMPLIFY.** Keep JCR (the fail-closed gate) and the NDJSON logger. Drop the webhook
  sink, or add HTTPS-only and a timestamp to the signed material. The webhook has no consumer in this
  repository.

### 5.2 Observability and background cost

- **F1.7 sampler — SIMPLIFY.** 1,440 commits/day, ~10,080 retained nodes, a daily 1,440-delete
  transaction, for three charts inside a collapsed `<details>`. Keep it only if trends are a product
  requirement; make it opt-in, shorten retention, or move the read-time chart to an existing APM.
- **F6.4 queue board — SIMPLIFY.** Up to 16 topics × 2 query types = 32 `findJobs(limit 50)` per queue
  per minute, forever (worst case 51,200 reads/min). Keep depth, suspended, oldest wait, stall; drop
  per-topic p50/p95, burn shares, drain ETA and the unset `queueWaitSloMs`; cache read-time for 15–30 s.
- **F6.5 diagnostics — SIMPLIFY.** A 662-line model that re-emits meta + health + readiness + queue;
  one About visit computes readiness three times. Keep the service-user/probe matrix and role
  derivation; fold the rest into `health?expand=diagnostics`.
- **F6.3 health checks — K+F.** Keep the two-tag split; cache `ConsoleHealthService.report()` for
  ~10 s and stop `HealthModel` computing readiness separately.
- **F6.1 self-instrumentation — SIMPLIFY.** Keep the request counters and access log; drop or reduce
  the 225-series Prometheus model if no scraper is wired to `/apps/.../metrics.prom`.

### 5.3 Adoption and configuration

- **F1.8 probe/dispatcher — K+F.** Keep `no-store`/`nosniff`. The dispatcher fragment and probe URL
  must target the real mount (`/apps`) or be documented as an optional `/content` deployment; as
  shipped the probe 404s to a permanent `WARN`.
- **F5.6 ownership — SIMPLIFY.** Keep `site`/`owner` as annotations (ideally on `topicMappings`) and
  the CSV columns; drop the `/conf` tree, `scope=site:`, SLA/cost-centre fields and conflict rows.
  Today the annotation never renders in the table.

### 5.4 UI surface

- **F3.2 saved views — SIMPLIFY.** Keep the three built-in presets (`needs-triage`, `running-now`,
  `todays-failures`); drop named saved views and the 12-entry browser-local store. The URL is the view.
- **F3.8 density/columns — SIMPLIFY.** Keep container reflow and compact/comfortable; drop the column
  chooser and the three-density virtualizer re-measure.
- **F4.3 progress — SIMPLIFY.** Keep a labelled true percentage; drop WAAPI interpolation and the
  warning-colour pulse.
- **F2.2/F2.3/F3.3 list mechanics — KEEP, with optional trims.** The final verdict keeps them: the
  detail-view `queueState` block, the server keyset cursor and the explicit "Load more" are the
  product. If payload or bug surface needs cutting, move the list `queueState` badge to detail and
  drop the auto-sentinel, multi-page merge and "N new" pill — that is a trim, not a removal.
- **F2.4 clustering — SIMPLIFY.** Group the already-loaded rows client-side; drop the server
  `group=fingerprint` parameter and second pagination branch.
- **F2.5 quarantine — SIMPLIFY.** Keep the failure snapshot/evidence and redrive; default to
  metadata-only (no full property payload) and reduce the 300-reads/min sweep.

### 5.5 Engineering hygiene

Keep the **F8.1–F8.8** engineering set; describe it as build/test/release engineering, not product.
F8.5 keeps axe and drops the browser-pinned screenshot baselines; F8.6 stays an on-demand load script,
not a release gate. Fix the coverage floor (46% floor vs 93.9% measured is a gate that cannot fail) and
move freed test budget to the frontend (33% lines). Keep **F4.4/F4.6** as CSS rules; keep
**F4.1/F4.2** as the accessibility and information-bearing motion.

---

## 6. Defects to fix regardless of the cull

These are independent of any removal decision. Numbered as in `verified-defects.md`.

1. **IMS org gate on the busiest reads** — **fixed in the working tree** (`list`, `detail`, `scheduled`
   now call `ApiSupport.requireView`). Add the regression test: with `allowedImsOrg` set and a
   mismatched header, expect `403 IMS_ORG_DENIED`, not a 200 or a filtered list.
2. **Scheduled cancel ignores topic scope** — **fixed in the working tree.** `ScheduledJobs.cancel`
   now refuses a non-operable topic when `allowOotbOperations=false`, and
   `ScheduledJobsTest.aPlatformTopicIsNeverUnscheduled` covers it.
3. **Federation peer path** — **resolved by removal.** F8.10 is gone, so the wrong `/content` path is
   no longer a shipping surface.

Additional fixes worth taking in the same release, from the risk review:

- Fail-closed `INTENT` on elevation grant, schedule cancel, quarantine redrive and elevation revoke.
- `https`-only + timestamp on the audit webhook sink (if it survives); the notification relay now
  requires HTTPS webhook URLs and no longer carries a signing secret.
- Remove the legacy service-user ACEs; narrow `/home/users`.
- Reuse the shared CSV escaper in the attestation export (if it survives).
- Refuse to seal with a dev-derived key, or delete the seal.
- Default quarantine capture to metadata-only; shorten its retention.
- Fix the README claim that the package "creates the three role groups" — it creates none.

---

## 7. Executed sequencing

The owner accepted the five-removal cut and the two reworks. This is the order the working tree
followed, chosen so the build stays green and each removal is self-contained.

1. **Fix the defects that survive** (§6.1, §6.2). Done first so a removal cannot be blamed for a
   pre-existing gate.
2. **Remove F8.10 federation** — the three classes, endpoint resource, six keys, `meta.federation`,
   three tests, and the operations/API/release docs. Its peer-path defect disappears with it.
3. **Remove F8.9 extension SPI** — the `spi` package, `ExtensionRegistry`, the OSGi export, the
   optional guard/backing-action call sites, `meta.extensions`, two tests and `docs/extending.md`.
4. **Remove F5.5 tenant profiles** — `TenantRegistry`, `ConfigurationResolver`, the `tenant` query
   component, `meta.tenants`/`?tenant=`, the CSV column, the readiness row, the `/conf` path, the
   DTO fields and the docs. Keep `/conf/aem-job-manager/ownership` for F5.6.
5. **Rework F8.11 notifications** — Slack, Teams Workflows and email; async bounded queue; HTTPS-only
   webhooks; redaction; per-interval cap; per-transport audit rows; wire every write servlet, not just
   `JobActionServlet`.
6. **Rework F3.6 palette** — debounced `scope=all&q=…` search, stale-request aborts, merge and dedupe
   with the loaded rows.
7. **Correct F4.5/F4.8 in the docs** — no code exists to remove; update the motion plan and the
   README/CHANGELOG claims.
8. **Simplify the security/audit block** (F7.1, F7.2, F7.3, F7.4, F7.5, F6.6).
9. **Simplify the background block** (F1.7 + F6.4 together — they share the tick; then F6.5, F6.3,
   F6.1). Move the queue board to read-time before deleting the sampler, or the board reports stale
   forever.
10. **Simplify the UI/list block** (F3.2, F3.8, F4.3, F2.4, F2.5); the F2.2/F2.3/F3.3 trims are
    optional, not part of the committed recommendation.
11. **Update the contract and docs with every step**: `contract/dto-contract.json`, `types.ts`,
    `README.md`, `CHANGELOG.md`, `docs/api.md`, `docs/operations.md`, `docs/permissions.md`,
    `docs/release-readiness.md`. The DTO contract (F8.3) fails the build if a DTO field is removed
    without a matching change.

## 8. Owner decisions

Recorded after the consolidated review. They supersede the corresponding verdicts above.

| Question | Decision |
| --- | --- |
| Federation (F8.10) | **Remove.** Only one instance will run; peer aggregation has no consumer. |
| Extension SPI (F8.9) | **Remove.** Forking is the honest extension path; the UI cannot render provider columns or actions. |
| Tenant profiles (F5.5) | **Remove.** Existing topic sets and `scope` cover the filtering need; tenancy was never isolation. Keep the ownership registry (F5.6). |
| Chat-ops relay (F8.11) | **Keep and extend.** Slack, Teams Workflows and email; async; every write, not just action batches. |
| Command palette (F3.6) | **Keep and rework.** Search the whole job set server-side. |
| KPI deltas (F4.5), row→detail handoff (F4.8) | **Remove from the plan and docs.** Neither exists in the working tree; no code change. |
| Trends (F1.7/F6.4) | **Keep the sampler.** AEMaaCS has no APM; the owner wants the 24-hour trends. |

Still open, because they need a deployment decision rather than a code decision:

- **Legal hold:** UI feature or API-only compliance tooling? The code currently is neither.
- **Publish tier:** keep it as a packaging safety property, or shrink the console's publish surface?
- **Impersonation:** keep the transparency rows, or require an edge that strips the header?

## 9. Limits

- The review itself ran no build, `mvn`, `npm` or instance: its LOC/test/config counts were static.
  The executed cull was then built with `mvn clean verify` and the frontend typecheck, tests and
  coverage gate; the counts in the changelog are from that run.
- No usage data: "no consumer" means no reference in this repository, not "no customer".
- No second instance: the federation path mismatch was conclusive about the URL the code requested,
  not about a customer who patched it. Federation is now removed.
- No publish instance: the publish tier is kept as a safety property, not a proven workflow.
- The reviews were written at different moments on 2026-12-12; the IMS fix landed after them. The
  consolidated verdicts are current as of this document, not as of each source review.
