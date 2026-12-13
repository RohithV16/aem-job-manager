# Enterprise hardening: cut the overkill, close the six gaps

## Goal

Turn the review's ten findings into ten shippable phases: remove four pieces of machinery that
buy nothing in AEMaaCS (audit hash chain, motion toggle, second outbound pipeline, in-AEM edge
probe) and add the six things enterprise operators actually need (per-user elevation, shareable
views, topic-scoped RBAC, orphan-job visibility, property redaction, throttled bulk recovery) —
with notifications consolidated onto **one** relay configured in OSGi for Slack and Teams only,
where **email is the default channel**.

## Decisions already made (do not re-litigate)

1. **Scope**: all ten review items ship. Ordering below is dependency order, not priority order.
2. **Notifications** (review cut #3): there is exactly **one** outbound pipeline — `ChatOpsRelay`.
   - `WebhookAuditSink` and the `webhook` audit sink are **deleted**. SIEM forwarding is
     `LoggerAuditSink` NDJSON + the platform's log forwarder. That is the "structured logs" option.
   - OSGi config holds **only** two webhook URLs: `relaySlackWebhookUrl`, `relayTeamsWebhookUrl`.
     No `AJM_RELAY_*` environment-variable indirection.
   - `relayEnabled` defaults to **true**; **email is the default channel**, Slack/Teams are opt-in
     by filling in their URL. Existing `relayEmailRecipients` is the recipient list.
3. **No commits.** This checkout already carries uncommitted work and the owner controls commits.
   Every phase ends with a **checkpoint** (commands + expected output), never `git commit`. If the
   owner later asks for commits, one commit per phase with the phase title as the message.

## Current context / assumptions

- AEM as a Cloud Service project, Java 21, Maven multi-module: `core`, `ui.apps`, `ui.apps.structure`,
  `ui.config`, `all`, `ui.frontend` (React 19 + Vite + Vitest, built into the
  `jobmanager-dashboard` clientlib by `npm run build`).
- `core` is an OSGi bundle: DS components, Sling Models exporters for reads, `ApiServlet`
  subclasses bound to `sling.servlet.resourceTypes` for writes, JUnit 5 + wcm.io AEM Mocks.
- API resource types live in `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/ApiResources.java`.
- OSGi configuration is `@ObjectClassDefinition JobManagerConfig` +
  `JobManagerSettings` (a `@Component(configurationPid = ...)` holder that is injected everywhere).
  Shipped values: `ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json`.
  **Author-only on purpose** — this console is author-tier only; do not add a `config/` (publish) copy.
- Repository paths and service users: `ui.config/.../osgiconfig/config/org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`.
- `ui.apps/.../clientlibs/jobmanager-dashboard/js/app.js` and `css/app.css` are **generated** by
  `npm --prefix ui.frontend run build`. Never hand-edit them.
- Java 21 is not on `PATH` on this machine. Every Maven command needs:
  ```bash
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21
  export PATH="$JAVA_HOME/bin:$PATH"
  ```
- `~/.m2` is warm, so `-o` (offline) works. Use it; it fails fast if a dependency is genuinely missing.

## Architecture / approach

Three rules keep ten phases from becoming ten styles:

1. **One decision point per behaviour.** Write authorization already funnels through
   `JobActionPolicy`; topic scope joins it there as another reason code, never as a second check in
   the servlet. Notification transports are already funnelled through `ChatOpsRelay`; the OSGi URLs
   replace the env indirection inside it, not beside it.
2. **Cuts delete the whole vertical.** A removed feature loses its service, its servlets, its
   resource-type constants, its DTOs, its UI, its tests and its docs in the same phase. Leaving a
   dead endpoint is worse than leaving the feature.
3. **Server owns policy, browser owns presentation.** Shared views, bulk recovery and orphan
   detection are server-side stores/decisions with the SPA as a client; nothing new is inferred in
   the browser from `localStorage`.

## Repository orientation (read this first)

| Path | What it is |
|---|---|
| `core/src/main/java/io/github/rohithv16/aem/jobmanager/config/` | OSGi `@ObjectClassDefinition` + `JobManagerSettings` holder |
| `.../security/` | `Role`, `RoleResolver`, `ElevationService` |
| `.../service/` | write side (`JobControlServiceImpl`), JCR stores, scheduled tasks, health |
| `.../audit/` | audit store, sinks, retention |
| `.../relay/ChatOpsRelayImpl.java` | the single outbound notification pipeline |
| `.../api/ApiResources.java` | resource types for every endpoint |
| `.../api/servlet/` | write endpoints |
| `.../api/model/` | read endpoints (Sling Model exporters) |
| `.../api/support/JobActionPolicy.java` | the single write-authorization decision |
| `.../util/JobMapper.java` | Sling `Job` → DTO, redaction helpers |
| `.../model/JobDtos.java` | every wire record |
| `core/src/test/java/...` | mirrors the same packages |
| `ui.frontend/src/lib/` | pure, unit-tested helpers (route, views, motion, urlState) |
| `ui.frontend/src/components/` | React views |
| `ui.config/.../osgiconfig/config.author/` | the shipped OSGi config |
| `docs/` | `operations.md`, `api.md`, `console-state.md`, `architecture.md` |

### Verification shorthand (used by every task below)

- **VJ `<Class>`** — one Java test class:
  ```bash
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
  mvn -B -ntp -o -pl core test -Dtest=<Class>
  ```
  Expected: `BUILD SUCCESS` and `Tests run: <n>, Failures: 0, Errors: 0, Skipped: 0`.
- **VU `<file>`** — one frontend test file:
  ```bash
  npm --prefix ui.frontend run test -- <file>
  ```
  Expected: `Test Files  1 passed (1)` and `Tests  <n> passed (<n>)`.
- **VT** — typecheck: `npm --prefix ui.frontend run typecheck` → exit 0, no output.
- **VB** — bundle builds: `mvn -B -ntp -o -q -DskipTests install` → `BUILD SUCCESS`.
- **VG `<pattern>`** — no stale references: `grep -rn "<pattern>" core ui.frontend docs ui.config`
  → no output.

---

# Phase 0 — Baseline

**T0.1** Confirm the tree is green before touching anything.
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test
npm --prefix ui.frontend run typecheck && npm --prefix ui.frontend run test
```
Expected: `BUILD SUCCESS`; `Test Files  … passed`; no typecheck output.
If not green, stop and report — do not fix unrelated failures inside this plan.

**T0.2** Note the current uncommitted state so you can attribute your own changes:
```bash
git status --short > /tmp/ajm-baseline.txt && wc -l /tmp/ajm-baseline.txt
```
Expected: a number (27-ish). Never `git add` or `git commit`.

---

# Phase 1 — Cut #1: delete the audit hash chain, seals, legal holds and purge receipts

**Why**: JCR is not WORM; an in-repo SHA-256 chain does not satisfy an auditor that already forwards
logs to Splunk/Sentinel. Keep: append-only audit store, `LoggerAuditSink` NDJSON, retention purge.
Delete: `AuditChain`, seals, `AuditKeyService`, legal holds, purge receipts, `/auditverify`,
`/hold`, related UI.

**T1.1** Write down the target surface of `AuditService`.
Edit `core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/AuditService.java` to exactly:

```java
public interface AuditService {

    String BASE_PATH = "/var/aem-job-manager/audit";

    boolean record(AuditEvent event);

    JobDtos.AuditPage query(AuditQuery query);

    /** Deletes expired day buckets. */
    JobDtos.PurgeOutcome purge(int olderThanDays, String actor);

    default int purge(int olderThanDays) {
        return purge(olderThanDays, "system").buckets();
    }

    long count();

    /** Newest audit timestamp per user, over at most {@code maxDays} day buckets. */
    java.util.Map<String, Long> lastActivity(Set<String> userIds, int maxDays);
}
```
Delete `RECEIPT_PATH`, `verify`, `seal`, `sealOf`, `receipts`, `headHash`, and the F7.2/F7.3
javadoc blocks.

**T1.2** Delete the chain/hold/receipt implementation files:
```bash
git rm -q core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/AuditChain.java \
         core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/AuditKeyService.java \
         core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/LegalHold.java \
         core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/LegalHoldService.java \
         core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/LegalHoldServiceImpl.java \
         core/src/main/java/io/github/rohithv16/aem/jobmanager/api/servlet/AuditVerifyServlet.java \
         core/src/main/java/io/github/rohithv16/aem/jobmanager/api/servlet/HoldServlet.java
```
(`git rm` only stages the deletion in the index — it does **not** commit. If the owner objects to
staging, use `rm` instead and say so.)

**T1.3** Rewrite `AuditServiceImpl.record()` as a plain append: one commit, one child node under the
day bucket, no `prevHash`/`recordHash`, no `_chain` head, no retry loop over chain conflicts.

The real helpers already in that file are `auditResolver()`, `retentionResolver()`, `dayPath(LocalDate)`,
`ensurePath(ResourceResolver, String)`, `put(Map, String, String)`, `limit(String)`,
`isConflict(Throwable)` and `map(Resource)`. **Keep** them (`isConflict` becomes unused — delete it
with the retry loop).

Collapse `writeJcr` + `writeJcrOnce` into a single `writeJcr`, keeping the property body exactly as it
is today apart from the four chain lines and `keyId`:

```java
private boolean writeJcr(AuditEvent event) {
    ResourceResolver resolver = auditResolver();
    if (resolver == null) {
        LOG.warn("Audit record dropped because the audit service resolver is unavailable: {}",
                event.action());
        return false;
    }
    try {
        long created = event.created() > 0 ? event.created() : System.currentTimeMillis();
        LocalDate day = Instant.ofEpochMilli(created).atZone(ZoneId.systemDefault()).toLocalDate();
        Resource bucket = ensurePath(resolver, dayPath(day));
        Map<String, String> metadata = event.metadata() == null ? Map.of() : event.metadata();
        String name = String.format("%013d-%s", created, UUID.randomUUID());
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(JcrConstants.JCR_PRIMARYTYPE, JcrConstants.NT_UNSTRUCTURED);
        properties.put("schemaVersion", (long) SCHEMA_VERSION);
        properties.put("created", Date.from(Instant.ofEpochMilli(created)));
        put(properties, "action", event.action());
        put(properties, "actor", event.actor());
        put(properties, "role", event.role());
        put(properties, "jobId", event.jobId());
        put(properties, "topic", event.topic());
        put(properties, "outcome", event.outcome());
        put(properties, "message", event.message());
        put(properties, "remoteIp", event.remoteIp());
        put(properties, "userAgent", event.userAgent());
        properties.put("durationMs", Math.max(0, event.durationMs()));
        put(properties, "authenticatedAs", metadata.get("authenticatedAs"));
        put(properties, "effectiveUser", metadata.get("effectiveUser"));
        if (!metadata.isEmpty()) {
            properties.put("metadata", Json.MAPPER.writeValueAsString(metadata));
            String requestId = metadata.get("requestId");
            if (requestId != null && !requestId.isBlank()) {
                properties.put("requestId", limit(requestId));
            }
        }
        resolver.create(bucket, name, properties);
        resolver.commit();
        return true;
    } catch (Exception exception) {
        resolver.revert();
        LOG.warn("Unable to write audit event {}", event.action(), exception);
        return false;
    } finally {
        resolver.close();
    }
}
```
Then delete every other member that becomes unreferenced: `CHAIN_NODE`, `SEAL_NODE`, `CHAIN_LOCK`,
`MAX_CHAIN_ATTEMPTS`, `writeJcrOnce`, `isConflict`, `ChainState`, `chainState`, `advanceChain`,
`seal`, `sealOf`, `verify`, `verifyReport`, `AuditBreak`, `mapSeal`, `rows`, `row`,
`receipts`, `writeReceipt`, `mapReceipt`, `headHash`, `keyId`, `productionKey`, `keyBytes`,
`recordHoldBlocked`, and the `@Reference LegalHoldService holds` field. Keep `SCHEMA_VERSION` and
bump it to `3` so a reader can tell chain-era rows from these.

**T1.4** In `purge(...)`, remove the hold refusal and the receipt write; it becomes "delete every day
bucket whose date is older than the cutoff". Shrink the DTO to:
```java
public record PurgeOutcome(int buckets, long records, int failed) {
}
```
and update every constructor call site (there are five in `AuditServiceImpl`, plus
`audit/AuditRetentionTask.java:~49`, `api/servlet/AuditPurgeServlet.java`, `ui.frontend/src/api/types.ts`,
`ui.frontend/src/api/mock.ts` and the tests `AuditJobsAndSinkTest`, `WriteServletsAemContextTest`,
`AuditServiceImplErrorPathsTest`, `AuditStoreBehaviourTest`). Also delete `JobDtos.AuditVerify`,
`JobDtos.AuditRecord`'s chain fields (`prevHash`, `recordHash`, `keyId`), `JobDtos.Seal`,
`JobDtos.PurgeReceipt`, `JobDtos.LegalHold`, `JobDtos.HoldRequest`, and the `purge` branches that
tested holds.

**T1.5** Remove the endpoints: delete `AUDIT_VERIFY` and `HOLD` from
`core/src/main/java/io/github/rohithv16/aem/jobmanager/api/ApiResources.java`, and strip the
verify/hold sections from `api/model/AuditModel.java` and `api/model/DiagnosticsModel.java`.
Leave `AUDIT` and `ATTESTATION` alone.

**T1.6** Config and repoinit cleanup:
- `config/JobManagerConfig.java`: delete `auditKeySecret()`.
- `config/JobManagerSettings.java`: delete the `auditKeySecret` field, its `activate` assignment,
  its accessor and `keyId`.
- `ui.config/.../org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`:
  delete the `receipts` and `holds` `create path` lines and every ACL clause naming those two paths.
  Keep `/var/aem-job-manager/audit` and the `retention` service user (purge still needs it).
- `ui.config/.../config.author/...JobManagerConfig.cfg.json`: delete `"auditKeySecret"`.

**T1.7** Delete the tests that covered the removed code:
```bash
rm core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/AuditChainTest.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/PurgeReceiptTest.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/LegalHoldTest.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/LegalHoldServiceImplTest.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/AuditKeyServiceTest.java
```
Then fix the survivors: `AuditStoreBehaviourTest`, `AuditQueryTest`, `AuditServiceImplTest`,
`AuditServiceImplErrorPathsTest`, `AuditJobsAndSinkTest`, `WriteServletsAemContextTest`.

**T1.8** Add one regression test that pins the new contract, in
`core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/AuditStoreBehaviourTest.java`
(use the resolver helper that class already has — do not create a new one):

```java
@Test
void recordsCarryNoChainProperties() throws Exception {
    AuditEvent event = new AuditEvent("ACTION", "alice", "admin", "job-1", "com/acme/x",
            "OK", "done", null, null, 0, Map.of(), System.currentTimeMillis());
    assertTrue(service.record(event));

    LocalDate day = Instant.ofEpochMilli(event.created()).atZone(AuditDates.zone()).toLocalDate();
    String path = AuditService.BASE_PATH + "/" + day.getYear()
            + "/" + String.format("%02d", day.getMonthValue())
            + "/" + String.format("%02d", day.getDayOfMonth());
    Resource bucket = resolver.getResource(path);
    assertNotNull(bucket, "the day bucket must exist");
    for (Resource record : bucket.getChildren()) {
        ValueMap values = record.getValueMap();
        assertFalse(values.containsKey("prevHash"), "no chain predecessor");
        assertFalse(values.containsKey("recordHash"), "no chain hash");
        assertFalse(values.containsKey("keyId"), "no chain key");
    }
}
```
`AuditDates` exposes only `zone()` and `today()` — the year/month/day path above mirrors
`AuditServiceImpl.dayPath(...)`, which is private on purpose.

**T1.9** Frontend removal:
- `ui.frontend/src/api/types.ts`: delete `AuditVerify`, `Seal`, `PurgeReceipt`, `LegalHold` types.
- `ui.frontend/src/api/client.ts`: delete `verifyAudit`, `sealAudit`, `listReceipts`,
  `listHolds`, `createHold`, `releaseHold`.
- `ui.frontend/src/api/mock.ts`: delete the matching handlers and fixtures.
- `ui.frontend/src/components/AuditView.tsx`: delete the Verify/Seal controls and the receipts/holds
  panels; keep the table, filters and CSV export.
- `ui.frontend/src/components/AdminView.tsx`: delete the legal-hold block.
- Tests: `src/test/aboutAudit.test.tsx`, `src/test/adminView.test.tsx` (if present) — delete the
  assertions for removed controls.

**Checkpoint P1**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test
npm --prefix ui.frontend run typecheck && npm --prefix ui.frontend run test
grep -rn "AuditChain\|LegalHold\|PurgeReceipt\|auditverify\|AUDIT_VERIFY" core ui.frontend docs ui.config
```
Expected: `BUILD SUCCESS`; all frontend tests pass; the grep prints nothing.

---

# Phase 2 — Cut #2: delete the three-way motion toggle

**Why**: an ops console should not spend topbar space on an animation preference. Honour
`prefers-reduced-motion` automatically and be done.

**T2.1** Shrink `ui.frontend/src/lib/motion.ts`. Keep: `MotionLevel`, `MOTION_BUDGET_MS`,
`AFFORDANCE_TOKENS`, `assertMotionBudget`, `MOTION_MS`, `STATE_PULSE_MS`, `canAnimate`,
`resolvedMotionFromDom`, `osPrefersReducedMotion`, `useOsReducedMotion`. Replace the preference
machinery with:

```ts
export type MotionLevel = 'full' | 'off';

/** The console has one motion policy: follow the OS. */
export function resolveEffectiveMotion(osReduce: boolean): MotionLevel {
  return osReduce ? 'off' : 'full';
}

export function useMotionPreference(): { effective: MotionLevel; osReduce: boolean } {
  const osReduce = useOsReducedMotion();
  return { effective: resolveEffectiveMotion(osReduce), osReduce };
}
```
Delete: `MOTION_LEVELS`, `DEFAULT_MOTION`, `MOTION_PARAM`, `MotionSource`, `RequestedMotion`,
`isMotionLevel` (or narrow it to the two values), `motionStorageKey`, `readMotionParam`,
`readStoredMotion`, `readGlobalMotion`, `writeGlobalMotion`, `writeStoredMotion`,
`writeMotionParam`, `resolveRequestedMotion`, and the `MotionPreference` interface.

**T2.2** `ui.frontend/src/lib/storage.ts`: delete `MOTION_KEY` and its default. `route.ts`: delete
the `MOTION_PARAM` import and the `adoptStoredState` block that adopts `?motion=`.

**T2.3** `ui.frontend/src/components/Topbar.tsx`: delete the `MOTION_LABELS` constant, the Motion
row (`<span className="ajm-prefs__label">Motion</span> …`), the `motion`, `motionOsOverride`,
`onMotion` props from the interface and the destructuring, and the `MOTION_LEVELS` import.
The prefs popover keeps theme + refresh cadence only.

**T2.4** `ui.frontend/src/App.tsx`: replace `const motion = useMotionPreference(instanceId)` with
`const { effective: motion } = useMotionPreference()`, delete the three `motion:*` command-palette
entries, and pass `motion` only where `data-motion` / `LoadingScreen` needs the level.
Update `CommandPalette` props if it declared a motion group.

**T2.5** `ui.frontend/src/styles.css`: keep the `[data-motion="off"]` rules; delete every
`[data-motion="subtle"]` block (no level produces `subtle` any more).

**T2.6** Tests: rewrite `ui.frontend/src/test/motion.test.tsx` (or `motion.test.ts`) to assert
`resolveEffectiveMotion(false) === 'full'` and `resolveEffectiveMotion(true) === 'off'`; delete the
tests for storage, URL param and the three-way control. Fix `src/test/shell.test.tsx` and
`src/test/appShell.test.tsx` where they render `<Topbar … motion=…>`.

**Checkpoint P2**
```bash
npm --prefix ui.frontend run typecheck && npm --prefix ui.frontend run test
grep -rn "MOTION_LEVELS\|onMotion\|motionOsOverride\|?motion=" ui.frontend/src
```
Expected: typecheck clean, tests pass, grep prints nothing.

---

# Phase 3 — Cut #3: one notification pipeline, OSGi-configured Slack + Teams, email by default

**Why**: two async outbound systems (`WebhookAuditSink` + `ChatOpsRelay`) is one too many, and an
env-var indirection for webhook URLs is invisible in the OSGi console. End state: `ChatOpsRelay` is
the only outbound pipeline; Slack and Teams URLs are OSGi properties; notifications are on by
default and **email is the default channel**.

**T3.1** Add the two config properties and flip the default. In
`core/src/main/java/io/github/rohithv16/aem/jobmanager/config/JobManagerConfig.java`, replace the
`relayEnabled` / `relayEmailRecipients` block with:

```java
@AttributeDefinition(
        name = "Outbound notifications enabled",
        description = "Notify after a successful write. On by default. Email is the default "
                + "channel (set recipients below); Slack and Teams are used only when their "
                + "webhook URL is set.",
        type = AttributeType.BOOLEAN
)
boolean relayEnabled() default true;

@AttributeDefinition(
        name = "Slack webhook URL",
        description = "Slack incoming-webhook URL. Supports the $[secret:NAME] placeholder. "
                + "Empty disables the Slack transport."
)
String relaySlackWebhookUrl() default "";

@AttributeDefinition(
        name = "Teams webhook URL",
        description = "Microsoft Teams Workflows (Power Automate) URL. Supports the "
                + "$[secret:NAME] placeholder. Empty disables the Teams transport."
)
String relayTeamsWebhookUrl() default "";

@AttributeDefinition(
        name = "Email recipients",
        description = "Addresses that receive write summaries through the Day CQ Mail Service. "
                + "This is the default notification channel.",
        type = AttributeType.STRING
)
String[] relayEmailRecipients() default {};

@AttributeDefinition(
        name = "Console URL for notification links",
        description = "Absolute URL of the console used in notification links. Derived from the request when empty.",
        type = AttributeType.STRING
)
String relayConsoleUrl() default "";
```

**T3.2** `core/src/main/java/io/github/rohithv16/aem/jobmanager/config/JobManagerSettings.java`:
replace the two `*WebhookEnv` fields with:

```java
private volatile String relaySlackWebhookUrl = "";
private volatile String relayTeamsWebhookUrl = "";
```
assign in `activate(...)`:
```java
relaySlackWebhookUrl = trim(config.relaySlackWebhookUrl());
relayTeamsWebhookUrl = trim(config.relayTeamsWebhookUrl());
```
and expose `relaySlackWebhookUrl()` / `relayTeamsWebhookUrl()`. Delete
`relaySlackWebhookEnv()` / `relayTeamsWebhookEnv()`.

**T3.3** `core/src/main/java/io/github/rohithv16/aem/jobmanager/relay/ChatOpsRelayImpl.java`:
- `targets()` becomes:
  ```java
  private Targets targets() {
      return new Targets(webhook(settings.relaySlackWebhookUrl(), "Slack"),
              webhook(settings.relayTeamsWebhookUrl(), "Teams"),
              settings.relayEmailRecipients());
  }
  ```
- Replace `webhook(String variable, String name)` / `resolve(String)` with one validator:
  ```java
  /** A configured URL, or null when it is empty, an unresolved placeholder, or not HTTPS. */
  private String webhook(String url, String name) {
      String value = url == null ? "" : url.trim();
      if (value.isEmpty() || value.startsWith("$[")) {
          return null;
      }
      try {
          URI uri = URI.create(value);
          if ("https".equalsIgnoreCase(uri.getScheme())) {
              return value;
          }
          String host = uri.getHost();
          if ("http".equalsIgnoreCase(uri.getScheme())
                  && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host))) {
              return value;
          }
      } catch (IllegalArgumentException exception) {
          // Fall through to the warning.
      }
      LOG.warn("AEM Job Manager: the {} webhook URL must be HTTPS; the transport is disabled.", name);
      return null;
  }
  ```
  and a warn-free twin `webhook(String url, String name, boolean warn)` for `status()` (it probes on
  every meta read).
- Delete `bundleContext`, `@Activate`'s `context` parameter usage for property lookup and the
  `resolve(...)` method. Keep the executor lifecycle.
- Delete `sentSlack`/`sentTeams` duplicate increments? No — keep the counters.
- `status()` keeps `slackConfigured` / `teamsConfigured`, and adds
  `row.put("emailDefault", true);` so the admin screen can state which channel is the default.

**T3.4** Delete the second pipeline:
```bash
rm core/src/main/java/io/github/rohithv16/aem/jobmanager/audit/WebhookAuditSink.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/WebhookAuditSinkTest.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/audit/WebhookAuditSinkBranchesTest.java
```
Then in `config/JobManagerConfig.java` delete `webhookUrl()` and change the `auditSinks` description
to `"jcr (durable default), logger (NDJSON for log forwarding)"`; in `JobManagerSettings` delete
`webhookUrl`, `webhookQueueSize`, `webhookRetries`, `webhookTimeoutMs` and their accessors; in
`api/model/DiagnosticsModel.java` delete the `webhook` sink row; in `audit/AuditSinkService*` remove
any `"webhook"` membership check. Find the survivors with:
```bash
grep -rn "webhookUrl\|WebhookAuditSink\|AJM_WEBHOOK_SECRET\|ajm.webhook.secret" core ui.frontend docs ui.config
```
Every hit must be deleted or reworded (there should be zero after this task).

**T3.5** Ship the config in
`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json`:

```json
{
  "topicPrefixes": [],
  "topicMappings": [],
  "viewerGroups": [],
  "operatorGroups": [],
  "adminGroups": [],
  "readOnlyMode": true,
  "allowOotbOperations": false,
  "environmentId": "",
  "environmentLabel": "",
  "relayEnabled": true,
  "relaySlackWebhookUrl": "",
  "relayTeamsWebhookUrl": "",
  "relayEmailRecipients": []
}
```
Remove `"auditKeySecret"` (Phase 1 already deleted the property).

**T3.6** TDD for the relay. Add to
`core/src/test/java/io/github/rohithv16/aem/jobmanager/relay/ChatOpsRelayImplTest.java`:

```java
@Test
void slackIsOffWhenNoUrlIsConfigured() {
    when(settings.relayEnabled()).thenReturn(true);
    when(settings.relaySlackWebhookUrl()).thenReturn("");
    when(settings.relayTeamsWebhookUrl()).thenReturn("");
    when(settings.relayEmailRecipients()).thenReturn(List.of());

    ChatOpsRelay.Delivery delivery = relay.afterOperation("STOP", "alice", "operator", "INC-1",
            "1 applied.", List.of(), null);

    assertEquals(ChatOpsRelay.Outcome.NOT_CONFIGURED, delivery.outcome());
    assertTrue(delivery.detail().contains("email recipients"),
            "the message must name email, the default channel");
}

@Test
void plainHttpSlackUrlIsIgnored() {
    when(settings.relayEnabled()).thenReturn(true);
    when(settings.relaySlackWebhookUrl()).thenReturn("http://slack.example.com/services/x");
    when(settings.relayEmailRecipients()).thenReturn(List.of("ops@example.com"));

    assertEquals(false, relay.status().get("slackConfigured"));
    assertEquals(true, relay.status().get("emailConfigured"));
}
```
Run **VJ `ChatOpsRelayImplTest`** first and confirm the two new tests fail, then implement T3.2–T3.3
and re-run. Update the existing tests' mocks (`relaySlackWebhookEnv()` → `relaySlackWebhookUrl()`).

**T3.7** Update the NOT_CONFIGURED copy in `enqueue(...)` to name the default channel:
```java
return finish(Outcome.NOT_CONFIGURED,
        "No notification transport is configured (no Slack URL, no Teams URL, and no email recipients).",
        notification, true);
```
Adjust the test expectations in `ChatOpsRelayImplTest` / `ChatOpsRelayImplBranchesTest`.

**T3.8** Docs: `docs/operations.md` — replace the "Relay" section with the three properties and a
Note: "Email is the default channel; set recipients to enable it. Slack/Teams are opt-in. Webhook
URLs belong in the OSGi config, preferably as `$[secret:NAME]`." `docs/api.md` — the relay status
row gains `emailDefault`. `README.md`/`SECURITY.md` — delete the HMAC webhook-secret section.

**Checkpoint P3**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test
grep -rn "AJM_RELAY_\|relaySlackWebhookEnv\|relayTeamsWebhookEnv" core docs ui.config
```
Expected: `BUILD SUCCESS`; grep prints nothing.

---

# Phase 4 — Cut #4: delete the in-AEM edge probe

**Why**: an Author JVM curling its own public Dispatcher URL breaks behind IMS/VPN/egress rules.
Dispatcher access rules belong to external synthetic checks.

**T4.1** Delete:
```bash
rm core/src/main/java/io/github/rohithv16/aem/jobmanager/service/EdgeProbe.java \
   core/src/main/java/io/github/rohithv16/aem/jobmanager/service/EdgeProbeImpl.java \
   core/src/test/java/io/github/rohithv16/aem/jobmanager/service/EdgeProbeTest.java
```

**T4.2** Remove the config and the settings field: `config/JobManagerConfig.java` →
delete `edgeProbeUrl()`; `config/JobManagerSettings.java` → delete the `edgeProbeUrl` field,
assignment and accessor.

**T4.3** Remove every consumer. Run:
```bash
grep -rn "EdgeProbe\|edgeProbe" core ui.frontend docs
```
For each hit: in `api/model/HealthModel.java` delete the `EdgeProbe` reference and the
`edge`/`anonymousReachable` row it produced; in `api/model/ReadModelsAemContextTest.java` and
`config/JobManagerSettingsTest.java` delete the corresponding mocks/assertions; in
`ui.frontend/src/api/types.ts` + `HealthModel`-consuming components + `mock.ts` delete the field;
in `docs/operations.md` / `docs/api.md` / `dispatcher/README.md` delete the probe instructions and
say "verify anonymity from outside AEM (curl against the Dispatcher URL in CI)".

**Checkpoint P4**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test && npm --prefix ui.frontend run typecheck
grep -rn "EdgeProbe\|edgeProbe" core ui.frontend docs
```
Expected: `BUILD SUCCESS`, typecheck clean, grep prints nothing.

---

# Phase 5 — Gap #1: per-user break-glass elevation (+ optional ticket pattern)

**Why**: today one `/var/aem-job-manager/elevation` node elevates *everyone*. Enterprise need:
the grant belongs to the person who made it, and a ticket can be required.

**T5.1** Change the contract in
`core/src/main/java/io/github/rohithv16/aem/jobmanager/security/ElevationService.java`:

```java
public interface ElevationService {

    /** Base path of the per-user elevation records; written by the service user only. */
    String BASE_PATH = "/var/aem-job-manager/elevation";

    int MIN_MINUTES = 5;
    int MAX_MINUTES = 240;

    record State(String id, String userId, String reason, String ticket, Instant grantedAt,
                 Instant expiresAt) {
        public boolean active() {
            return expiresAt != null && expiresAt.isAfter(Instant.now());
        }
    }

    /** The live grant for this user, or null. A grant never applies to anyone else. */
    State active(String userId);

    /** Grants (or replaces) the caller's own elevation. */
    State grant(String userId, String reason, String ticket, int minutes);

    /** Revokes this user's grant early; false when there was nothing to revoke. */
    boolean revoke(String userId);

    /** Expires every lapsed record and returns the ones it cleared. */
    java.util.List<State> expireIfDue();
}
```

**T5.2** Config: add the optional ticket pattern to `JobManagerConfig`:
```java
@AttributeDefinition(
        name = "Elevation ticket pattern",
        description = "Optional regular expression the grant ticket must match (for example "
                + "^(INC|CHG)-[0-9]+$). Empty disables the check."
)
String elevationTicketPattern() default "";
```
`JobManagerSettings`: a `Pattern elevationTicketPattern` field (null when blank) + accessor
`java.util.regex.Pattern elevationTicketPattern()`.

**T5.3** Rewrite the store in
`core/src/main/java/io/github/rohithv16/aem/jobmanager/service/ElevationServiceImpl.java`:
- Cache: `private final java.util.concurrent.ConcurrentHashMap<String, Snapshot> cache`.
- Node name: `sha256Hex(userId)` truncated to 40 chars, so an id containing `/`, `@` or a space is a
  legal child name; the `userId` property preserves the real value.
  ```java
  private static String nodeName(String userId) {
      try {
          byte[] digest = MessageDigest.getInstance("SHA-256")
                  .digest(userId.getBytes(StandardCharsets.UTF_8));
          StringBuilder hex = new StringBuilder();
          for (byte value : digest) {
              hex.append(String.format(java.util.Locale.ROOT, "%02x", value));
          }
          return hex.substring(0, 40);
      } catch (java.security.NoSuchAlgorithmException exception) {
          throw new IllegalStateException("SHA-256 is unavailable", exception);
      }
  }
  ```
- `grant(userId, reason, ticket, minutes)`: reject a blank `userId`; if the ticket pattern is set and
  the ticket does not match, throw `IllegalArgumentException("TICKET_INVALID")`.
- `active(userId)`: read `BASE_PATH + "/" + nodeName(userId)`, `readState` returns null when
  `userId` in the node differs from the requested one.
- `revoke(userId)`: revoke only that user's node.
- `expireIfDue()`: iterate `BASE_PATH` children, clear every lapsed/revoked one, return the list.
- `clearRecord(...)` keeps its "remove properties, never the node" behaviour (the service user has no
  `jcr:removeChildNodes`); the Javadoc stays accurate.

**T5.4** Update callers (grep first):
```bash
grep -rn "elevation\.\(active\|grant\|revoke\|expireIfDue\)" core/src/main core/src/test
```
- `security/RoleResolver.capabilitiesFor(resolver, userId)` →
  `settings.allowElevation() && elevation.active(userId) != null`.
- `capabilities(resolver)` delegates with `resolver.getUserID()`.
- `service/JobControlServiceImpl.java:~858` → pass the acting user id that method already has in
  scope (the audit context actor). Do **not** invent a parameter if one exists.
- `service/ElevationExpiryTaskImpl.java` → iterate the returned list when auditing expiries.
- `api/support/ApiSupport.java` → wherever it stamps the elevation id into audit metadata, use the
  caller's `elevation.active(userId)`.

**T5.5** `api/servlet/ElevationServlet.java`:
- Grant: `elevation.grant(ApiSupport.userId(request), reason, ticket, minutes)`.
- Revoke: self only — `elevation.revoke(ApiSupport.userId(request))`; an admin may revoke another
  user with `?user=<id>` (check `capabilities.canViewAudit()`; if the `user` param is present and the
  caller is not an ADMIN, return 403).
- Ticket validation failure → `ApiException.badRequest("TICKET_INVALID", "...")`.
- Response body `elevation` gains `"userId"`.

**T5.6** Tests (write first, watch fail):
- `core/src/test/java/io/github/rohithv16/aem/jobmanager/service/ElevationServiceImplTest.java`:
  ```java
  @Test
  void aGrantForOneUserDoesNotElevateAnother() {
      service.grant("alice", "incident", "INC-1", 30);
      assertNotNull(service.active("alice"));
      assertNull(service.active("bob"));
  }

  @Test
  void aUserIdWithIllegalNodeCharactersIsStoredSafely() {
      service.grant("corp\\bob@example.com", "incident", "INC-1", 30);
      assertNotNull(service.active("corp\\bob@example.com"));
  }

  @Test
  void aTicketThatDoesNotMatchThePatternIsRefused() {
      when(settings.elevationTicketPattern()).thenReturn(Pattern.compile("^(INC|CHG)-[0-9]+$"));
      assertThrows(IllegalArgumentException.class,
              () -> service.grant("alice", "incident", "oops", 30));
  }
  ```
- `security/RoleResolverTest.java`: `capabilitiesFor` returns `writable=true` only for the user who
  holds the grant.
- `api/servlet/WriteServletsAemContextTest.java`: grant/revoke paths use the request user id.

**T5.7** Frontend: `ui.frontend/src/components/ElevationDialog.tsx` copy becomes "This enables writes
for **you** until …"; `AdminView.tsx` shows the caller's own grant, not a global one; `api/types.ts`
`Elevation` gains `userId`.

**Checkpoint P5**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test
npm --prefix ui.frontend run typecheck && npm --prefix ui.frontend run test
```
Expected: `BUILD SUCCESS`; frontend green.

---

# Phase 6 — Gap #2: shareable filtered URLs and team-wide saved views

**Why**: filters live in `localStorage`, so an L2 engineer cannot paste "the failing jobs for the
commerce vendor, last 6 hours" into Slack. Views are per browser, so a team cannot share them.

## 6A — filters in the address bar

**T6.1** `ui.frontend/src/lib/route.ts`: `serializeRoute` writes the filters back into the query
instead of deleting them.

```ts
import { FILTER_KEYS, filtersFromQuery, filtersToQuery, hasFilterParams } from './urlState';

export function serializeRoute(route: RouteState, base = ''): string {
  const params = new URLSearchParams(base.startsWith('?') ? base.slice(1) : base);
  FILTER_KEYS.forEach((key) => params.delete(key));
  params.delete(JOB_PARAM);
  const filters = new URLSearchParams(filtersToQuery(route.filters));
  filters.forEach((value, key) => params.set(key, value));
  const jobId = normalizeJobId(route.jobId);
  const kept = params.toString();
  const query = jobId ? `${kept ? `${kept}&` : ''}${JOB_PARAM}=${encodeJobId(jobId)}` : kept;
  return query ? `?${query}` : '';
}
```

**T6.2** `parseRoute`: a link wins, storage is the fallback.
```ts
filters: hasFilterParams(search) ? filtersFromQuery(search) : readFilters(),
view: normalizeView(params.get(VIEW_PARAM)) ?? readStoredView(),
```
Add `hasFilterParams(search: string): boolean` to `ui.frontend/src/lib/urlState.ts`:
```ts
export function hasFilterParams(search: string): boolean {
  const params = new URLSearchParams(search.startsWith('?') ? search.slice(1) : search);
  return FILTER_KEYS.some((key) => params.has(key));
}
```

**T6.3** `adoptStoredState`: delete the filter-adoption branch (`legacyFiltersFromUrl` + `writeFilters`
call) — a legacy link's filters must stay in the URL now. Keep the view adoption and `?job=`
canonicalisation.

**T6.4** Tests, `ui.frontend/src/test/route.test.ts`:
```ts
it('round-trips filters through the address bar', () => {
  const filters = { ...defaultFilters, states: ['FAILED' as const], range: '6h' as const, q: 'orders' };
  const url = serializeRoute({ ...defaultRoute, filters });
  expect(parseRoute(url).filters).toEqual(filters);
});

it('a link beats stored filters', () => {
  window.localStorage.setItem('ajm.test.filters', JSON.stringify({ ...defaultFilters, q: 'stale' }));
  expect(parseRoute('?q=fresh').filters.q).toBe('fresh');
});
```
Run **VU `src/test/route.test.ts`** → both new tests fail before T6.1–T6.3, pass after.

**T6.5** `docs/console-state.md`: rewrite the "what is in the URL" table — filters **and** view are in
the URL; storage holds only the personal view list and the theme. This is a deliberate reversal of
the earlier decision; say why (shareability during an incident).

## 6B — shared views in `/conf/aem-job-manager/views`

**T6.6** Storage service. New file
`core/src/main/java/io/github/rohithv16/aem/jobmanager/service/SharedViewStore.java`:

```java
package io.github.rohithv16.aem.jobmanager.service;

import java.util.List;

/** Team-wide saved filter views under /conf/aem-job-manager/views. */
public interface SharedViewStore {

    String BASE_PATH = "/conf/aem-job-manager/views";

    record View(String id, String name, String filtersJson, String createdBy, long savedAt) {
    }

    List<View> list();

    /** Creates or updates by id; the id is slugged from the name by the caller. */
    View save(String id, String name, String filtersJson, String createdBy);

    /** @return true when a view was removed; ownership is checked by the caller. */
    boolean delete(String id);

    /** The creator of a view, or null when it does not exist. */
    String owner(String id);
}
```
Implementation `SharedViewStoreImpl` (`@Component(service = SharedViewStore.class, immediate = true)`):
service resolver via `ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice())`, `sling:Folder`
`/conf/aem-job-manager/views`, one `nt:unstructured` child per id with `name`, `filters` (JSON
string), `createdBy`, `savedAt`. Validate the id against `^[a-z0-9][a-z0-9-]{0,31}$` and the name
length 40 — same rules as `ui.frontend/src/lib/views.ts`; reject anything else with
`IllegalArgumentException`.

**T6.7** Endpoint. Add to `ApiResources`:
```java
/** Team-wide saved views. GET lists, POST saves, DELETE removes. */
public static final String VIEWS = BASE + "/views";
```
New servlet `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/servlet/ViewsServlet.java`:
- `@Component(service = Servlet.class, property = {"sling.servlet.resourceTypes=" + ApiResources.VIEWS, "sling.servlet.methods=GET,POST,DELETE", "sling.servlet.extensions=json", ...})`
- GET: `requireView` (any role ≥ VIEWER), returns `{"views":[...]}`.
- POST: `requireView`, `context.requireWriteTier()`, `RequestGuard.requirePost`, body
  `{"id","name","filters"}`, needs `canStop() == true` (OPERATOR+); upsert; audit `VIEW_SAVE`.
- DELETE: `?id=`, OPERATOR may delete their own (`owner(id).equals(userId)`), ADMIN any; audit
  `VIEW_DELETE`.
- Flag the JSON blob size: reject `filters` longer than 4096 chars with
  `ApiException.badRequest("VIEW_TOO_LARGE", ...)`.

**T6.8** Repoinit (`ui.config/.../org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`):
add
```
"create path (sling:Folder) /conf/aem-job-manager/views",
```
and in the write service user's ACL block add
```
allow jcr:read,jcr:write,jcr:nodeTypeManagement on /conf/aem-job-manager/views
```
(the read user already has `jcr:read` on `/conf/aem-job-manager`).

**T6.9** Frontend client + bar: `api/types.ts` `SharedView`; `api/client.ts`
`listSharedViews()/saveSharedView()/deleteSharedView()`; `components/ViewBar.tsx` shows built-in +
shared + personal (personal labelled "this browser"); `App.tsx` fetches shared views with react-query
key `['views', instanceId]` and invalidates after save/delete. On failure, keep the personal list and
surface a toast — degrade, don't block.

**T6.10** Tests: `core/src/test/java/.../service/SharedViewStoreImplTest.java` (create/list/reject bad
id) and `api/servlet/ViewsServletAemContextTest.java` (GET 200, POST as viewer 403, POST as operator
200, DELETE by another operator 403, DELETE by admin 200). Frontend:
`src/test/views.test.ts` unchanged for personal views; add `src/test/viewBar.test.tsx` case for a
shared view rendering.

**Checkpoint P6**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test && npm --prefix ui.frontend run test && npm --prefix ui.frontend run typecheck
```
Expected: green.

