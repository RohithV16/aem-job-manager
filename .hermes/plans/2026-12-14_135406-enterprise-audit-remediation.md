# Enterprise audit remediation — verified plan

Source: `docs/ENTERPRISE-AUDIT.md` (92 lines, 21 findings). **Verdict: valid** — 19 of 21 claims reproduce
against the code at `0797005`; 2 sub-claims inside `SEC-08` are wrong and one repo-cleanup fact is
miscounted. Evidence for every row is in §1, so the implementer can re-check before touching anything.

Branch: `feat/enterprise-audit-fixes` off `main`. One commit per task. Never merge without the owner's word.

---

## 0. Environment (do this once)

```bash
cd /Users/rvenat01/Documents/rohith/aem-job-manager
git checkout main && git pull --ff-only
git checkout -b feat/enterprise-audit-fixes
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
export PATH="/opt/homebrew/opt/node@22/bin:$PATH"      # node 21 breaks vitest
```

Gates used throughout (all must stay green after every task):

| Gate | Command | Expected |
| --- | --- | --- |
| Core tests | `mvn -B -ntp -o -pl core test` | `Tests run: 1093, Failures: 0, Errors: 0` |
| Frontend types | `npm --prefix ui.frontend run typecheck` | no output |
| Frontend tests | `npm --prefix ui.frontend run test` | `Tests 605 passed (605)` |
| Full build | `mvn -B -ntp -o clean install` | `BUILD SUCCESS` |

---

## 1. Verification of the audit (what is true, what is not)

