# AEM Job Manager — roadmap of ideas

**Status:** idea catalogue, nothing here is implemented.
**Scope:** how to take this console from "works for one team" to "a product any enterprise can adopt", including the motion layer.
**Provenance:** ten parallel reviews (job domain, genericity, security, observability, UX, motion, integrations, testing, business value, adjacent products) — 80 raw ideas, deduplicated and merged into the 61 below. See [Appendix](#appendix--provenance-and-merges).

**Legends**

| Symbol | Meaning |
|---|---|
| **S** | ≤ 3 days | **M** | 3–8 days | **L** | 8+ days |
| **Impact 5** | changes adoption or prevents outages | **3** | polish / quality-of-life | **1** | nice to have |

---

## 0. What "generic across all enterprises" has to mean

Copying this bundle into another customer's repository and changing constants does not make it generic. These eight properties do, and every idea below is judged against them.

1. **No customer names in shipped code.** `com/mandg/`, `com/prudential/`, `com/rohithaem/` and similar defaults move to content or config. An empty default (`topicPrefixes: []` = nothing custom) is the correct factory state.
2. **Configuration is content, not a fork.** Tenant profiles, topic ownership, SLA, groups and policy live under `/conf/...` (mutable, config-pipeline deployable), not in Java constants or the `all` package.
3. **Bring your own IAM.** Groups are configurable (`viewerGroups`, `operatorGroups`, `adminGroups`), not assumed to be created by our repoinit.
4. **Bring your own endpoints.** Webhooks, tickets, chat, SIEM and model endpoints are configured per environment with secrets referenced through Cloud Manager `$[secret:...]`, never committed.
5. **Topology-agnostic.** Author, publish, AMS, SDK and multi-region must all be detectable at runtime, and the UI must stop advertising capabilities the platform removed.
6. **Tier-safe.** Anything that writes is refused where writing makes no sense (publish), and read-only mode is the factory default.
7. **Every surface is labelled with its own identity and trust domain.** Instance id + tier + region in API responses, audit rows, CSV headers and log envelopes, so two deployments can never be confused.
8. **Degrades, never blocks.** A missing peer, absent model endpoint, unavailable SIEM, or unlicensed AEM Mocks must produce a labelled partial result, not a failed page.

---

## A. Job control correctness (the domain floor)

### 1. Preserve the real Sling state
- **Problem:** `ERROR`, `GIVEN_UP` and `DROPPED` are all flattened into `FAILED`, and a null state is reported as `FAILED`, so a consumer exception is indistinguishable from an exhausted retry budget or a job dropped for lack of a consumer.
- **What:** Add `slingState` (raw `Job.JobState`) next to the normalised state in the DTO; keep `FAILED` as the *filter* bucket for compatibility but break out `GIVEN_UP`/`DROPPED` as secondary KPIs and filters. Explain each in the detail view (`ERROR` = consumer threw → `getResultMessage()`; `GIVEN_UP` = `retryCount == numberOfRetries`; `DROPPED` = no consumer / queue drop policy).
- **Generic:** `Job.JobState` is pure Sling API — identical on AEMaaCS, AMS and SDK.
- **Effort S · Impact 4.** Nulls must not become "terminal", or the UI offers Remove on a live job.

### 2. One action-policy matrix, shared by DTO, executor and UI
- **Problem:** The four action booleans come from state alone, so STOP is rendered for jobs that the executor will refuse (`allowOotbOperations`, per-topic policy, read-only mode). The real rules exist only inside `JobControlServiceImpl`.
- **What:** `JobActionPolicy.allowed(job, capabilities) → EnumSet<Action>` plus a `blockedReason`; consume it in `JobMapper.toDto()`, in `executeOne()` before the INTENT record, and expose `allowedActions[]` in the DTO. Keep the legacy booleans derived from it for one release.
- **Generic:** policy reads only `Job.JobState` and topic identity — adopters change behaviour through config, never a fork.
- **Effort M · Impact 5.** Belongs in `ui.config` OSGi config; Web-Console edits drift and are not promoted.

### 3. Stop must report an observed transition
- **Problem:** `stop()` treats "job not found" as verified success and accepts only `STOPPED` as acknowledgement, though Sling documents that a stopped consumer may finish, fail or retry.
- **What:** Return `STOPPED` / `CANCELLED_OTHER` / `STOP_REQUESTED` (still active after ~500 ms, HTTP 202) / `VANISHED`, and put `previousState` + `observedState` in the audit outcome.
- **Generic:** this is Sling's documented stop contract, independent of product or tier.
- **Effort S · Impact 4.** Never use `removeJobById` as a stop fallback — it un-persists a job that keeps processing.

### 4. Requeue is a re-run: record lineage, refuse silent duplicates
- **Problem:** A requeued clone has no link to its source, a second click creates a second clone, and requeueing a `SUCCEEDED` job re-executes side effects under a label that reads like a retry.
- **What:** Write `ajm:requeuedFrom` / `ajm:requeuedBy` / `ajm:requeuedAt` onto the created job; before creating, `findJobs(QueryType.ALL, topic, 1, template)` on that property and answer `ALREADY_REQUEUED`. Split re-execution of a succeeded job into a separate `RERUN` capability, off by default.
- **Generic:** correlation property in your own namespace, public `createJob`/`findJobs` API only.
- **Effort M · Impact 4.** `/var/eventing` is indexed on topic only; keep the search limit at 1 and document the cost.

### 5. Plan → intent → apply (dry run, idempotent submit, per-item results)
- **Problem:** INTENT is written before preconditions are checked, so refused bulk items still leave "accepted for execution" records; a client retry after a timeout re-runs the whole batch; a 25-job bulk with one toast hides the six refusals.
- **What:** `plan()` (re-resolve every id, evaluate policy, produce reason codes `STATE_CHANGED | OOTB_PROTECTED | ALREADY_RETRIED | READ_ONLY | NOT_FOUND`) → `intent()` → `apply()`. Accept `dryRun` and a client `requestId`, persist the result under `/var/aem-job-manager/requests/<requestId>` for replay, and answer mixed batches with **207** plus per-item outcomes. UI renders the dry-run as a checklist with the exact count before the confirm dialog.
- **Generic:** plan/apply derives from `JobManager` state and an idempotency record — an ordinary application concern.
- **Effort M · Impact 5.** Ids go stale the instant the list renders; re-resolve, never trust the cached row. Key the record by tier/instance — author and publish are different repositories.

### 6. Ask Sling for the states the user actually filtered on
- **Problem:** Every query scans `ALL` + `HISTORY` per topic and cuts each at `perQuery` *before* state/time/text filtering, so `state=FAILED` can show nothing while failures sit just past the window.
- **What:** Map normalised states to the narrowest `QueryType` set (`ACTIVE`/`QUEUED` for live; `SUCCEEDED`, `STOPPED`, `CANCELLED`→filter to `ERROR`/`GIVEN_UP`/`DROPPED` for terminal) and skip excluded query types. Keep `ALL`+`HISTORY` only for the unfiltered default, and make the truncation warning name the topic and query type it lost.
- **Generic:** `QueryType` is Sling API with a bucket per finished state.
- **Effort S · Impact 5.** Cap total per-topic queries and return `partial` instead of blowing the request budget.

### 7. Explain why a queued job is not running
- **Problem:** A `QUEUED` job looks identical whether its queue is suspended, its topic has no registered consumer after a deploy, or it is pinned to an instance that no longer exists — so operators retry work that cannot run.
- **What:** Expose `queueSuspended` (`Queue.isSuspended()`), queue statistics, the topic→queue mapping from `getConfiguration().getTopics()`, a `handlerTopics()` set of discovered consumers (not filtered by topic prefixes), and `createdInstance`/`targetInstance`. Show it as a list badge and in the detail header; let policy block REQUEUE into a suspended queue unless forced.
- **Generic:** queues and consumer registration are Sling concepts present on every deployment.
- **Effort M · Impact 4.** `isSuspended()` is also true while an ordered queue sleeps between retries — label it "not processing now", not "broken".

### 8. Keyset cursor instead of an array offset
- **Problem:** `cursor` is an integer index into a list rebuilt per request; with auto-refresh, jobs move from live to history between pages (different sort keys), so page 2 skips or repeats rows.
- **What:** Return an opaque cursor encoding the last row's sort key (`created`+id or `finishedDate`+id) and an `asOf` timestamp; seek in the fresh scan; return `cursorExpired` when filters/sort changed instead of a silently shifted page. Report `windowSize` separately from `available`.
- **Generic:** keyset pagination needs only `getCreated()`, `getFinishedDate()`, `getId()`.
- **Effort M · Impact 3.** `findJobs` has no offset support, so the seek stays in memory over a bounded scan.

### 9. Failure clustering: one incident, not 300 rows
- **Problem:** A bad deploy produces hundreds of identical `FAILED` rows, each ranked as an independent problem.
- **What:** Fingerprint at query time — `topic` + exception class + normalised `resultMessage` (ids/timestamps/paths stripped) + queue — and render one collapsible issue row (count, first/last seen, sample job). Expanding reveals members; selecting the group opens the bulk flow with a dry-run count.
- **Generic:** operators triage causes, not events — true of every queue system past one producer.
- **Effort M · Impact 5.** History is trimmed, so label groups "N of M retained"; normalisation needs per-topic overrides or it over-groups.

### 10. Quarantine and redrive
- **Problem:** Failure evidence dies with history retention, so an hour later nobody can answer "what was the payload when it failed".
- **What:** On terminal `FAILED`, snapshot a hard-capped record into `/var/aem-job-manager/quarantine/<fingerprint>/<jobId>` (allowlisted properties ≤32 KB, stack ≤16 KB, log tail, handler bundle version), TTL 14 days with oldest-first eviction and a size ceiling. An admin-only **Parked** tab browses by fingerprint, diffs the payload against the last successful sibling, and **redrives** — creating a new job from stored properties under console audit.
- **Generic:** the difference between a queue you can operate and one you can only watch is replayable retention.
- **Effort L · Impact 5.** Job properties contain tokens and emails: quarantine needs its own ACL, a redaction allowlist, and an audit event on *read*. Redrive obeys read-only mode, `canRetry` and OOTB protection.

---

## B. Enterprise-generic architecture

### 11. Tenant and site profiles via CA-Config
- **Problem:** One global OSGi PID holds topic namespaces, vendor mapping, limits and groups, so every adopter forks config and one instance cannot serve two brands.
- **What:** `TenantRegistry` over Sling CA-Config: `/conf/aem-job-manager/tenants/<id>/sling:configs/<JobManagerConfig>` with `topics`, `groups`, `sla` children, resolved per request with `ConfigurationResolver`; the existing PID becomes the `/conf/global` fallback. Tag each job with a tenant by longest-prefix topic match, and accept `?tenant=` only when the caller can read that tenant root.
- **Generic:** onboarding a brand becomes content authoring, not a release.
- **Effort M · Impact 5.** Honest limitation: jobs live in one JCR queue, so topic-derived tenancy is *filtering*, not isolation — different customers still need different instances.

### 12. Publish-tier profile and a capability descriptor
- **Problem:** All config, repoinit and ACLs ship under `config.author`, so the console cannot run on publish — where most stuck Assets/Workflow/Replication consumer jobs actually live.
- **What:** Add a `config.publish` tree (`readOnlyMode=true`, all write capabilities false, no admin group, longer sampling interval), move shared repoinit into `config`, and emit `TierCapabilities{tier, writesEnabled, ootbOperations, exportCeiling}` from `meta.model.json` so the SPA renders affordances from the descriptor, not role alone. Carve the clientlib path out of the blanket `/apps` deny so `/etc.clientlibs` still proxies.
- **Generic:** one artifact, two profiles, no separate build.
- **Effort M · Impact 4.** No OSGi console and no CRX/DE on publish: every setting must ride in packages or the config pipeline.

### 13. Topology probe: AEMaaCS vs AMS vs SDK
- **Problem:** The bundle assumes Cloud-Manager immutability while AMS and SDK authors expect Package Manager and CRX/DE; the UI currently implies capabilities that may not exist.
- **What:** `DeploymentProfileService` computed at `@Activate` from run modes, presence of `/libs/settings/cloudconfigs`, whether Package Manager is present *and* install is permitted, and the `Sling-InstallerType` of the installed `all` package. `meta` returns `{topology, mutableApps, selfServiceConfig, links}` and the SPA shows/suppresses "open OSGi console", "open CRX/DE", "install profile".
- **Generic:** the same jar behaves correctly everywhere and stops telling operators to use tooling their platform removed.
- **Effort S · Impact 3.** Probes must be strictly read-only; report `unknown` rather than guessing when signals conflict.

### 14. Environment identity from configuration
- **Problem:** Region, tier and environment identity are implicit build artifacts, so two deployments of the same jar are indistinguishable in the UI, CSV exports, audit rows and a shared SIEM.
- **What:** `environmentId`, `regionId`, `environmentLabel` on the config, populated per environment via Cloud Manager placeholders (`"$[env:AJM_REGION]"`), emitted in `meta`, audit records and CSV headers, with a startup `WARN` and a visible banner when a placeholder is unresolved.
- **Generic:** one code pipeline promotes dev→stage→prod while identity stays per-environment data.
- **Effort S · Impact 3.** `$[env:...]` substitution only exists in Cloud Manager — AMS/SDK need a literal fallback plus that warning.

### 15. Ownership registry for multi-site chargeback and SLAs
- **Problem:** Several brands share one job queue, so an operator cannot tell whose failed job it is and per-site owners/SLAs cannot be expressed.
- **What:** `/conf/aem-job-manager/ownership/<site>` nodes with `topicPatterns[]`, `owner`, `supportContact`, `businessUnit`, `costCenter`, `slaMinutes`, matched with explicit precedence (longest prefix, then most specific wildcard), conflicts logged at startup and shown in the readiness panel. Surface `site`, `owner`, `slaBreached` as columns, KPI segments, CSV columns and a `scope=site:<id>` filter.
- **Generic:** every enterprise already has a namespace convention; mapping it to ownership is data, and it also covers OOTB topics ("Platform").
- **Effort M · Impact 4.** Ownership must come from the topic; payload-property overlays are best-effort.

### 16. Bring-your-own groups plus a readiness doctor
- **Problem:** Repoinit hardcodes our three group names, so adopters mirrored from an IdP get a bare 403 and no explanation.
- **What:** `managedGroups` (default `false` for new installs) — when off, repoinit creates nothing and the mapping PIDs name existing groups (`group.aem.ops.jobs-admin`). Add a readiness check (an `org.apache.sling.hc.api` HealthCheck plus a JSON section in About) verifying: each configured group resolves, the service-user mapping resolves, `/var/.../audit` is writable, every topic prefix matches a known topic, no topic matches two owners, author and publish versions agree.
- **Generic:** keeps adopter IAM naming; onboarding failures become a readable checklist instead of a support ticket — the single biggest adoption blocker.
- **Effort M · Impact 4.** Repoinit is additive: removing a group from the script does not remove it from content, so renames need an explicit cleanup stanza.

### 17. Read-only federation across tiers and regions
- **Problem:** With tier/region-split deployments, diagnosing "the publish job never ran" means logging into each environment; this console only knows itself.
- **What:** Optional `federation.peers[]` (id, label, tier, region, baseUrl, `credentialRef`) and a resource-type endpoint that fans out bounded, cached list/stats calls with a per-peer timeout and circuit breaker, merging results with `source`/`tier`/`region` facets and per-peer status. **Read-only by construction:** actions are never proxied — a peer row deep-links to that environment's console, so CSRF, audit and RBAC stay local.
- **Generic:** no shared database, no new infrastructure, each environment keeps its own trust domain; two peers or twelve.
- **Effort L · Impact 3.** Publish egress needs allow-listed destinations; never forward the caller's resolver or CSRF token across peers.

---

## C. Security, compliance and auditability

### 18. Tamper-evident audit chain with a daily seal
- **Problem:** Audit records are plain `nt:unstructured` nodes; anyone able to write that tree (or restore a package) can silently edit or delete one and the console cannot tell.
- **What:** Add `prevHash` + `recordHash` (SHA-256 over the canonical field set) chaining per day bucket, and a `seal` node per day with head hash, count and an HMAC-SHA256 using `$[secret:JM_AUDIT_KEY]`. Admin "Verify chain" walks a range and reports the first break; chain status and the truncated head hash appear on the dashboard and in CSV exports.
- **Generic:** turns "we log actions" into "we can prove the log was not altered" — what auditors and forensics actually ask for.
- **Effort M · Impact 5.** Multi-pod author means the head must be read/locked in JCR with retry; key rotation needs a `keyId` per record or old seals stop verifying.

### 19. Split the service user into read / write / audit capabilities
- **Problem:** One service user with read+write on both audit and metrics backs every code path, so a defect in a read endpoint inherits write capability and can forge history.
- **What:** `ServiceUserMapperImpl.amended` sub-services `...:read`, `...:write`, `...:audit`, each with its own resolver used by the corresponding code path. `:read` gets no ACL on `/var`; `:write` gets none on the audit tree; `:audit` is append-only (allow add-child/nodeTypeManagement, deny remove/modify).
- **Generic:** least privilege enforced by the OSGi layer survives refactors; security reviewers accept "the read path has no write credentials".
- **Effort M · Impact 4.** Must use the `bundleSymbolicName:subservice` form or the mapping silently resolves to the system user.

- **Generic:** segregation of duties is expected for destructive production operations everywhere.
- **Effort M · Impact 4.** Approval state must be JCR (async, survives restarts) and consumption must be a guarded write with retry on a multi-pod author.

### 21. Legal hold, purge receipts and redaction
- **Problem:** A purged range leaves no evidence that deletion was authorised, so an auditor sees a hole, not a receipt.
- **What:** Block retention purge while a `hold` node exists (log `HOLD_BLOCKED`). Before each purge write an immutable `PURGE_RECEIPT` (range, count, head hash, requester, approver, timestamp) into a never-purged `receipts` bucket shown in the Audit tab. For erasure requests, null `remoteIp`/`userAgent`/free text while keeping action/actor/timestamp, logged as `REDACTED`.
- **Generic:** retention and erasure obligations conflict permanently in every regulated tenant; hold+receipt is the standard resolution.
- **Effort M · Impact 4.** `/var` is not replicated and is excluded from content transfer — receipts are the only durable evidence, so also emit them as log lines.

### 22. Effective-permission explainer and access attestation
- **Problem:** Nobody can answer "why does this person have ADMIN, and which grant caused it" until an access review lands and someone must prove it in a day.
- **What:** Admin-only diagnostics for a given user: transitive group walk with the membership path per role, principal source (IMS-federated vs local, nested group), whether product-profile sync applies, resulting capabilities. Plus a scheduled monthly attestation export — members of the three groups, IMS email, last activity from the audit store, config snapshot hash — so a reviewer can sign it.
- **Generic:** access reviews are a recurring obligation everywhere; generating evidence from the same resolver that enforces access removes drift.
- **Effort M · Impact 3.** Membership may come from IMS product profiles and lag — say "last synced / source unknown" rather than implying ownership.

### 23. IMS tenant binding and impersonation transparency
- **Problem:** Any federated org that reaches this author instance inherits console access by group name alone, and impersonated sessions are indistinguishable in the trail.
- **What:** Require the IMS org id claim to match `allowedImsOrg` (plus optional `allowedEmailDomains`), failing closed; detect impersonation (`USER_IMPERSONATOR`) and record both `actor` and `effectiveUser` in every audit row, show a persistent banner, and optionally block writes while impersonating.
- **Generic:** every enterprise has partners and support accounts on author; tenant binding plus a truthful "acting as" chain is the minimum bar.
- **Effort M · Impact 4.** IMS is the only auth on Cloud, and claim availability differs on the local SDK — the dev bypass must log loudly.

### 24. Dispatcher/CDN deny rules and an anonymous-reachability probe
- **Problem:** The API lives at `/content/.../api/*.model.json`; enterprise dispatcher configs often pass that path class through, so job data can be served by the CDN without IMS auth and the deployment never notices.
- **What:** Ship a `dispatcher` module whose `filters.any` deny `/content/**/api/**`, `/content/**/*.model.json` and `/bin/aem-job-manager/*` by default; set explicit `Cache-Control: no-store, private` and `X-Content-Type-Options: nosniff` on every response; add a health check that performs an unauthenticated GET and reports FAIL if it gets 2xx/3xx instead of a login redirect, surfaced as a red banner.
- **Generic:** most real exposures of admin JSON endpoints are edge misconfiguration, not application bugs; a self-verifying deployment contract makes this shippable.
- **Effort S · Impact 5.** Dispatcher config is pipeline code — the probe must test the *deployed* config, and must distinguish "unreachable" from "protected".

### 25. Break-glass elevation with expiry
- **Problem:** Read-only mode is on by default and only a config change turns it off, so the highest-risk transition in the product leaves no evidence, no expiry and no change-window tie.
- **What:** Admin "enable writes" action requiring reason + duration + optional ticket, writing INTENT/OK and storing `elevatedUntil`, which `RoleResolver.capabilities()` consults. A scheduled component expires it and records `EXPIRED`; the SPA shows a countdown banner with the requester. Also a per-user action quota (`maxActionsPerHour`).
- **Generic:** change-window gating is understood by every ops and audit team and replaces "flip a config and hope".
- **Effort S · Impact 4.** Elevation must never override a config-level lock, or break-glass becomes a bypass of change control.

---

## D. Observability and operations

### 26. Instrument the console itself
- **Problem:** Nothing observes the console: no latency, error rate or saturation for its own API, so a slow dashboard and a slow repository look identical.
- **What:** Micrometer `Timer`/`Counter`/`Gauge` around the exporters and `JobControlServiceImpl` (`aem.jobmanager.api.duration{tier,operation,outcome}`), with a registry chosen at runtime (OTLP when the platform agent exists, Prometheus otherwise) and jars embedded via bnd `Embed-Dependency`.
- **Generic:** Micrometer is the lingua franca for Datadog, New Relic, Grafana and OTLP collectors.
- **Effort M · Impact 5.** No arbitrary bundles can be installed on AEMaaCS — embed and degrade to a no-op. Keep cardinality bounded: never tag topics or job ids.

### 27. Decouple sampling from traffic
- **Problem:** Metrics snapshots are written only when a model loads, so they stop exactly when nobody is watching — the 24h trend has a hole where the incident was.
- **What:** Move `recordIfDue` onto a Sling Scheduler runnable (like the retention task) with a single-instance lock, keeping the existing CAS guard as a second line of defence.
- **Generic:** a monitor that requires a human to open a dashboard is down when it matters.
- **Effort S · Impact 5.** Multi-pod author and restarts mean the lock must be topology-aware, not a JVM lock.

### 28. Structured logs with a correlation id that crosses UI → servlet → audit
- **Problem:** Logs are free text with no request identity, so "my bulk action failed" cannot be traced to a servlet call, a JCR commit and an audit record.
- **What:** One JSON line per API call and per write (MDC: `requestId`, `actor`, `operation`, `outcome`, `durationMs`, `instanceId`, `tier`), the same id returned in a response header and stamped on the audit record; publish the field schema for log pipelines.
- **Generic:** log shipping is universal; a documented schema ingests on day one in any SIEM.
- **Effort M · Impact 4.** Container filesystems are ephemeral — stdout only, aggregate bulk operations to one line.

### 29. Tagged Sling HealthChecks that distinguish broken from degraded
- **Problem:** Health reports "JobManager != null" and nothing else; a green page coexists with failing audit writes and a saturated queue.
- **What:** Health checks with their own tag: sampler staleness (newest snapshot older than 3× interval → WARN), consecutive audit/metric write failures, `JobManager` unavailable (ERROR), queue age above SLO (WARN). Surface the same rows in the console so users see what a probe sees.
- **Generic:** Sling Health Checks are standard, tag-scoped, and already consumed by platform tooling.
- **Effort M · Impact 4.** Never return ERROR for non-critical conditions — repeated failures can trigger instance recycling.

### 30. Queue health board with wait-time SLO and burn-rate alerting
- **Problem:** Counts do not tell an operator whether users are being hurt; a 4,000-deep queue is fine at 500/s and catastrophic at 5/s. Nothing reports *wait* time at all.
- **What:** Per queue/topic: depth, arrival vs completion rate, wait p50/p95 (`started − created`), drain ETA, a **stalled** badge (depth > 0, zero completions for N minutes), and a bounded SLO with multi-window burn-rate alerting exposed as gauges. Sort "worst ETA" first.
- **Generic:** "are we keeping up" is the universal queue question, answered by the same two curves everywhere.
- **Effort L · Impact 5.** `getQueuedJobs` is expensive at depth — sample a bounded head and label the metric `sampled=true`; never read payload properties.

### 31. Pluggable audit/monitoring sinks, with SIEM-shaped events
- **Problem:** Audit and metrics live only in the per-instance `/var` tree, so a cluster shows a fraction of events, nothing reaches the enterprise SIEM, and nobody notices when audit writes start failing.
- **What:** `AuditSink`/`MetricsSink` SPIs (`@Reference(cardinality=MULTIPLE, policy=DYNAMIC)`) with three providers: JCR `/var` (default), NDJSON on a dedicated logger (log forwarding picks it up with zero infrastructure), and an HMAC-signed HTTP webhook with a bounded queue, retries and a dropped-events counter. Records gain `tier`, `regionId`, `requestId`; write-ahead INTENT becomes "at least one sink acknowledged".
- **Generic:** works with no infrastructure and degrades upward into whatever the customer already runs.
- **Effort L · Impact 4.** `/var` is per-pod and not replicated — never present it as a shared store; outbound HTTP needs allow-listed egress and `$[secret:...]` credentials.

### 32. Diagnostics endpoint: why can't this action run?
- **Problem:** Most support burden in a permission-heavy console is "the button doesn't work", surfacing today as a generic denial.
- **What:** Read-only `.../api/diagnostics.model.json` evaluating each precondition separately — resolved roles and derivation path, service-user mapping, CSRF, `JobManager` bounds, topic catalog size, snapshot freshness, audit writability (sandboxed probe with guaranteed cleanup), query cost hints — as pass/warn/fail rows with the remediation sentence.
- **Generic:** converts environment-specific misconfiguration into a checklist, identically in every adopter.
- **Effort M · Impact 3.** Read-only except the probe; never echo credentials; gate behind view permission.

---

## E. UX, information architecture, accessibility

### 33. Deep-linkable routes
- **Problem:** Opening a job is `useState` only, so a link cannot be pasted into a ticket and Back does nothing.
- **What:** Put the open job in the URL (`?job=<id>`), drive navigation with `pushState`/`popstate`, restore table scroll (`virtualizer.scrollToIndex`) and focus (the detail page's `data-autofocus` back button currently never receives focus), and restore `document.title` on unmount.
- **Generic:** paste-a-link triage is how every support org hands work to the next shift.
- **Effort M · Impact 5.** A path segment needs `sling:match` and a hard refresh must resolve; query-string routing needs a no-cache rule on the page.

### 34. Triage-first IA and saved views
- **Problem:** Six counters and a uniform table make the operator derive "what is broken right now" by eye on every visit.
- **What:** A default triage lane with server-side predicates — failed, retries exhausted, active with no progress delta, queued older than a threshold — above the full table, each with a count and one-click filter. Three built-in views (Needs triage / Running now / Today's failures) plus named saved views with a shareable link.
- **Generic:** "what is on fire, what changed, what do I hand over" is universal.
- **Effort M · Impact 5.** "Stuck" needs a `stuckSince` field server-side, or it costs a second request per row.

### 35. Cursor pagination in the UI
- **Problem:** The API returns `nextCursor` but the SPA never uses it and tells the user to "narrow the filters" — a dead end for a broad 7-day sweep.
- **What:** `useInfiniteQuery` with `getNextPageParam: last => last.pagination.nextCursor`, flattening pages, driven by an `IntersectionObserver` sentinel **plus** an explicit "Load 500 more" button; poll page 0 only and show a "12 new since you started" pill with a jump-to-top action.
- **Generic:** any long-running operational dataset needs "keep pulling" without losing the top of the list.
- **Effort M · Impact 5.** Every response is `no-store`, so each page is a real repository query — do not re-walk pages on a 4s poll, and rework the selection-pruning effect first.

### 36. A real keyboard and screen-reader model for the table
- **Problem:** Every row is `tabIndex={0}` (500 rows = 500 tab stops), with no arrow navigation, no `aria-rowindex`, no `aria-selected`, and no `aria-sort` on sortable headers.
- **What:** Roving tabindex (Arrow/Home/End/PageUp/PageDown, `scrollToIndex` to keep the focused row rendered), Enter opens, Space selects, `aria-rowindex`/`aria-colindex`/`aria-selected`, sortable `columnheader`s promoted to buttons with `aria-sort`, and a skip link to the table.
- **Generic:** dense grids are the highest-frequency surface in any console; a correct grid model is the biggest accessibility win available.
- **Effort M · Impact 5.** Granite ships global key handlers and a permanently mounted Coral dialog — scope handlers to `.ajm-shell` and bail when a Coral dialog is open (the same bug class already fixed once in the detail page).

### 37. Honest selection
- **Problem:** "Select all" selects the loaded 500 (including off-screen rows), the set shrinks silently when a poll drops rows, and nothing is announced — so a bulk STOP can cover a different set than the operator believes.
- **What:** An explicit `selectionMode: 'explicit' | 'allMatching'`; in `allMatching` send the predicate (or refuse above N and demand explicit ids), keep orphaned ids in a "no longer visible" set, show "N selected · 3 no longer match", and announce changes in a `role="status"` region.
- **Generic:** "the count you see is the count you act on" is a trust requirement in every admin console.
- **Effort M · Impact 4.** A 5k-id POST body hits request-size limits — chunk it with per-chunk audit rows and aggregate outcomes into one toast.

### 38. Command palette (⌘K)
- **Problem:** Eight-hour users repeatedly mouse to the search box, KPI chips and tabs; there is no keyboard path to "open job 12345" or "show failures".
- **What:** A `role="dialog"` with `role="combobox"`, `aria-controls`, `aria-activedescendant` and `aria-autocomplete="list"`; ranked local matches over loaded jobs plus static commands (switch tab, apply view, toggle theme, refresh, filter by this vendor). Portalled into a container **inside** `.ajm-shell` so theme tokens apply.
- **Generic:** palettes are the accepted power-user grammar and double as discoverability for undocumented actions.
- **Effort M · Impact 4.** No dynamic `import()` (single IIFE build) and no `eval`-based fuzzy libraries — the AEMaaCS CSP will block them.

### 39. Live-region layer and focus repair
- **Problem:** The progress bar is a `<span>` with a `title`, polling changes state silently under a screen reader, and toasts share one live region so errors and successes announce with equal urgency.
- **What:** `role="progressbar"` with `aria-valuenow`/`aria-valuetext` (omit `aria-valuenow` when indeterminate so AT says "busy"), split toasts into assertive errors and polite rest, and add one always-mounted `role="status"` region that diffs the previous job map and announces only "2 jobs failed" — throttled to ≥30s, suppressed when hidden, opt-out persisted. Fix the focus hole: Back from detail currently lands on `<body>`.
- **Generic:** live-updating consoles are exactly where screen-reader users get flooded or blanked.
- **Effort S · Impact 4.** The live region must exist before its text mutates — mount it once in `App`.

### 40. Reflow, density, column control
- **Problem:** A fixed pixel `GRID` string does not reflow below ~1300px, `font-size: 13px` ignores the browser's base size, and a team cannot hide columns it never reads.
- **What:** Move the row grid into a CSS custom property and use a `@container` query on `.ajm-workspace__main` to collapse to a two-line card under ~900px without touching TSX; convert the type scale to `rem`; add a column chooser (checkbox fieldset) persisted per instance; `virtualizer.measure()` from a `ResizeObserver`.
- **Generic:** support staff work on 13" laptops with mixed DPI and their own font settings.
- **Effort M · Impact 4.** A sticky first column cannot coexist with the row's `transform: translateY()` — move the transform to an inner wrapper. Add `@media (forced-colors: active)` rules so state is not colour-only.

---

## F. Motion and animation

Motion here is not decoration: it answers "what changed", "where did I come from" and "is it working" faster than text. All of it is CSS/WAAPI — **no motion library** (0 kB added to a clientlib served through the CDN), and every item degrades under `prefers-reduced-motion`.

### 42. A motion grammar: three durations, one easing, one preference
- **Problem:** Motion today is three ad-hoc keyframes plus hover transitions, and the global `prefers-reduced-motion` rule collapses everything to `.01ms` — which kills the refresh spinner's "working" signal instead of replacing it.
- **What:** `--ajm-t-fast: 90ms`, `--ajm-t-base: 160ms`, `--ajm-t-slow: 260ms` and `--ajm-ease: cubic-bezier(0.2,0,0,1)` (exit `cubic-bezier(0.4,0,1,1)`) on `.ajm-shell`; gate decorative rules behind `@media (prefers-reduced-motion: no-preference)` instead of a blanket override; add an explicit `motion: full|subtle|off` preference persisted per instance and shareable in the URL.
- **Generic:** ops tools are used for hours by people with vestibular sensitivity and by people who want quiet; a documented scale plus a user opt-out is what separates a motion system from scattered `transition:` lines.
- **Effort S · Impact 4.** Declare all keyframes in `styles.css` (the clientlib) — injecting `<style>` from JS is what a CSP `style-src` blocks. Nothing animates on the shell root: the clientlib loads inside the Granite page, so an entrance animation on the root fires on every page load.

### 43. Row → detail shared-element handoff
- **Problem:** Clicking a row replaces the whole surface instantly, so the operator loses the anchor to the row they clicked and the drill-down feels like a page reload.
- **What:** `document.startViewTransition(() => flushSync(() => navigate(jobId)))` with `view-transition-name: job-hero` on the clicked `.ajm-table__topic` cell and the detail `<h1>`; `::view-transition-group(job-hero) { animation-duration: 220ms; timing-function: var(--ajm-ease) }` and a shortened (120ms) root crossfade so the shared element carries the transition. Back-navigation reverses for free.
- **Generic:** every list→record app has this jump; a 220ms geometric handoff makes a static SPA read as one coherent surface.
- **Effort M · Impact 3.** Feature-detect `startViewTransition` (older Firefox swaps instantly — acceptable). Names must be unique at capture time, so assign only to the active row. The transition pseudo-tree paints above the modal backdrop and toasts — skip it while a confirm dialog is open.

### 44. "Changed since last poll" row flash
- **Problem:** Five-second polling silently swaps values; an operator cannot tell which rows just changed without re-reading the table.
- **What:** Keep a `Set<jobId+state>` of the previous poll; on new data, animate a `position: absolute; inset: 0` `aria-hidden` overlay inside each changed row from `opacity: .9` to `0` over 900ms, tinted by the new state (`color-mix(in srgb, var(--ajm-accent) 14%, transparent)`).
- **Generic:** every polling dashboard has this "did anything change?" blindness.
- **Effort S · Impact 5.** Never animate the row element itself — the virtualizer owns its `transform`. Guard with `prefers-reduced-motion: no-preference`, and cancel the animation on unmount or WAAPI objects accumulate every 5 seconds.

### 45. Progress bars that move forward and never snap back
- **Problem:** The fill is an inline `width: N%` that jumps discretely, and a job that regresses (retry, phase reset) jolts backwards without explanation.
- **What:** `transform: scaleX(p)` with `transform-origin: 0 50%`; on each update read the current matrix, cancel the previous animation, animate to the new value over 420ms `cubic-bezier(.2,.8,.2,1)`, then `commitStyles()` + `cancel()`. A negative delta snaps in one frame with a 200ms warning-colour pulse on the track. Jobs with no step count get a 1.6s translating-gradient sweep instead of `—`.
- **Generic:** interruptible, direction-aware progress is the difference between telemetry and a 2011 upload form.
- **Effort M · Impact 3.** `scaleX` is composited; animating `width` would thrash layout in a virtualized table. The numeric label always jumps to the true value — never count up.

### 46. Overlay enter/exit without a library
- **Problem:** The confirm dialog and toasts appear and vanish instantly; toasts have an entry but no exit, so dismissals pop out mid-read.
- **What:** `transition: opacity 140ms, transform 140ms, display 140ms allow-discrete, overlay 140ms allow-discrete` plus `@starting-style { opacity: 0; transform: translateY(-3px) scale(.99) }` on `.ajm-modal`/`.ajm-popover`; toasts translate from 6px. Because React owns the mount, hold the node for one frame on close rather than relying on `overlay`, which is Chromium-only.
- **Generic:** presence animation is a CSS feature now, reusable for every dialog and menu in a suite.
- **Effort M · Impact 3.** Never put `transform` on an ancestor of a `position: fixed` backdrop, and do not raise z-index past Coral's overlay layers.

### 47. KPI value deltas
- **Problem:** A KPI going 12 → 47 failed between polls is the most important signal on the page and looks identical to no change.
- **What:** Render old and new values in one clipped span, animate them `translateY(±70%)` + opacity over 160ms when the value changes after first mount, plus a `+3`/`−2` chip that fades over 1.2s. Suppress on first paint and on zero delta.
- **Generic:** turns a static KPI strip into a change detector without adding a chart.
- **Effort S · Impact 3.** Keep the button's accessible name stable (duplicate spans `aria-hidden`, one `aria-label`), or AT announces twice per poll.

### 48. Bulk bar reveal, and deliberately *no* row exit animation
- **Problem:** The bulk bar appears as an abrupt layout shift that pushes the table down, while acted-on rows appear to vanish or linger with no feedback.
- **What:** `display: grid; grid-template-rows: 0fr → 1fr` over 160ms with a `min-height: 0; overflow: hidden` child (no measured heights, no JS), `inert` when empty. Rows in flight get a 1.6s opacity pulse on the **status pill only**; they leave when the next poll says they left.
- **Generic:** the grid-rows trick is the portable answer to "animate to auto height" for every banner and expansion panel.
- **Effort S · Impact 2.** Row exit animations are unworkable with a virtualizer that owns `translateY` and `height`; a 20-row stagger would add 400ms of pure delay for someone triaging.

### 49. Log tail that follows without hijacking scroll
- **Problem:** Polled log appends yank the viewport to the bottom even when the operator scrolled up to read a stack trace.
- **What:** Track `pinned = scrollHeight - scrollTop - clientHeight < 24`; only when pinned, scroll to bottom. New lines get a one-shot 900ms highlight; when unpinned, a small "12 new lines" pill jumps on click. `overflow-anchor: none` on the log box.
- **Generic:** log viewers, activity feeds and chat all fail this way.
- **Effort M · Impact 4.** The log box is dark in both themes, so the highlight must be a literal dark-mode accent alpha, not a themed token.

---




### 54. Chat-ops through a signed relay
- **Problem:** On-call hears about a stalled queue from a customer and stopping it needs VPN plus a browser.
- **What:** Outbound Slack Block Kit / Teams Adaptive Cards with topic, failure count, top error signature and buttons "Stop topic / Open console / Snooze 1h", posting to a customer-hosted relay that verifies the Slack signature, maps the Slack user to an AEM principal, enforces an operator allowlist and calls the existing action endpoint with a dedicated service credential — recording the Slack user id in the audit reason. Without a relay, cards degrade to deep links.
- **Generic:** both ecosystems support signed interactive callbacks; the relay is small glue inside the customer's perimeter.
- **Effort L · Impact 4.** There is no customer-controlled inbound endpoint on author — invert the flow; the relay must do the CSRF dance; edit the card rather than posting new messages.




### 57. Extension SPI for customer actions and columns
- **Problem:** Teams want "resubmit to vendor portal" or an extra order-id column, but the bundle is closed and forking kills upgrades.
- **What:** A versioned OSGi SPI in `core` — `JobActionProvider` (`id`, `label`, `supports(topic)`, `execute(job, params)`), `JobColumnProvider`, `JobLinkProvider` — registered by any bundle; `meta` returns the registered actions and their resource types; the action servlet dispatches to the provider after the same role/CSRF/size/read-only checks, and per-job outcomes flow through the existing envelope.
- **Generic:** central security gating with customer-owned logic is what a platform team expects; their bundle ships in the same pipeline, our artifact stays supportable.
- **Effort M · Impact 4.** No `sling.servlet.paths` — providers bind to a resource type whose content node ships in a package. Wrap every provider so one exception yields a failed item, not a 500 for the batch.

---

## H. Testing and release safety

### 58. Coverage ratchet, enforced where it runs
- **Problem:** ~4% instruction coverage with a JaCoCo *report* nobody reads — the number is invisible and non-binding.
- **What:** `jacoco:report-aggregate` in the `all` module for one artifact, plus `jacoco:check` with bundle-scoped counters (`service`/`util` at 60% instruction / 50% branch; DTO packages excluded), floors ratcheted +5 points per release from a checked-in baseline, mirrored on the frontend with Vitest v8 thresholds.
- **Generic:** a ratchet only moves up and never blocks a legacy codebase on day one.
- **Effort S · Impact 4.** Cloud Manager runs `package`, not `verify` — bind `check` to `test`/`package` or keep enforcement in GitHub Actions.

### 59. AemContext harness for the servlet layer + ArchUnit boundaries
- **Problem:** The riskiest code (`ApiServlet`, `JobActionServlet`, `RequestGuard`, `RoleResolver`, CSV servlet) has no tests while mappers do.
- **What:** A shared base with `io.wcm.testing.aem-mock.junit5` + Sling Mock, golden-file response bodies (JSONassert `NON_EXTENSIBLE`), and the matrix that breaks: missing CSRF, wrong role, unknown topic, unsupported verb, CSV quoting of commas/newlines. ArchUnit rules: no `com.day.cq.*` in DTOs, servlets only in `api`, no cross-package impl references, no static mutable state.
- **Generic:** golden files plus architecture rules catch behavioural drift and import decay in any OSGi codebase.
- **Effort M · Impact 5.** `MockJcr` supports only a subset of JQL — test predicate building as pure units rather than pretending to assert query semantics.

### 60. DTO ↔ TypeScript schema contract
- **Problem:** `JobDtos.java` and `api/types.ts` are hand-kept twins; a renamed field breaks the SPA at runtime with no compile error anywhere.
- **What:** Make `types.ts` authoritative, generate JSON Schema from it, and add a JUnit test that serialises each DTO through the same Jackson mapper and validates against that schema; add `git diff --exit-code` on regenerated types in CI.
- **Generic:** consumer-driven schema contracts give most of Pact's protection with no broker.
- **Effort M · Impact 4.** Pin `@JsonProperty`, `NON_NULL` and an explicit ISO-8601 `Instant` serialiser or the contract passes locally and differs on a newer SDK.

### 61. Playwright end-to-end against a containerised SDK
- **Problem:** Nothing exercises the SPA as AEM actually serves it — clientlib order, deep links, the confirm dialog, CSV download.
- **What:** Quickstart in a private registry, driven by Testcontainers/compose: install the `all` package, seed jobs, then Playwright — load the dashboard, reload a deep link, cancel a job through the dialog, export audit CSV and assert headers/quoting. Nightly and release branches, one worker, trace on failure.
- **Generic:** one real-browser suite over the exact artifact is the cheapest insurance against "works in dev, broken in prod".
- **Effort L · Impact 5.** No public quickstart image, 2–4 GB heap, 5–8 minute cold start; Cloud Manager's build image has no Docker.

### 62. Accessibility and visual regression on the built clientlib
- **Problem:** A dense virtualized table and KPI strip have no a11y or visual assertions; CSS regressions reach authors unnoticed.
- **What:** `vitest-axe` for `JobTable`, `Filters`, `ConfirmDialog`, `StatusPill`, toasts, plus `@axe-core/playwright` on the real page; `toHaveScreenshot()` with `maxDiffPixelRatio: 0.01` on empty / populated / dialog-open / error states, animations frozen, charts masked.
- **Generic:** axe catches the mechanical third of WCAG failures; screenshot diffs catch the CSS-order and z-index bugs unit tests cannot see.
- **Effort M · Impact 3.** Vite injects styles in a different order than the clientlib's `css.txt` — baselines must be captured against the deployed page, never `vite preview`.

### 63. Load and soak profile on a seeded 50k-job repository
- **Problem:** Queries and CSV export are only ever exercised against a handful of jobs.
- **What:** A seed script creating ~50k synthetic jobs; k6 smoke (1 VU) / load (20 VUs, 10 min) / weekly 4-hour soak with thresholds on p95 and error rate, JFR recording during the soak to catch heap growth (unbounded audit lists, leaky caches).
- **Generic:** relative performance budgets catch the N+1 and unbounded-collection bugs no functional test fails on.
- **Effort L · Impact 4.** Gate on deltas against a recorded baseline, not absolute SLAs — a single-node SDK ≠ a clustered Cloud environment; discard warm-up.

### 64. Determinism, then a bounded flake quarantine
- **Problem:** Timing, timezone and iteration-order assumptions are latent flakes waiting for the suite to grow.
- **What:** Inject `java.time.Clock` everywhere a timestamp is formatted, pin `-Duser.timezone=UTC -Dfile.encoding=UTF-8`, `@Timeout(10)` on tests, `Locale.ROOT` on formatting assertions, sort collections before asserting; tag non-deterministic tests `@Tag("quarantine")` with an owner and a 10-day expiry, excluded from PR runs.
- **Generic:** quarantine with an expiry converts "flaky, ignore it" into tracked debt; clock injection is the highest-yield determinism fix on the JVM.
- **Effort S · Impact 4.** Cloud Manager builds in UTC while developer machines sit in local time — assertions that pass locally fail there.

### 65. Three-stage release gate with a rehearsed rollback
- **Problem:** Nothing stops an OSGi API break from reaching a pipeline, and a misbehaving deploy has no rehearsed path back.
- **What:** Pre-merge: `bnd-baseline-maven-plugin` API break check, FileVault validation, `aemanalyser` in strict mode on every profile. Pre-deploy: tag-driven build, full suite + Playwright smoke subset, artifact published with SHA-256 and the CHANGELOG entry, manual approval on stage. Post-deploy: smoke against stage (bundle ACTIVE, config applied, one read, one export) and a quarterly rollback drill documented by pipeline run id.
- **Generic:** build-once-promote-the-same-artifact plus a rehearsed rollback is release safety everywhere; an untested rollback is a plan, not a capability.
- **Effort M · Impact 5.** Cloud Manager's quality gate blocks on SonarQube/analyser findings regardless of tests, and its build image cannot run Docker — keep baseline checks in CI and let the pipeline consume a proven artifact.

---

## I. Business value

### 66. Terminal-outcome ledger with daily rollups (the substrate)
- **Problem:** Sling's statistics are in-memory per pod and terminal jobs disappear, so there is no month-over-month, no "did it improve after the fix", nothing about last week.
- **What:** On each poll, diff terminal jobs against a bounded per-instance seen-set and append one compact node per job under `/var/aem-job-manager/ledger/yyyy/MM/dd` (id, topic, queue, state, durationMs, queueWaitMs, retryCount, owner, message hash). A lazy, idempotent compaction folds each day older than 72h into a single `daily-rollup` node (counts, p50/p95 duration and wait, breach counts, retry histogram) and deletes the raw day.
- **Generic:** every queue product hits the same wall — the engine keeps state in memory and reporting has no durable fact table.
- **Effort L · Impact 5.** ~1–2 KB per node means 50k/day is ~75 MB/day without compaction; cap raw rows, drop the noisiest topics first. Everything else in this section depends on this one.




## Prioritisation

### Wave 1 — "make it correct and adoptable" (~8–10 weeks)
| # | Idea | Effort | Why now |
|---|---|---|---|
| 2 | Action-policy matrix | M | Kills the "button exists, action refused" class of bug and is the base for dry-run |
| 5 | Plan → intent → apply | M | Safety control for every bulk action; also fixes duplicate submits |
| 1 | Real Sling states | S | Operators are triaging with wrong labels today |
| 6 | Query-type targeting | S | Cheapest correctness win; makes state filters honest |
| 25 | Break-glass writes | S | The read-only default is unusable without a governed way to enable writes |
| 24 | Dispatcher deny + probe | S | The one genuine exposure risk when shipping to another enterprise |
| 16 | BYO groups + readiness doctor | M | The single biggest adoption blocker |
| 12 | Publish profile + tier capabilities | M | Unlocks the tier where most stuck jobs live |
| 27 | Scheduled sampler | S | Trends stop having holes |
| 42 | Motion grammar | S | Everything in section F depends on the tokens |
| 33 | Deep links | M | Support workflow depends on it |
| 66 | Outcome ledger | L | Substrate for all of section I — start early, ship by wave 2 |

### Wave 2 — "make it feel like a product" (~10–12 weeks)
Clustering and quarantine (9, 10) · keyset cursor + infinite UI (8, 35) · table keyboard model and live regions (36, 39) · triage IA and saved views (34) · the eight motion items (43–49) · policy explainer for why-not-running (7) · self-instrumentation, structured logs, health checks (26, 28, 29) · tamper-evident audit chain and split service users (18, 19) · OpenAPI contract and CLI (51, 52) · coverage ratchet and servlet harness (58, 59).

### Wave 3 — "make it a platform" (~12+ weeks)
Tenant profiles and ownership registry (11, 15) · sinks and SIEM feed (31) · federation (17) · two-person approval and legal hold (20, 21) · webhooks, ticketing, chat-ops, policies, SPI (50, 53, 54, 56, 57) · SLA register, retry tax, heatmap, digest (67–73) · E2E, a11y visual regression, load/soak, release gate (61–65) · i18n and white-label (41) · AI triage (74).

---

## Cross-cutting rules every idea must respect

1. **No `sling.servlet.paths`.** Everything binds to a resource type under the existing `api` tree, with content shipped in a package.
2. **Additive JSON only.** New fields appear; no renames without a compatibility window (the SPA and cached responses both break silently).
3. **Writes are gated four ways** — role, CSRF, read-only mode, and policy — and every write writes INTENT first.
4. **No secrets in packages.** Cloud Manager `$[secret:...]` only; unreadable after save, so plan rotation.
5. **No blobs in JCR.** Hard byte caps, oldest-first eviction, and a documented size ceiling for every retained artefact.
6. **`/var` is per-pod and not replicated.** Never present it as shared, never as the system of record for compliance.
7. **No executables in `/apps`.** CLIs and relays live outside the artifact.
8. **Motion is CSS/WAAPI only** — no motion library, all keyframes in the clientlib, everything behind `prefers-reduced-motion`.
9. **Cardinality discipline** — never tag metrics by topic, path or job id without an allowlist.
10. **Every new endpoint gets a permission and a retention story**, or it becomes an egress hole with a growing JCR subtree.

---

## Anti-ideas (do not build)

- **A publish callback servlet for Slack/Teams.** There is no customer-controlled inbound endpoint on author/publish; invert the flow through a relay.
- **Storing audit or quarantine payloads in `all`.** Packages are immutable deploy artefacts, not storage.
- **Reimplementing queue suspend/resume in the console.** Link to the platform tooling; duplicating it doubles the failure modes.
- **Row exit animations.** A virtualizer that owns `translateY` and `height` cannot animate rows out without desync.
- **A Framer Motion (or similar) dependency.** Tens of kB through a CDN-served clientlib for effects WAAPI does natively.
- **"All matching" bulk selection expanding to thousands of ids in one POST.** Chunk it, or refuse above N and require explicit ids.
- **Proxying writes across federated peers.** It silently defeats each instance's CSRF, RBAC and audit trail.
- **AI with tool access or repository writes.** The blast radius is the entire console; keep it read-only, cited and audited.
- **In-JVM schedulers for customer-facing schedules** (digests, expiry). Author hibernates and pods are replaced.
- **Chasing 100% coverage.** Ratchet the risky packages; exclude DTOs and OSGi wiring.

---

## Appendix — provenance and merges

| Consolidated idea | Absorbed from |
|---|---|
| 1 real states | job-domain review |
| 2 policy matrix | job-domain review |
| 3 verified stop | job-domain review |
| 4 requeue lineage | job-domain review |
| 5 plan/intent/apply | job-domain review + adjacent-products review (bulk preflight) |
| 6 query-type targeting | job-domain review |
| 7 why-not-running | job-domain review + adjacent-products review (queue health) |
| 8 keyset cursor | job-domain review + UX review (pagination) |
| 9 clustering | adjacent-products review (Sentry fingerprinting) |
| 10 quarantine/redrive | adjacent-products review (SQS DLQ, BullMQ) |
| 11 tenant profiles | genericity review |
| 12 publish profile | genericity review |
| 13 topology probe | genericity review |
| 14 environment identity | genericity review |
| 15 ownership registry | genericity review |
| 16 BYO groups + readiness | genericity review + observability review (diagnostics) |
| 17 federation | genericity review |
| 18 audit chain | security review |
| 19 service-user split | security review |
| 20 two-person approval | security review |
| 21 legal hold/receipts | security review |
| 22 permission explainer | security review |
| 23 IMS binding | security review |
| 24 dispatcher deny + probe | security review |
| 25 break-glass | security review |
| 26 self-instrumentation | observability review |
| 27 scheduled sampler | observability review (+ business review gap) |
| 28 structured logs | observability review |
| 29 health checks | observability review + adjacent-products review (expectation SLO) |
| 30 queue SLO board | observability + business + adjacent-products reviews |
| 31 sinks/SIEM | genericity + observability reviews |
| 32 diagnostics | observability review + genericity readiness check |
| 33 deep links | UX review |
| 34 triage IA | UX review |
| 35 cursor pagination | UX review |
| 36 keyboard model | UX review |
| 37 honest selection | UX review |
| 38 command palette | UX review |
| 39 live regions | UX review |
| 40 reflow/density | UX review |
| 41 i18n/branding | UX review gap (added) |
| 42–49 motion | motion review (8 items, kept whole) |
| 50 webhooks | integrations review |
| 51 OpenAPI | integrations review |
| 52 CLI | integrations review |
| 53 ticketing | integrations review |
| 54 chat-ops | integrations review |
| 55 pipeline gate | integrations + business reviews |
| 56 automation policies | integrations review |
| 57 extension SPI | integrations review |
| 58–65 testing/release | testing review (8 items, merged to 8) |
| 66 ledger | business review |
| 67 SLA register | business review |
| 68 release markers | business review + adjacent-products review (handler versions) |
| 69 retry tax | business review |
| 70 heatmap | business review |
| 71 dead-man's switch | adjacent-products review |
| 72 incident packet | business review |
| 73 digest/pull endpoint | business review |
| 74 AI triage | adjacent-products review (made defensible and opt-in) |

Raw material: 80 ideas across 10 reviews; 6 were dropped as duplicates of another review's item, and 5 were merged where they described the same mechanism.