---

# Phase 7 — Gap #3: topic-scoped RBAC

**Why**: `operatorGroups` is global; on a platform with Sites/Assets/Commerce teams, Team A can stop
Team B's jobs today. Add a prefix→groups mapping, enforced in the one authorization decision.

**T7.1** Config:
```java
@AttributeDefinition(
        name = "Topic operator groups",
        description = "One entry per topic prefix: prefix|group1,group2. When at least one entry is "
                + "configured, an operator may only act on topics that match one of their entries. "
                + "Administrators are unrestricted. Empty keeps the current global behaviour."
)
String[] topicOperatorGroups() default {};
```

**T7.2** `JobManagerSettings`: parse at activation into
```java
private volatile Map<String, Set<String>> topicOperatorGroups = Map.of();
```
with a package-private static parser (unit-testable):
```java
static Map<String, Set<String>> parseTopicRules(String[] entries) {
    Map<String, Set<String>> rules = new LinkedHashMap<>();
    if (entries == null) {
        return rules;
    }
    for (String entry : entries) {
        if (entry == null || entry.isBlank()) {
            continue;
        }
        int bar = entry.indexOf('|');
        if (bar <= 0 || bar == entry.length() - 1) {
            continue;
        }
        String prefix = entry.substring(0, bar).trim();
        Set<String> groups = new LinkedHashSet<>();
        for (String group : entry.substring(bar + 1).split(",")) {
            if (!group.isBlank()) {
                groups.add(group.trim());
            }
        }
        if (!prefix.isEmpty() && !groups.isEmpty()) {
            rules.put(prefix, groups);
        }
    }
    return Map.copyOf(rules);
}
```
Accessor `Map<String, Set<String>> topicOperatorGroups()`.