| ID | Claim | Verdict | Evidence |
| --- | --- | --- | --- |
| BUG-01 | multi-batch Stop/Remove sends `requestId: "<uuid>:<index>"`, server rejects non-UUID | **TRUE, and worse than described: hard 400** | `ui.frontend/src/components/JobsPage.tsx:716` builds `` `${pending.requestId}:${index}` ``; `core/.../service/JobControlServiceImpl.java:72-73` pattern is strict, `:798-800` throws `badRequest("The requestId must be a UUID.")` |
| BUG-02 | expired session → AEM 200 HTML login; client swallows parse error | **TRUE** | `ui.frontend/src/api/client.ts:127-137`: `await response.text()` → `try { JSON.parse } catch { payload = undefined }` → `return payload as T`; no content-type or 401 handling |
| BUG-03 | hung fetch holds `pollRef` forever | **TRUE** | `ui.frontend/src/hooks.ts:152-194`: lock set at 194, cleared only in `finally`; no `AbortSignal`/timeout on the poll path |
| SEC-01 | quarantine redrive / schedule cancel skip `TopicPolicy` | **TRUE** | zero `TopicPolicy` references in `QuarantineServlet.java` / `ScheduledServlet.java`; gates are `role(...).atLeast(Role.OPERATOR)` (`:243`, `:78`) |
| SEC-02 | read scope global | **TRUE** | `topicPrefixes()` is referenced only by `JobActionPolicy.java:178` (writes), `JobQueryServiceImpl.java:931` (cache key), `TopicCatalogImpl`, readiness. No query filter |
| SEC-03 | `x-ims-*` read raw; impersonation writes allowed by default | **TRUE** | `JobManagerConfig.java:209` `blockWritesWhileImpersonating() default false` |
| SEC-04 | invalid `ticketPattern` silently falls back, not surfaced in readiness | **TRUE (narrower now)** | `JobManagerSettings.java:216` returns `null` on a bad pattern; `ReadinessServiceImpl` has no reference. `MetaModel.java:141-142` now reports the compiled pattern (added in #17), so the dialog half is done |
| SEC-06 | `?mock` lives in the production bundle | **TRUE** | `ui.frontend/src/api/client.ts:83` — `has('mock')`, no `import.meta.env.DEV` |
| SEC-07 | redrive replays redacted/stringified properties | **TRUE** | `QuarantineServiceImpl.java:306-317` copies `record.properties()` (already redacted + stringified, `:172-174`) into a new job; `propertiesOmitted` is stored but never consulted |
| SEC-08a | redrive ignores the `INTENT` boolean | **TRUE** | `QuarantineServlet.java:148-151`: result of `record(...)` discarded (contrast `:194`, the redaction path, which checks it) |
| SEC-08b | schedule cancel lacks a reason | **FALSE** | `ScheduledServlet.java:70` reads `reason` from the payload and audits it (`:83`) |
| SEC-08c | "cancel all schedules for a topic" | **FALSE** | payload is `{"id":"<opaque>","reason":"..."}` (`ScheduledServlet.java:32`) — one schedule |
| SEC-08d | no bulk reaper | **TRUE** | `BulkRecoveryServiceImpl.java:44` states in a comment that nothing resumes; no task marks stale `RUNNING` |
| SEC-10 | audit query fail-open `200` | **TRUE** | `audit/AuditServiceImpl.java:210-212` (null resolver) and `:236-238` (`catch → AuditPage([],0,false)`) |
| SEC-12 | local-zone day buckets | **TRUE** | `audit/AuditDates.java:27-28` `ZoneId.systemDefault()` |
| SEC-13 | search matches unredacted message | **TRUE** | `JobQueryServiceImpl.java:671-682` appends `job.getResultMessage()` raw; the DTO returns redacted text |
| SEC-16 | notification links fall back to the `Host` header | **TRUE** | `api/support/ApiSupport.java:205-224` |
| SEC-11 | no rate limiting | **TRUE** | no rate limiter anywhere in `core/src/main/java` |
| FE-01 | `ConfirmDialog` Escape closes while busy | **TRUE** | `ConfirmDialog.tsx:61-68`: `onCancelRef.current()` unconditional; only the buttons are `disabled={busy}` |
| FE-02 | raw `localStorage` in `App.tsx` | **TRUE** | `App.tsx:70,73,113,117` |
| FE-09 | `minAt` built in UTC for a `datetime-local` | **TRUE** | `JobsPage.tsx:886` `new Date(...).toISOString().slice(0,16)` |
| FE-15 | no user menu / sign-out | **TRUE** | `Topbar.tsx` has no sign-out or user-menu markup |
| BLD-01 | `release.yml` actions pinned by tag | **TRUE** | `release.yml:44,50,57,89,114,129` all `@v4`; `sonarcloud.yml` is SHA-pinned |
| BLD-02 | no dependency scanning | **TRUE** | no `.github/dependabot.yml`, no `npm audit` in any workflow |
| Cleanup | 6 Maven modules, `dispatcher/` removable | **MISCOUNTED** | `pom.xml:41-47` lists **7** modules incl. `dispatcher`; deleting it also edits `AGENTS.md`'s module list — treat as a decision, not a fix (§4) |

Nothing in the audit asks for a design change that conflicts with the shipped contract (URL carries only
`?job=`, filters/tab/view in storage) — the fixes below respect it.

---

## 2. Phase 1 — P0 bugs (ship first, independent of each other)

### Task 1.1 — BUG-01: a valid UUID per batch

**Why**: Stop/Remove/Requeue of more than one batch is a 400 today. `RETRY` is unaffected (background bulk).

**File 1** — `ui.frontend/src/api/client.ts`, after `newRequestId()` (line ~248):

```ts
/**
 * A valid UUID for one batch of a multi-batch action, derived from the dialog's own id.
 *
 * The server's REQUEST_ID validator only accepts a real UUID (`JobControlServiceImpl`), so the
 * `base:index` shape was rejected outright. Deriving it deterministically keeps the property that
 * mattered — retrying batch 2 replays batch 2, not batch 3 — without a second id to remember.
 */
export function batchRequestId(base: string, index: number): string {
  let a = 0x811c9dc5;
  let b = 0x01000193;
  for (const char of `${base}#${index}`) {
    a = Math.imul(a ^ char.charCodeAt(0), 0x01000193) >>> 0;
    b = Math.imul(b ^ char.charCodeAt(0), 0x85ebca6b) >>> 0;
  }
  let hex = '';
  for (let round = 0; round < 4; round += 1) {
    a = Math.imul(a ^ (a >>> 15), 0x2545f491) >>> 0;
    b = Math.imul(b ^ (b >>> 13), 0xc2b2ae35) >>> 0;
    hex += a.toString(16).padStart(8, '0') + b.toString(16).padStart(8, '0');
  }
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-4${hex.slice(13, 16)}-8${hex.slice(17, 20)}-${hex.slice(20, 32)}`;
}
```

**File 2** — `ui.frontend/src/components/JobsPage.tsx:716`:

```ts
          const response = await action.mutateAsync({
            ...base,
            jobIds: chunks[index],
            // Batch i gets its own UUID derived from the dialog's id: valid for the server's
            // validator, and still the same id when the same batch is retried.
            requestId: batchRequestId(pending.requestId, index),
          });
```

Import it: `import { batchRequestId, newRequestId, ... } from '../api/client';` (line ~20) and add the
same key to `ui.frontend/src/test/apiClientMock.ts` (`batchRequestId: options.batchRequestId ?? ((base, i) => \`${base}-\${i}\`)`).

**Test** — `ui.frontend/src/test/apiClient.test.ts`, beside the existing `newRequestId` test (:351):

```ts
it('derives a valid, stable UUID per batch', () => {
  const first = api.batchRequestId('5b9a-…', 0);
  expect(first).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-8[0-9a-f]{3}-[0-9a-f]{12}$/);
  expect(api.batchRequestId('5b9a-…', 0)).toBe(first);
  expect(api.batchRequestId('5b9a-…', 1)).not.toBe(first);
});
```

**Verify**

```bash
npm --prefix ui.frontend run test -- apiClient jobsPage
# expected: both files pass, incl. the new test
node -e "const s='0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef';
const h=s; console.log(\`\${h.slice(0,8)}-\${h.slice(8,12)}-4\${h.slice(13,16)}-8\${h.slice(17,20)}-\${h.slice(20,32)}\`.length)"   # 36
```

**Commit**: `fix(ui): send a real UUID per action batch`

---

### Task 1.2 — BUG-02: detect an expired session instead of freezing

**File** — `ui.frontend/src/api/client.ts:127-140`. Replace the body tail with a content-type check and a
401 branch:

```ts
  const text = await response.text();
  const type = response.headers.get('content-type') ?? '';
  // An expired AEM session is a 200 HTML login page, not a JSON error: the console used to accept it
  // as an empty body and simply stop updating. One login URL is the only thing that means "sign in".
  if (response.status === 401 || response.redirected || (response.ok && !type.includes('json'))) {
    throw new ApiError(401, 'SESSION_EXPIRED',
      'Your AEM session has expired. Reload the page and sign in again.');
  }
  let payload: unknown;
  try {
    payload = text ? JSON.parse(text) : undefined;
  } catch {
    throw new ApiError(response.status, 'MALFORMED_RESPONSE',
      'The server answered with something that is not JSON.');
  }
```

`ApiError` already exists in this file; keep its signature.

**Test** — `ui.frontend/src/test/apiClient.test.ts`:

```ts
it('turns an HTML login page into SESSION_EXPIRED instead of an empty body', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>login</html>', {
    status: 200, headers: { 'content-type': 'text/html' },
  })));
  await expect(api.fetchJobs({})).rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
});
```

**UI wiring** — `ui.frontend/src/components/JobsPage.tsx`: where the list error banner is rendered, add a
branch for `code === 'SESSION_EXPIRED'` that says "Your session expired — reload to sign in" with a
`Reload` button (`window.location.reload()`), keeping `?job=` intact (it is in the URL).

**Verify**: `npm --prefix ui.frontend run test -- apiClient jobsPage` → pass.

**Commit**: `fix(ui): treat a login page as an expired session`

---

### Task 1.3 — BUG-03: bound every poll

**File** — `ui.frontend/src/api/client.ts`: give `fetchJobs` a default timeout signal:

```ts
export const REQUEST_TIMEOUT_MS = 25_000;

function withTimeout(signal?: AbortSignal): AbortSignal {
  // Events plus AbortSignal.any keeps a caller's own cancellation working.
  const timeout = AbortSignal.timeout(REQUEST_TIMEOUT_MS);
  return signal ? AbortSignal.any([signal, timeout]) : timeout;
}
```

and use `signal: withTimeout(signal)` in the `fetch` init of `request()`.