**T7.3** New class `core/src/main/java/io/github/rohithv16/aem/jobmanager/security/TopicPolicy.java`:

```java
package io.github.rohithv16.aem.jobmanager.security;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Topic-scoped operator permissions.
 *
 * <p>The returned list is what the caller may operate on: {@code null} means "no restriction"
 * (nothing configured, or the caller is an administrator), an empty list means "this operator is
 * scoped to prefixes that do not exist" — which denies everything rather than allowing everything.</p>
 */
@Component(service = TopicPolicy.class, immediate = true)
public class TopicPolicy {

    @Reference
    private JobManagerSettings settings;

    /** Prefixes this caller may operate on, or null when unrestricted. */
    public List<String> prefixesFor(Role role, Set<String> groups) {
        Map<String, Set<String>> rules = settings.topicOperatorGroups();
        if (rules.isEmpty() || role.atLeast(Role.ADMIN)) {
            return null;
        }
        List<String> prefixes = new ArrayList<>();
        for (Map.Entry<String, Set<String>> rule : rules.entrySet()) {
            for (String group : rule.getValue()) {
                if (groups.contains(group)) {
                    prefixes.add(rule.getKey());
                    break;
                }
            }
        }
        return List.copyOf(prefixes);
    }

    public static boolean allows(List<String> prefixes, String topic) {
        if (prefixes == null) {
            return true;
        }
        if (topic == null) {
            return false;
        }
        for (String prefix : prefixes) {
            if (topic.equals(prefix) || topic.startsWith(prefix.endsWith("/") ? prefix : prefix + "/")) {
                return true;
            }
        }
        return false;
    }
}
```