**File** — `ui.frontend/src/hooks.ts:186-195`: on failure, back off instead of retrying on the same tick:

```ts
        const delay = error ? Math.min(60_000, 3 * 2 ** failures) : 0;
        failures = error ? failures + 1 : 0;
        setTimeout(() => { pollRef.current = null; void poll(); }, delay);
```

**Test** — `ui.frontend/src/test/hooks.test.ts` (new case): a `fetchJobs` that never resolves must not leave
`pollRef` set after `REQUEST_TIMEOUT_MS`; use fake timers and assert the second tick fires.

**Verify**: `npm --prefix ui.frontend run test -- hooks` → pass.

**Commit**: `fix(ui): time out and back off the poll loop`

---

## 3. Phase 2 — P0 security

### Task 2.1 — SEC-01: topic-scope redrive and schedule cancel

**File** — `core/.../api/support/ApiSupport.java`, next to `consoleUrl`:

```java
    /**
     * The topic decision every write must make. {@code JobActionPolicy} makes it for job actions;
     * redrive and schedule cancel reach Sling through their own paths and were the two gates that
     * forgot, so an operator scoped to {@code com/payments} could act on {@code com/hr}.
     */
    public static void requireTopic(JobDtos.Capabilities capabilities, String topic) {
        if (capabilities == null
                || !TopicPolicy.allows(capabilities.topicPrefixes(), topic)) {
            throw new ApiException(403, "TOPIC_NOT_PERMITTED",
                    "This job is outside the topics your role may operate on.");
        }
    }
```

**File** — `core/.../api/servlet/QuarantineServlet.java`: in `doPost`, after the record is loaded and
before the `INTENT` row (`:148`), add `ApiSupport.requireTopic(capabilities, record.topic());`.

**File** — `core/.../api/servlet/ScheduledServlet.java`: in `doDelete`, after the schedule node is resolved
and before the `INTENT` row, add `ApiSupport.requireTopic(capabilities, scheduleTopic);` where
`scheduleTopic` is the node's `slingevent:topic` (already read for the cancel audit metadata — reuse it).

**Tests** — `QuarantineServletAemContextTest`, `ScheduledServletAemContextTest`:

```java
@Test
void anOperatorScopedToAnotherTopicCannotRedrive() {
    when(console.capabilities(any())).thenReturn(new JobDtos.Capabilities(
            "operator", true, true, true, false, true, false, false, false, true,
            List.of("com/payments/")));
    var response = invoke("POST", Map.of("id", "hr-1"), Map.of("reason", "retry"));
    assertEquals(403, response.getStatus());
    assertEquals("TOPIC_NOT_PERMITTED", errorCode(response));
    verify(quarantine, never()).redrive(any(), any());
}
```

(Confirm the `Capabilities` constructor's topic-prefix position before writing; it is the trailing
`List<String>` in `JobDtos.Capabilities`.)

**Verify**: `mvn -B -ntp -o -pl core test -Dtest='QuarantineServlet*,ScheduledServlet*'` → all pass.

**Commit**: `fix(security)!: enforce topic scope on redrive and schedule cancel`

Existing behaviour changes for scoped operators — note it in `CHANGELOG.md` under Unreleased → Changed.

---

### Task 2.2 — SEC-02: scope reads to the caller's topics

**File** — `core/.../service/JobQueryServiceImpl.java`, in the row sweep next to `matchesSearch` (:1051):

```java
                    && TopicPolicy.allows(query.capabilities().topicPrefixes(), job.getTopic())
                    && matchesSearch(redacted(job), query.search())
```

Thread the capability through `JobQuery` if it is not already there (`:931` uses
`capabilities.topicPrefixes()` inside `cacheKey`, so the value is available on that path).

Same predicate in `stats(...)` and in the CSV export path, so counts and exports cannot show a team
another team's topics.

**Tests** — `JobQueryServiceImplTest`:

```java
@Test
void aViewerScopedToPaymentsNeverSeesAnHrJob() {
    // capabilities with topicPrefixes [com/payments/] over a list of one hr and one payments job
    assertEquals(List.of("payments-1"), ids(result));
}
```

**Verify**: `mvn -B -ntp -o -pl core test -Dtest='JobQueryServiceImpl*'` → pass.

**Docs**: `docs/topic-permissions.md` — add "reads are scoped too; a viewer with prefixes sees only those
topics in the list, the counts and the export".

**Commit**: `fix(security)!: scope job reads to the caller's topic prefixes`

Risk: an instance that configured `topicPrefixes` expecting write-only scoping will now hide rows. That is
the intent of the finding; call it out in the PR body and CHANGELOG.

---

### Task 2.3 — SEC-06: mock mode only in a dev build

**File** — `ui.frontend/src/api/client.ts:83`:

```ts
/** `?mock` is a development affordance. In a production bundle the branch disappears. */
const mockMode = import.meta.env.DEV
  && new URLSearchParams(window.location.search).has('mock');
```

**Test** — `ui.frontend/src/test/apiClient.test.ts`: keep the existing mock tests (vitest sets `DEV`) and add

```ts
it('does not read ?mock when the build is not a dev build', () => {
  expect(isMockMode('?mock=1', false)).toBe(false);
});
```

with a pure helper `export const isMockMode = (search: string, dev: boolean) => dev && new URLSearchParams(search).has('mock');`
that `mockMode` calls.

**Verify**

```bash
npm --prefix ui.frontend run build 2>&1 | tail -3
grep -c "mockMode" ui.apps/src/main/content/jcr_root/apps/aem-job-manager/clientlibs/jobmanager-dashboard/js/app.js
# expected: 0 (after `mvn -pl ui.frontend,ui.apps install`), and the ?mock=1 console now serves real API calls
```

**Commit**: `fix(ui): compile ?mock out of production bundles`

---

### Task 2.4 — SEC-07: never redrive a record whose properties were redacted

**File** — `core/.../service/QuarantineServiceImpl.java:306-310`:

```java
    public JobDtos.RedriveResponse redrive(String id, String actor) {
        JobDtos.QuarantineRecord record = read(id);
        if (record.propertiesOmitted()) {
            // The stored snapshot is redacted (secrets replaced, primitives stringified). Redriving it
            // would run the handler against different values than the original job, which is how a
            // "retry" silently changes behaviour.
            return new JobDtos.RedriveResponse(id, null, record.topic(), "REFUSED",
                    "This record was stored with redacted or omitted properties, so it cannot be "
                            + "redriven faithfully. Re-run the source pipeline instead.");
        }
```

If `propertiesOmitted()` does not exist on the DTO, add it (`JobDtos.QuarantineRecord`) — the capture path
already writes `propertiesOmitted` at `:174`.

**Test**: `QuarantineServiceImplTest` — a record with `propertiesOmitted: true` returns `REFUSED` and
`jobManager.createJob` is never called.

**Verify**: `mvn -B -ntp -o -pl core test -Dtest='QuarantineServiceImpl*'` → pass.

**Commit**: `fix(quarantine): refuse to redrive a record whose properties were redacted`

---

### Task 2.5 — SEC-08: fail-closed redrive INTENT + a reaper for abandoned batches

**File** — `core/.../api/servlet/QuarantineServlet.java:148-151`:

```java
            boolean intent = record(request, context, capabilities, "REDRIVE", record.jobId(),
                    record.topic(), "INTENT", "Redrive accepted for execution.", started, metadata);
            if (!intent) {
                throw new ApiException(503, "AUDIT_UNAVAILABLE",
                        "The audit trail is unavailable, so nothing was redriven.");
            }
```

**File** — `core/.../service/BulkRecoveryServiceImpl.java`: in `purgeOlderThan`, before deleting, mark
abandoned batches:

```java
    private static final long ABANDONED_AFTER_MS = 2 * 3_600_000L;

    // A batch whose pod recycled stays RUNNING with the last counts it reached (see the class
    // comment). Nothing can resume it, so after two hours without an update it is reported as
    // ABANDONED instead of looking like work in progress forever.
```

then, for each child whose `status` is `RUNNING` and `updated < now - ABANDONED_AFTER_MS`, set
`status=ABANDONED`, `message="The pod running this batch recycled; the remaining jobs were not attempted."`,
`updated=now`.