**T7.4** `RoleResolver`: add `Set<String> groupsOf(ResourceResolver resolver, String userId)` (the
user's direct + inherited group ids, using the same read-service-user fallback as `roleOf`), and
compute `topicPrefixes` in `capabilitiesFor(...)` via `TopicPolicy`. Add the field to
`JobDtos.Capabilities` as the **last** component: `List<String> topicPrefixes` (`null` = unrestricted),
plus a backwards-compatible constructor `Capabilities(String role, boolean canView, …, boolean writable)`
that passes `null`. Update `contract/dto-contract.json` with the new field.

**T7.5** `JobActionPolicy`:
- add `public static final String TOPIC_NOT_PERMITTED = "TOPIC_NOT_PERMITTED";`
- in `decide(action, job, capabilities, catalog, settings, queueSuspended)`, immediately after the
  `UNKNOWN_STATE` check:
  ```java
  if (!TopicPolicy.allows(capabilities.topicPrefixes(), job.getTopic())) {
      return Decision.deny(action, TOPIC_NOT_PERMITTED);
  }
  ```
- `message(...)`: `"Your team is not scoped to the topic of this job, so <verb> is not available."`

`JobControlServiceImpl` needs no new check — it already calls `JobActionPolicy.decide`.

**T7.6** Tests:
- `config/JobManagerSettingsTest`: parsing (valid, missing `|`, empty groups, blank entries).
- `security/TopicPolicyTest`: null prefix list allows; empty list denies; `com/acme` matches
  `com/acme/import` and `com/acme`, not `com/acmex/import`.
- `api/support/JobActionPolicyTest`: deny reason + message; admin (`topicPrefixes == null`) allows.

**T7.7** Docs/UI: `docs/operations.md` gains the `prefix|group1,group2` example;
`AdminView.tsx` shows the caller's topic scope under capabilities; `api/types.ts` `Capabilities`
gains `topicPrefixes: string[] | null`.

**Checkpoint P7**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test -Dtest='TopicPolicyTest,JobManagerSettingsTest,JobActionPolicyTest'
```
Expected: `BUILD SUCCESS`, `Failures: 0`.

---

# Phase 8 — Gap #4: orphaned-job / pod-recycle visibility

**Why**: in AEMaaCS an `ACTIVE` job on a terminated pod looks "in progress" until Sling reassigns it.
Surface the owning instance and flag it when that instance is no longer registered.

**T8.1** Data source: the instance registry already exists —
`ReadinessService.INSTANCES_PATH = /var/aem-job-manager/instances`, written every 15 minutes by
`InstanceRegistrationImpl` with `lastSeen`. Add to `service/ReadinessService`:

```java
/** slingIds that wrote a heartbeat within {@code withinMillis}. */
Set<String> activeInstances(long withinMillis);
```
implemented in `ReadinessServiceImpl` by reading the children of `INSTANCES_PATH` and comparing
`lastSeen`.

**T8.2** DTO: add to `JobDtos.JobSummary` (append-only, last component):
`String createdInstance`, `String targetInstance`, `boolean orphaned`. `JobMapper` fills them from
`job.getCreatedInstance()` / `job.getTargetInstance()` and sets `orphaned` when the job is
non-terminal **and** the executing instance (`targetInstance != null ? targetInstance : createdInstance`)
is not in the active set. `JobMapper.toDto(...)` already receives `settings`; add a
`Set<String> activeInstances` argument (null means "unknown, never flag"). `Job.getSlingId()` does not
exist in the Sling Jobs API — the two accessors above are the only instance facts on `Job`.

**T8.3** Mapping call sites: `api/model/ReadModelsAemContextTest` fixtures and
`util/JobMapper*Test` helpers need the new argument; grep:
```bash
grep -rn "JobMapper.toDto" core/src
```

**T8.4** UI: `ui.frontend/src/api/types.ts` gains the three fields; `JobTable` renders a small
`ORPHAN` pill (reuse `StatusPill`) when `orphaned`, with a title "Assigned instance <id> is no longer
registered"; `JobDetailPage` shows both instance ids. `mock.ts` adds one orphaned fixture.

**T8.5** Tests: `core/src/test/java/.../util/JobMapperOrphanTest.java`:
```java
@Test
void anActiveJobOnAnUnknownInstanceIsOrphaned() {
    // job: ACTIVE, targetInstance "gone-1"; activeInstances = Set.of("live-1")
    assertTrue(mapped.orphaned());
}

@Test
void aTerminalJobIsNeverOrphaned() {
    // job: SUCCEEDED, targetInstance "gone-1"
    assertFalse(mapped.orphaned());
}

@Test
void withoutATopologySnapshotNothingIsFlagged() {
    // activeInstances = null
    assertFalse(mapped.orphaned());
}
```
Frontend: `src/test/jobTable.test.tsx` asserts the pill appears for `orphaned: true` only.

**T8.6** Docs: `docs/operations.md` — "A job whose instance is not in `/var/aem-job-manager/instances`
(heartbeat within 30 minutes) is flagged ORPHAN; Sling will reassign it. The flag is an observation,
not an action."

**Checkpoint P8**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test -Dtest='JobMapperOrphanTest,ReadinessService*Test'
npm --prefix ui.frontend run test -- src/test/jobTable.test.tsx
```
Expected: green.

---

# Phase 9 — Gap #5: redact sensitive job properties before UI and exports

**Why**: Sling job properties regularly carry tokens, customer emails and payloads. `JobMapper`
already redacts *text*; property maps and CSV exports bypass it.

**T9.1** Config:
```java
@AttributeDefinition(
        name = "Redacted property patterns",
        description = "Case-insensitive glob patterns. A property whose name matches has its value "
                + "replaced with [REDACTED] in the detail view, JSON and CSV exports."
)
String[] redactPropertyPatterns() default {
        "*token*", "*secret*", "*password*", "*passwd*", "*auth*", "*credential*", "*apikey*",
        "*api_key*", "*private*"
};
```
`JobManagerSettings`: parsed `List<Pattern>` at activation, accessor `List<Pattern> redactPropertyPatterns()`.

**T9.2** `util/JobMapper`: add
```java
static Map<String, Object> redactProperties(Map<String, Object> properties, List<Pattern> patterns) {
    if (properties == null || properties.isEmpty() || patterns == null || patterns.isEmpty()) {
        return properties;
    }
    Map<String, Object> redacted = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : properties.entrySet()) {
        redacted.put(entry.getKey(), matches(entry.getKey(), patterns) ? "[REDACTED]" : entry.getValue());
    }
    return redacted;
}

private static boolean matches(String key, List<Pattern> patterns) {
    for (Pattern pattern : patterns) {
        if (pattern.matcher(key).matches()) {
            return true;
        }
    }
    return false;
}
```
Globs compile with `Pattern.compile(glob.replace(".", "\\.").replace("*", ".*"), CASE_INSENSITIVE)`
(do the replacement in `JobManagerSettings`, not here).

**T9.3** Apply it at every property boundary:
- `JobMapper`'s private `properties(Job job)` helper (used by `toDto` when `includeDetails` is true) →
  wrap its result with `redactProperties(...)`, taking the patterns from the `settings` argument that
  `toDto` already receives.
- quarantine capture (`service/QuarantineServiceImpl`) → wrap the payload map it stores.
- CSV/JSON export (`api/model/JobApiExportModel`, `api/servlet/ListCsvServlet`) → they read the DTO,
  which is already redacted; verify no path re-reads `job.getPropertyNames()` and add a test if one does.

**T9.4** Tests `core/src/test/java/.../util/JobMapperRedactionTest.java`:
```java
@Test
void tokenPropertiesAreRedactedAndNamesAreKept() {
    Job job = jobWith(Map.of("apiToken", "abc", "topic", "com/acme/x"));
    Map<String, Object> properties = JobMapper
            .toDto(job, catalog, true, capabilities, settings, null, Set.of())
            .properties();
    assertEquals("[REDACTED]", properties.get("apiToken"));
    assertEquals("com/acme/x", properties.get("topic"));
}

@Test
void aCustomPatternIsHonoured() { /* patterns = ["*payload*"] */ }
```
(Copy the exact `toDto` argument list from an existing `JobMapper*Test`; the trailing `Set.of()` is
the Phase 8 `activeInstances` argument.)

**T9.5** Docs: `docs/api.md` (job detail + CSV) and `docs/operations.md` (how to add patterns).

**Checkpoint P9**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test -Dtest='JobMapperRedactionTest,JobMapper*Test'
```
Expected: green.

---

# Phase 10 — Gap #6: throttled large-scale bulk recovery

**Why**: `maxBulkActions = 25` is right for an interactive request and wrong for an 800-job outage.
Add a server-side, chunked, cancellable batch that reuses the same authorization and audit path.

**T10.1** Config:
```java
@AttributeDefinition(
        name = "Bulk recovery maximum jobs",
        description = "Largest background batch a single request may start.",
        type = AttributeType.INTEGER
)
int bulkRecoveryMaxJobs() default 2000;

@AttributeDefinition(
        name = "Bulk recovery pause (ms)",
        description = "Pause between chunks, so a recovery batch cannot saturate the job manager.",
        type = AttributeType.INTEGER
)
int bulkRecoveryPauseMs() default 250;
```
`JobManagerSettings` exposes both (clamped: max 1..10000, pause 0..5000).

**T10.2** DTOs in `model/JobDtos.java`:
```java
/** A background recovery batch (POST /api/bulk). */
public record BulkRequest(String action, List<String> jobIds, String reason, String requestId) {
}

/** Progress of one batch. {@code status} is QUEUED, RUNNING, DONE, CANCELLED or FAILED. */
public record BulkStatus(String id, String action, String status, int total, int processed,
                         int applied, int skipped, int failed, String createdBy, long createdAt,
                         Long finishedAt, String message) {
}
```

**T10.3** Store + runner, new file
`core/src/main/java/io/github/rohithv16/aem/jobmanager/service/BulkRecoveryService.java`:

```java
public interface BulkRecoveryService {

    String BASE_PATH = "/var/aem-job-manager/bulk";

    /** Claims the ids and starts the batch on a bounded executor. */
    JobDtos.BulkStatus start(JobDtos.BulkRequest request, JobDtos.Capabilities capabilities,
                             String actor);

    JobDtos.BulkStatus status(String id);

    /** Cooperative cancel: the running chunk finishes, the next one does not start. */
    boolean cancel(String id);
}
```
Implementation `BulkRecoveryServiceImpl`:
- one daemon `ExecutorService` (`newSingleThreadExecutor` with a named thread factory) — batches run
  one at a time so two recoveries cannot interleave.
- progress node `/var/aem-job-manager/bulk/<id>` with `status`, `total`, `processed`, `applied`,
  `skipped`, `failed`, `cancelled` (boolean), `createdBy`, `createdAt`, `finishedAt`.
- chunking:
  ```java
  int chunk = Math.max(1, settings.maxBulkActions());
  for (int start = 0; start < ids.size(); start += chunk) {
      if (cancelled(id)) {
          finish(id, "CANCELLED", "Cancelled after " + start + " jobs.");
          return;
      }
      List<String> slice = ids.subList(start, Math.min(ids.size(), start + chunk));
      JobDtos.ActionResponse response = control.execute(
              new JobDtos.ActionRequest(action, slice, reason, false, requestId + "-" + start, null),
              capabilities, auditContext);
      accumulate(id, response);
      sleep(settings.bulkRecoveryPauseMs());
  }
  ```
  `capabilities` are captured at request time (the caller's), so the batch cannot exceed what the
  caller could do interactively; `JobControlService.execute` re-checks every job through
  `JobActionPolicy`, so a topic-scoped operator cannot escape their scope by batching.
- validate at `start`: unknown action → `IllegalArgumentException`; `ids.size() > bulkRecoveryMaxJobs`
  → `IllegalArgumentException("BULK_TOO_LARGE")`; empty ids → `IllegalArgumentException`.

**T10.4** Endpoint: add `BULK` to `ApiResources`, new
`api/servlet/BulkRecoveryServlet.java` bound to `sling.servlet.resourceTypes=ApiResources.BULK`,
`methods=GET,POST,DELETE`:
- POST: `requireView`, `requireWriteTier`, `RequestGuard.requirePost`, requires `capabilities.canRetry()`
  (OPERATOR+), audit `BULK_START` INTENT/OK, returns **202** with `BulkStatus`.
- GET: `?id=` → status; missing id → 400 `BULK_ID_REQUIRED`; unknown → 404.
- DELETE: `?id=` → cancel; only the creator or an ADMIN.
- Audit `BULK_CANCEL` and `BULK_DONE` (from the runner, through `AuditService`).

**T10.5** Repoinit: add
```
"create path (sling:Folder) /var/aem-job-manager/bulk",
```
and to the write service user's ACL:
```
allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/bulk
```
plus deny lines for the read user, mirroring `/var/aem-job-manager/requests`.

**T10.6** Frontend: `JobsPage.tsx` — when the selection exceeds `meta.limits.maxBulkActions`, the
primary button becomes "Recover in background" and calls `POST /api/bulk`; a `ProgressBar` +
`BulkStatus` poll (`react-query`, `refetchInterval` 2000 while `status` is QUEUED/RUNNING) shows
`processed/total` and a Cancel button (`DELETE`). `api/client.ts` + `api/types.ts` + `mock.ts` gain
`startBulk/ bulkStatus/ cancelBulk`.

**T10.7** Tests:
- `core/src/test/java/.../service/BulkRecoveryServiceImplTest.java`: chunk count matches
  `ceil(n / maxBulkActions)` (mock `JobControlService`, verify `execute` call count and slice sizes);
  cancel after the first chunk stops further calls; over-cap throws.
- `api/servlet/BulkRecoveryServletAemContextTest.java`: viewer POST → 403; operator POST → 202;
  GET unknown → 404; DELETE by another operator → 403.
- `ui.frontend/src/test/jobsPageBulk.test.tsx`: >25 selected shows the background button and renders
  progress from a mocked status response.

**T10.8** Docs: `docs/api.md` — new `/api/bulk` section with the 202 body and the progress states;
`docs/operations.md` — "Recovery batches run one chunk of `maxBulkActions` at a time with a pause;
they stop on cancel after the current chunk."

**Checkpoint P10**
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o -pl core test
npm --prefix ui.frontend run test && npm --prefix ui.frontend run typecheck
```
Expected: green.

---

# Phase 11 — Documentation, contract and full regression
**T11.1** `contract/dto-contract.json`: regenerate/update for `Capabilities.topicPrefixes`,
`JobSummary.createdInstance/targetInstance/orphaned`, `BulkRequest`, `BulkStatus`, and the removal of
the audit chain records. The contract test (`api/model/DtoContractTest`) is the gate.

**T11.2** `docs/architecture.md`: delete the F7.2/F7.3 sections; add one paragraph each for the
per-user elevation record, shared views, topic scope, redaction, bulk recovery.

**T11.3** `CHANGELOG.md`: one entry per phase, under an `Unreleased` heading, in the review's words.

**T11.4** Rebuild the clientlib instead of editing it:
```bash
npm --prefix ui.frontend run build
git status --short ui.apps/src/main/content/jcr_root/apps/aem-job-manager/clientlibs/jobmanager-dashboard
```
Expected: `js/app.js` + `css/app.css` modified.

**T11.5** Full gate:
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21 && export PATH="$JAVA_HOME/bin:$PATH"
mvn -B -ntp -o clean install
npm --prefix ui.frontend run typecheck && npm --prefix ui.frontend run test
```
Expected: every module `BUILD SUCCESS`; frontend green. (No deployment — `-PautoInstall*` is the
owner's call, and no local SDK is assumed.)

**T11.6** Grep the four cuts are actually gone:
```bash
grep -rn "AuditChain\|LegalHold\|PurgeReceipt\|MOTION_LEVELS\|WebhookAuditSink\|AJM_RELAY_\|EdgeProbe" \
     core ui.frontend docs ui.config README.md SECURITY.md
```
Expected: no output.

---

# Phase 12 — Documentation set: one doc per concern, editable diagrams

**Why**: this programme changes behaviour in a dozen places, and a console that ships to other
repos is judged by whether an operator can read what it does. The owner's standing preference:
implementation depth, one document per concern, `.drawio` sources — never Mermaid.

**T12.1** New documents (each starts with "what this answers", the facts, then a failure/limits
section; no summaries of other docs):

| File | Answers |
|---|---|
| `docs/notifications.md` | which transports exist, where their config lives, email's role as default, caps/queue behaviour, what is audited |
| `docs/elevation.md` | per-user break-glass: who may grant, the ticket pattern, the record layout, expiry, why it is not global |
| `docs/topic-permissions.md` | `prefix|groups` syntax, what admins bypass, the deny code, worked examples |
| `docs/audit-trail.md` | the append-only store, the logger sink as the SIEM path, retention purge, what was deliberately removed and why |
| `docs/property-redaction.md` | default patterns, where redaction runs, what a customer must add |
| `docs/bulk-recovery.md` | chunking, pause, cancel semantics, progress record, what happens on a pod recycle |
| `docs/shared-views.md` | filters in the URL, shared vs personal views, the `/conf` store, RBAC on write |
| `docs/orphan-detection.md` | the instance heartbeat, the ORPHAN flag, why it is an observation not an action |

**T12.2** Rewrite `docs/architecture.md`'s diagram section to the post-change shape and update
`docs/permissions.md`, `docs/operations.md`, `docs/console-state.md`, `docs/motion.md` (delete — the
preference no longer exists; point `docs/frontend.md` at the OS query), `docs/api.md`, `docs/testing.md`.

**T12.3** Diagrams. Sources live in `docs/diagrams/`, generated by
`docs/diagrams/build_diagrams.py` (never hand-authored cells), with `.png` + `.svg` exported from each
source:

| File | Figure |
|---|---|
| `01-architecture.drawio` | runtime tiers: browser → exporters/servlets → services → JCR stores → outbound (relay, log forwarding) |
| `02-notifications.drawio` | one write → audit row → bounded relay → Slack/Teams/email, with the refusal rail |
| `03-authorization.drawio` | the single decision: role → writable (per-user elevation) → action switch → topic scope → job state |
| `04-elevation.drawio` | per-user grant lifecycle with its guards |
| `05-audit-retention.drawio` | append → day buckets → logger sink → external SIEM (outside the repo) → retention purge |
| `06-bulk-recovery.drawio` | chunked batch, progress record, cancel between chunks |

Each figure: Helvetica, one type scale (18/12/11/10), the documented palette, `strokeWidth=1.5`,
provenance subtitle naming the source classes, a legend, and an aspect of ~1.8–2.2:1.

**T12.4** Verify every figure mechanically and visually: parse the XML, run the layout + edge checks,
grep the exported SVG for the literals that must appear (a class name, a path, a count), and look at
cropped PNGs. A figure that contradicts the code is worse than none — every label is a claim.

**T12.5** Wire each figure into its document with a relative link and one italic line:
`*Editable source: [diagrams/02-notifications.drawio](diagrams/02-notifications.drawio) — the PNG and SVG beside it are exports of that file.*`

**T12.6** Gates: `grep -rn -i mermaid docs/` returns nothing; every `.drawio` in `docs/diagrams/`
has a matching `.png` and `.svg`; every document that mentions a class name in a figure also names
the file it lives in.

## Risks, tradeoffs, open questions

1. **Removing the chain is irreversible for existing audit data.** Old rows keep their
   `prevHash`/`recordHash` properties (harmless, unread). Decide before Phase 1 whether an in-place
   `jcr:property` cleanup migration is needed; the default is "leave them". `AuditServiceImpl` keeps
   `schemaVersion`, so a future reader can tell which rows predate the cut.
2. **Notification defaults change behaviour on upgrade.** `relayEnabled` true + configured recipients
   means an upgraded instance starts emailing. This is the requested default; call it out in
   `CHANGELOG.md` so the owner can set `relayEnabled=false` if they disagree.
3. **Slack/Teams URLs in OSGi config are credentials.** The plan supports `$[secret:NAME]`; the
   shipped `.cfg.json` deliberately leaves both blank. Do not ship a real URL in the config package.
4. **`$[secret:]` resolution is platform behaviour.** If an unresolved placeholder arrives verbatim,
   the code treats it as "not configured" rather than posting to a literal `$[secret:…]`— but confirm
   on a real AEMaaCS instance during review.
5. **Per-user elevation changes the API shape.** Any consumer of `GET /meta` capabilities that reads
   the global elevation now sees its own. The `ElevationDialog` copy must be updated in the same
   phase, or an operator will believe they elevated the team.
6. **Topic scope uses prefix matching on `topic`.** `com/acme` matches `com/acme/import` and
   `com/acme` but not `com/acmex`. If a customer's topic taxonomy is not prefix-structured, they need
   exact entries; document it rather than adding glob support now.
7. **Orphan detection is an approximation.** It trusts the 15-minute heartbeat in
   `/var/aem-job-manager/instances`, which only knows instances running this bundle. A pod that never
   ran the bundle (e.g. a job from another product) will look orphaned. `activeInstances == null`
   (registry unreadable) must flag nothing — never guess.
8. **Shared views are global to the instance**, not per team, in this phase. Topic scope limits
   *actions*, not view visibility. If team-private views are needed, that is a follow-up keyed on the
   same `/conf/aem-job-manager/views/<team>` split.
9. **Bulk recovery runs in memory + JCR progress.** A pod recycle mid-batch leaves a `RUNNING` record;
   the runner is single-threaded per instance and does not resume. Add a stale-record sweep
   (`status=RUNNING` older than 30 minutes → `FAILED` with a message) only if the owner wants resume
   semantics; the plan deliberately does not promise it (YAGNI).
10. **`maxBulkActions` stays 25 for the interactive path.** Raising it was not requested; the
    background path is the answer to large incidents.