**Tests**: `BulkRecoveryServiceImplBranchesTest` — a RUNNING record with an old `updated` becomes
`ABANDONED`; a fresh RUNNING record is untouched.

**Do not** implement SEC-08b/08c (reason handling and per-topic cancel) — they are already correct (§1).

**Verify**: `mvn -B -ntp -o -pl core test -Dtest='BulkRecovery*,Quarantine*'` → pass.

**Commit**: `fix(bulk): fail closed on the redrive intent and reap abandoned batches`

---

## 4. Phase 3 — P1 hardening (one commit each, any order)

| Task | File(s) | Change | Test |
| --- | --- | --- | --- |
| 3.1 SEC-03 | `security/Identity.java` | cap each header at 200 chars and strip `\p{Cntrl}` before use; ship `blockWritesWhileImpersonating: true` in `ui.config/.../config.author/...JobManagerConfig.cfg.json` (annotation default stays `false`) and document the CDN header-strip requirement in `SECURITY.md` | `IdentityTest`: a 5000-char header and a `\r\n` header are truncated/cleaned |
| 3.2 SEC-04 | `service/ReadinessServiceImpl.java` | new check `ticketPattern()`: `WARN` when `settings.elevationTicketPatternRaw()` is configured but does not compile, message names the length only | `ReadinessServiceImplTest`: invalid `^(INC` → WARN |
| 3.3 SEC-13 | `service/JobQueryServiceImpl.java:671-682` | match against `JobMapper.redactText(job.getResultMessage())` and the redacted property names | `JobQueryServiceImplTest`: searching for a token's prefix finds nothing |
| 3.4 SEC-10 | `audit/AuditServiceImpl.java:210-212, 236-238` | `throw new ApiException(503, "AUDIT_UNAVAILABLE", …)` for a null resolver and for the catch; keep the empty page for a genuinely empty range | servlet test: store failure → 503 |
| 3.5 SEC-12 | `audit/AuditDates.java:27-28` | `ZoneId.of("UTC")`; document in `docs/audit-trail.md` that day buckets are UTC and that existing local-zone buckets stay readable by their own path | `AuditDatesTest`: a fixed instant maps to the same day regardless of `TZ` |
| 3.6 SEC-16 | `api/support/ApiSupport.java:205-224` | drop the `Host` fallback: return `null` when `relayConsoleUrl` is blank, and add a readiness `WARN` when `relayEnabled && relayConsoleUrl.isBlank()`; callers already accept a null link | `ApiSupportTest`: no header → null link |
| 3.7 FE-01 | `components/ConfirmDialog.tsx:61-68` | `busyRef` + `if (busyRef.current) return;` before `onCancelRef.current()` | `confirmDialog.test.tsx`: Escape while `busy` leaves the dialog open |
| 3.8 FE-02 | `lib/storage.ts` + `App.tsx:70,73,113,117` | add `readRaw(key)` / `writeRaw(key, value)` (bare values, no envelope) and use them for theme + refresh | `consoleState.test.ts`: throwing `getItem` still renders |
| 3.9 FE-09 | `components/JobsPage.tsx:886` | `localDateTimeInput(Date.now() + 60_000)` — a helper that formats `YYYY-MM-DDTHH:mm` from local parts | unit test in `lib/time.test.ts` with a fixed instant |
| 3.10 FE-15 | `components/Topbar.tsx` | user menu: role badge, `meta.userId`, impersonation banner when `meta.identity.impersonator` is set, **Sign out** → `/libs/granite/core/content/login.html?logout=true&resource=/apps/aem-job-manager/content/dashboard.html` | `shell.test.tsx`: menu opens, contains Sign out |
| 3.11 BLD-01 | `.github/workflows/release.yml:44,50,57,89,114,129` | pin to the SHAs `sonarcloud.yml` already uses; resolve `actions/setup-node` with `git ls-remote https://github.com/actions/setup-node 'refs/tags/v4*'` and pin that commit | `grep -c "@v4" .github/workflows/release.yml` → `0` |
| 3.12 BLD-02 | `.github/dependabot.yml` (new) + `release.yml` frontend gate | weekly `github-actions`, `npm` (`ui.frontend`), `maven` updates; add `npm audit --audit-level=high` after `npm ci` | `gh workflow view` shows the job; dependabot file validates with `yamllint` |

FE-15 needs the meta fields to exist — check `MetaModel` for `identity.impersonator`; if absent, add it
alongside the existing elevation block rather than inventing a second shape.

---

## 5. Phase 4 — Repository cleanup (decisions first, then mechanical)

**Mechanical, no judgement needed** (one commit):

```bash
git rm --cached -r .hermes                      # agent scratch plans, tracked by accident
git rm --cached .vscode/.checkmarxDevAssistIgnored
git rm --cached 'ui.frontend/e2e/visual.spec.ts-snapshots/*-chromium-darwin.png'
git rm -r reference archetype.properties IDEA.md # untracked stubs / old checkout
printf '\n.hermes/\n.vscode/.checkmarxDevAssistIgnored\nui.frontend/e2e/visual.spec.ts-snapshots/**/*-chromium-darwin.png\n' >> .gitignore
```

`mvn -o -B -ntp clean install` must still pass (none of these is a Maven input). Verify with
`git ls-files | grep -c '^\.hermes/'` → `0`.

**Needs the owner's decision** (do not do unasked):

| Item | Recommendation |
| --- | --- |
| `dispatcher/` module | **Keep.** It is a standard AEMaaCS module and the deploy pipeline expects the archetype shape; deleting it means editing `pom.xml:46` *and* `AGENTS.md`'s module list. The audit's "author-only, so remove it" is true of the runtime, not of the package layout. |
| `ui.apps/.../clientlibs/jobmanager-dashboard/{app.js,app.css}` | **Untrack only after** confirming `ui.frontend` builds before `ui.apps` in the reactor (it does: `pom.xml:41` precedes `:44`). Then add to `.gitignore`. |
| `site/`, `docs/website-assets/`, `docs/website-brief.md` | **Leave.** They belong to `deploy-site.yml`, a separate concern; moving them to another repo is a project decision, not a defect. |
| `docs/plans/`, `docs/reviews/`, `docs/release-drills/` | **Merge into `docs/archive/`** — cheap, and it keeps `docs/` to live documentation. |
| `docs/diagrams/` duplicate exports | **Keep one export format** (`.drawio` + SVG; drop the PNGs) — ~3 MB. |

---

## 6. Validation gate (after the last task)

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o clean install                 # BUILD SUCCESS
export PATH="/opt/homebrew/opt/node@22/bin:$PATH"
npm --prefix ui.frontend run typecheck       # no output
npm --prefix ui.frontend run test            # Tests 605+ passed
```

Then, on the PR:

1. `gh pr create --base main --head feat/enterprise-audit-fixes` with the §1 table as the body — it is the
   evidence trail, including the three claims that did not hold.
2. Wait for `Build and analyze` + `SonarCloud Code Analysis`. The PR is the gate.
3. **Do not merge.** The owner merges.

---

## 7. Risks and open questions

- **SEC-02 is a behaviour change** (`!` commit). Any instance that configured `topicPrefixes` for write
  scoping will start hiding rows from viewers. It is what the finding asks for; the PR body must say so.
- **SEC-06 removes `?mock` from production**, which is also how the console is demoed. If demos matter,
  gate it behind a build-time flag (`VITE_MOCK=1`) instead of deleting the branch.
- **SEC-12 changes day boundaries.** Existing buckets were written under the pod's local zone; their paths
  stay readable, but a record at 23:30 local may appear under the previous UTC day in the archive view.
  Document it; no migration.
- **SEC-01 + SEC-02 together** mean a scoped operator can no longer see, let alone act on, another team's
  topic. That is the point, but it needs a release note.
- **BUG-01's determinism** depends on `pending.requestId` surviving a dialog reopen — it is minted when the
  dialog opens (`JobsPage.tsx:407`), so a retry after closing the dialog is a new action, not a replay.
- **Open question for the owner**: SEC-03's `blockWritesWhileImpersonating` default — safest is `true` in
  the shipped config only (planned), because flipping the annotation default changes behaviour for every
  existing `.cfg.json` that relies on the current `false`.
