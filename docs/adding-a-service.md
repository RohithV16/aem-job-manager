# Adding a service

A backend service is an interface plus an `*Impl` in the **same** package,
`io.github.rohithv16.aem.jobmanager.service`. The `api` layer (`api.model`, `api.servlet`) depends on
the interface; the implementation is where a `ResourceResolver` for the console's own stores is
opened — the only other place that calls `getServiceResourceResolver` directly is
`DiagnosticsModel`, which opens all four subservices to prove their rights and writes nothing.
Adding a service touches: the interface, the implementation, and — depending on what it does — the
repoinit ACLs, a diagnostics probe, a configuration key, or a scheduled task.

Nothing in `service/` is registered by hand: `@Component(service = X.class)` is the registration, and
the `api` layer's `@Reference X x` is the lookup.

## 1. Shape: interface and Impl, side by side

```java
public interface QuarantineService {

    /**
     * Stores the job if it is a terminal failure that is not already stored.
     *
     * @return true when a new record was written
     */
    boolean capture(Job job);

    /** The Parked list, newest first. {@code fingerprint} narrows it to one issue. */
    JobDtos.QuarantinePage list(String fingerprint, int limit);

    /** One stored record, or null. The caller audits the read. */
    JobDtos.QuarantineRecord read(String id);
```

```java
@Component(service = QuarantineService.class, immediate = true)
public class QuarantineServiceImpl implements QuarantineService {

    @Reference
    private ResourceResolverFactory resolverFactory;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private JobManager jobManager;

    /** F7.3: optional so an upgrade that has not run the new repoinit still evicts. */
    @Reference(cardinality = org.osgi.service.component.annotations.ReferenceCardinality.OPTIONAL,
            policy = org.osgi.service.component.annotations.ReferencePolicy.DYNAMIC)
    private volatile LegalHoldService holds;
```

Rules:

- Interface and `*Impl` in the same package, `@Component(service = X.class, immediate = true)`.
  Every service component but the three `HealthCheck` registrations
  (`ConsoleHealthCheckImpl`, `PlatformHealthCheckImpl`, `ReadinessHealthCheckImpl`) sets
  `immediate = true`; those three are the exception because they are registered by `service` **and**
  `HealthCheck` with `hc.*` properties. Keep `immediate = true` for anything that is not a health
  check: the settings snapshot and the task classes must activate without a consumer.
- Return `JobDtos.*` records or plain values (`boolean`, `int`, `List<…>`). Never return a `Resource`,
  `Node`, `Session`, `ValueMap` or `ResourceResolver`: a resolver that escapes the service tier is
  closed underneath its caller, and `ArchitectureRulesTest` forbids `model`/`config`/`util` from
  touching one at all.
- A resolver parameter on an interface method is a request hint, not the store's session. Follow the
  two existing cases: `ReadinessService.report(ResourceResolver ignored)` ignores it, and its
  javadoc says why — every check runs on the service resolver, because using the caller's made a
  viewer and an administrator see different doctors for the same instance — while
  `DeploymentProfileService.topology(ResourceResolver resolver)` uses it only for the
  permission-derived `links` map and caches nothing permission-derived.
- State the failure contract in the javadoc, as the records above do: `null` means "not found",
  `true` means "a new record was written", an exception means the endpoint cannot answer.

### `@Reference` rules

- Declare references on the concrete component class. OSGi DS does not inject a `@Reference` declared
  on a non-component superclass; `ConsoleContext` exists in `api.service` precisely because the
  servlet base class cannot hold them.
- Mandatory `@Reference` for anything the service cannot answer without. Use
  `cardinality = OPTIONAL, policy = DYNAMIC` on a `volatile` field only for a cross-feature
  dependency whose absence is a supported state (`LegalHoldService` above), and then handle `null` on
  every use.
- No `new`, no static singletons, no service locator. Tests build the Impl directly and inject
  fields by reflection (`PeriodicTasksTest.inject`), which only works while the fields stay
  instance fields of the component.

## 2. Pick the narrowest service user

There are five subservices. Choose the one whose ACL is the smallest thing that does the job:

| Subservice | Use it for | Grant / deny (from the repoinit) |
| --- | --- | --- |
| `aem-job-manager-read` | ownership, deployment profile, readiness, instance view, role membership | read `/conf/aem-job-manager`, `/home/groups`, `/home/users`, `/var/aem-job-manager/instances`, `/libs`; **deny** read on `audit`, `requests`, `elevation`, `metrics`, `receipts`, `holds` |
| `aem-job-manager-write` | quarantine, request store, elevation record, metrics, instance registration | read/write those five subtrees with `jcr:nodeTypeManagement`; **deny** the audit tree, `receipts`, `holds` |
| `aem-job-manager-audit` | appending and reading audit records | `jcr:addChildNodes`/`jcr:modifyProperties` on `/var/aem-job-manager/audit`; **deny** `jcr:removeNode` |
| `aem-job-manager-retention` | purge, seal, holds, receipts | read/write on `audit`, `receipts`, `holds` |
| `aem-job-manager-service` | legacy single-user mapping; kept so an older PID resolves | broad read/write; do not target it in new code |

The expectations `DiagnosticsModel` publishes for each are the contract, in the code:

```java
String[] expectations = {
        "no /var access; cannot write the console tree",
        "reads/writes quarantine, requests, elevation, metrics, instances; no audit access",
        "appends and reads audit records; cannot delete or modify one",
        "deletes an expired day bucket and writes holds/receipts; never used to append" };
```

Open it through `ServiceResolvers`, never directly:

```java
static ResourceResolver open(ResourceResolverFactory factory, String subservice) {
    if (factory == null) {
        return null;
    }
    String name = subservice == null || subservice.isBlank()
            ? "aem-job-manager-service" : subservice.trim();
    try {
        return factory.getServiceResourceResolver(
                Map.of(ResourceResolverFactory.SUBSERVICE, name));
    } catch (LoginException | RuntimeException exception) {
        return null;
    }
}
```

`open(...)` returns `null` for callers that pass the result straight into try-with-resources;
`tryOpen(...)` returns an `Optional` for callers that must branch and report. Use `tryOpen` when
there is something to say about a failed login, `open` when `null` is simply closed.

The failure mode is fixed: **degrade, never fall back to the system user.** There is no
`getAdministrativeResourceResolver` anywhere in the bundle (grep it), and no code path opens a
store resolver as the request's user: a background path or a store read either gets a service
resolver for its named subservice or degrades.

```java
private ResourceResolver serviceResolver() {
    Optional<ResourceResolver> opened =
            ServiceResolvers.tryOpen(resolverFactory, settings.writeSubservice());
    if (opened.isEmpty()) {
        LOG.warn("The quarantine store has no service resolver");
        return null;
    }
    return opened.get();
}
```

What "degrade" means depends on the caller, and the choice is visible to the operator:

| Caller | No resolver |
| --- | --- |
| sampler / sweep | return `0` or `false`, log WARN, try again on the next tick (`QuarantineServiceImpl.capture`, `sweep`) |
| operator-facing read | `throw ApiException.unavailable("The quarantine store is not available.")` → `503 UNAVAILABLE` |
| role lookup | return `Role.NONE`, log at DEBUG (`RoleResolver.roleViaServiceUser`) |
| metrics snapshot | return `SnapshotOutcome.FAILED` and log the subservice name |
| readiness / diagnostics | a named `FAIL` row with the fix ("Check the ServiceUserMapper amendment and the `aem-job-manager-audit` service user.") |

## 3. A new store path

A service that writes to a new location needs four edits, in this order.

### 3.1 The repoinit path and ACE

`ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config/org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json`
applies to **every** instance. Its existing entries are the pattern:

```json
"create path (sling:Folder) /var/aem-job-manager",
"create path (sling:Folder) /var/aem-job-manager/quarantine",
...
"set ACL for aem-job-manager-write\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/requests\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/elevation\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/quarantine\n  ...\n  deny jcr:read,jcr:addChildNodes,jcr:modifyProperties,jcr:removeNode,jcr:nodeTypeManagement on /var/aem-job-manager/audit\nend",
```

Add:

```json
"create path (sling:Folder) /var/aem-job-manager/<newstore>",
"set ACL for aem-job-manager-write\n  allow jcr:read,jcr:write,jcr:nodeTypeManagement on /var/aem-job-manager/<newstore>\nend",
```

- Grant to the **one** subservice that needs it, and add a matching `deny` to the other subservices'
  blocks. The split is only worth anything if the other users are explicitly refused.
- `jcr:nodeTypeManagement` is required in addition to `jcr:write` because Oak needs it to create a
  node under a `sling:Folder`.
- Oak evaluates `add_node`/`remove` against the **parent**, so an append needs the grant on the
  folder, not on the child.

The publish file,
`…/osgiconfig/config.publish/org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager-publish.cfg.json`,
holds only the public read grant:

```json
{
  "scripts": [
    "set ACL for everyone\n  allow jcr:read on /apps/aem-job-manager/clientlibs\n  allow jcr:read on /apps/aem-job-manager/components\n  allow jcr:read on /apps/aem-job-manager/content/dashboard\nend"
  ]
}
```

It has a distinct factory PID, so it runs **in addition to** the `config` one on publish. Consequence:
put the path and the store ACE in the `config` file exactly once, and do **not** copy them into
`config.publish` (they would then not exist on author). The publish file exists for grants that only
matter on publish — the `everyone` read on `/apps` so the console page and clientlibs load through
the dispatcher.

### 3.2 The subservice mapping

Only when you introduce a **new** subservice name (do not, unless a new ACL tier is genuinely
needed): add it to
`…/osgiconfig/config/org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager.cfg.json`.

```json
{
  "user.mapping": [
    "io.github.rohithv16.aem-job-manager.core:aem-job-manager-read=[aem-job-manager-read]",
    "io.github.rohithv16.aem-job-manager.core:aem-job-manager-write=[aem-job-manager-write]"
  ]
}
```

The bundle symbolic name prefix is part of the key; a mapping under a different bundle name resolves
to nothing and every `getServiceResourceResolver` call returns `null`, which the code will report as
a degraded service, not as a boot failure.

### 3.3 A diagnostics probe

The repoinit states intent; `hasPermission` on the service user's own session states the effective
rights. Add a row for the new path in `DiagnosticsModel.probes(JobManagerSettings)`:

```java
probe(rows, "write", settings.writeSubservice(), List.of(
        new String[] { ReadinessService.AUDIT_PATH, "read", "deny" },
        new String[] { auditYear, "add_node", "deny" },
        new String[] { "/var/aem-job-manager/requests/quarantine", "add_node", "allow" },
        new String[] { "/var/aem-job-manager/elevation", "set_property", "allow" }));
```

Each entry is `{path, action, expected}` with `action` one of `read`, `add_node`, `set_property`,
`remove`, mapped in `probe(...)` to `Session.ACTION_*`. Add both directions: an `allow` on the new
folder and a `deny` on a sibling the subservice must not reach. The model reports
`{"role","path","action","expected","actual","ok"}` per row, so a missing ACE shows up as one row
with `ok:false` instead of a 500 in a feature endpoint.

### 3.4 A readiness row (optional)

If the store is required for the console to work, add a check to `ReadinessServiceImpl` so a broken
ACL is a named `FAIL` with a fix, not a silent empty list. `ReadinessService.report(...)` already
opens the read resolver inside try-with-resources and converts any throw into a
`Check.fail("readiness", …)`.

## 4. A new configuration key

Four edits. The key name is the **interface method name**, exactly; the file name is the PID.

1. `config/JobManagerConfig.java` — the `@ObjectClassDefinition` member, with a default that is safe
   for an existing deployment:

   ```java
   @AttributeDefinition(name = "Quarantine retention (days)",
           description = "A captured failure older than this is evicted, oldest first.",
           type = AttributeType.INTEGER)
   int quarantineRetentionDays() default 14;

   @AttributeDefinition(name = "Queue wait SLO (milliseconds)",
           description = "…", type = AttributeType.INTEGER)
   int queueWaitSloMs() default 300000;
   ```

2. `config/JobManagerSettings.java` — a `volatile` field, the copy in `activate(...)` with the clamp,
   and the accessor:

   ```java
   private volatile long queueWaitSloMs = 300000;

   @Activate
   @Modified
   void activate(JobManagerConfig config, Map<String, Object> properties) {
       ...
       queueWaitSloMs = Math.max(60_000L, config.queueWaitSloMs());
       quarantineRetentionDays = Math.max(1, config.quarantineRetentionDays());

   public long queueWaitSloMs() { return queueWaitSloMs; }
   ```

   Clamp in `activate(...)` (`Math.max`, `Math.min`, `trim`, `set(...)`), never in the accessor:
   the accessor runs on every request and must be a field read. `JobManagerSettings` is
   `@Component(service = JobManagerSettings.class, immediate = true, configurationPid =
   "io.github.rohithv16.aem.jobmanager.config.JobManagerConfig")` with `@Designate(ocd =
   JobManagerConfig.class)` — the only `@Designate` in the tree, and the only place a key is read.

3. `config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json` and
   `config.publish/…JobManagerConfig.cfg.json` — add the key only if the shipped value must differ
   from the annotation default. Both files are partial: keys such as `queueWaitSloMs` and
   `quarantineRetentionDays` are absent and therefore come from the annotation default, which is what
   keeps an existing PID valid after an upgrade. A key that is in neither file behaves as its
   default on both tiers — state in the PR whether that is intended.

4. If the key's **absence** must be distinguishable from its default (an upgrade-sensitive
   behaviour switch), read it from the properties map the way `activate(...)` already does:

   ```java
   topicPrefixesAbsent = properties != null && !properties.containsKey("topicPrefixes");
   ```

A key that is not a method on `JobManagerConfig` has no accessor and is silently ignored, and the
metatype UI will not show it. Never read a configuration value with `@Reference` on a different
component or by parsing `/system/console/configMgr` — nothing else in the tree does that.

## 5. Scheduled work

Two registration mechanisms. Choose the one that matches whether the period is a constant.

**Programmatic, when the period comes from configuration** (`MetricsSamplerTaskImpl`,
`QuarantineSamplerTaskImpl`, `ElevationExpiryTaskImpl`):

```java
@Component(service = QuarantineSamplerTask.class, immediate = true)
public class QuarantineSamplerTaskImpl implements QuarantineSamplerTask {

    @Reference
    private Scheduler scheduler;

    private volatile boolean scheduled;

    @Activate
    public void activate() {
        try {
            scheduled = scheduler.schedule(this, scheduler.NOW(-1, PERIOD_SECONDS)
                    .name(JOB_NAME)
                    .canRunConcurrently(false));
            if (!scheduled) {
                LOG.warn("Quarantine sampler was rejected by the Sling Scheduler; failures will only "
                        + "be captured when something else calls sweep()");
            }
        } catch (RuntimeException exception) {
            LOG.warn("Quarantine sampler could not be scheduled", exception);
        }
    }
```

**Whiteboard, when the schedule is a cron expression** (`AuditRetentionTask`):

```java
@Component(service = Runnable.class, property = {
        "scheduler.expression=0 30 3 * * ?",
        // MUST carry the :Boolean type hint: DS otherwise hands the whiteboard a String, which it
        // rejects ("Property scheduler.concurrent is not of type Boolean") and the task is silently
        // never scheduled - that is exactly what happened to the nightly audit purge.
        "scheduler.concurrent:Boolean=false",
        "scheduler.runOn=SINGLE",
        "scheduler.description=AEM Job Manager audit retention and seal"
})
public class AuditRetentionTask implements Runnable {
```

Rules:

- `@Activate` must never throw and `@Deactivate` must unschedule. A scheduler problem may not take
  the bundle down: every activation body is wrapped in `try { … } catch (RuntimeException)` and logs.
- There is no leader election in this codebase. The task fires on every pod; correctness comes from
  making the write idempotent in the **service**, not from a lock in the task:

  ```java
  // The interval bucket is both the repository node name and the unit of the in-JVM guard.
  long bucketStart = now / interval * interval;
  long previous = lastWrite.get();
  if (previous >= bucketStart || !lastWrite.compareAndSet(previous, now)) {
      return SnapshotOutcome.SKIPPED;
  }
  ...
  // Cluster-wide arbitration: the node name is the interval bucket, so a second pod
  // writing the same interval finds the child (or loses the commit) and writes nothing.
  String bucket = Long.toString(bucketStart);
  if (resolver.getResource(base.getPath() + "/" + bucket) != null) {
      consoleMetrics.snapshotObserved(now);
      return SnapshotOutcome.ALREADY_PRESENT;
  }
  ```

  `QuarantineService.sweep()` uses the same idea with the job id as the node name: "Every pod runs
  it; `sweep()` is idempotent because the node name is the job id, so concurrent pods write one
  record, not several."
- The task interface carries the schedule constants and the lifecycle, so a test can assert both:

  ```java
  public interface QuarantineSamplerTask extends Runnable {
      public static final String JOB_NAME = "io.github.rohithv16.aem.jobmanager.quarantine-sampler";
      public static final int PERIOD_SECONDS = 60;
      @Override
      void run();
      void activate();
      void deactivate();
  }
  ```
- A task reads its settings from `JobManagerSettings` at run time; it does **not** get its own
  `@ObjectClassDefinition`. `MetricsSamplerTask` says why: the period "comes from
  `JobManagerSettings#metricsIntervalSeconds()` and therefore has to be a runtime value, not a
  component property constant." A period change therefore has to be picked up in `run()` (reschedule)
  or at the next activation — decide which and say so.
- The `-Impl` split exists so the logic is constructible in a unit test without OSGi.

## 6. Tests

Every `service/` class is inside the coverage gate, so an untested service fails the build:

```xml
<execution>
    <id>coverage-ratchet</id>
    <phase>package</phase>
    <goals><goal>check</goal></goals>
    <configuration>
        <includes>
            <include>io/github/rohithv16/aem/jobmanager/service/**/*</include>
            <include>io/github/rohithv16/aem/jobmanager/util/**/*</include>
        </includes>
        <rules>
            <rule>
                <element>BUNDLE</element>
                <limits>
                    <limit>
                        <counter>INSTRUCTION</counter>
                        <value>COVEREDRATIO</value>
                        <minimum>0.95</minimum>
                    </limit>
                    <limit>
                        <counter>BRANCH</counter>
                        <value>COVEREDRATIO</value>
                        <minimum>0.84</minimum>
                    </limit>
                </limits>
            </rule>
        </rules>
    </configuration>
</execution>
```

`coverage-baseline.properties` records the measured values (`0.9590` / `0.8437` on 2026-12-12) and
the ratchet rule. Bound to `package` because Cloud Manager runs `package`, not `verify`.

What to write:

- A plain JUnit test with Mockito for the logic, constructing `new <Name>Impl()` and injecting private
  fields by reflection — `PeriodicTasksTest` is the template for a task (`inject(task, "elevation",
  elevation)`), `MetricsServiceImplTest`, `QuarantineStoreTest` and
  `ActionRequestStoreImplTest` for services with a store.
- Assert the degradation paths explicitly: no resolver → `false`/`0`, `ApiException.unavailable`, no
  partial write. Those branches are the ones the branch floor measures.
- When the service can only be reached through an endpoint, cover it through the endpoint test
  instead (`ReadModelsAemContextTest`, `QuarantineServletAemContextTest`) — but the service's own
  class still has to be exercised, because the gate measures `service/**` instruction coverage, not
  endpoint behaviour.

```bash
mvn -pl core test -Dtest=QuarantineStoreTest
mvn -pl core verify          # coverage ratchet runs at package
```

## Guardrails the build enforces

| Rule | Enforced by | What it catches |
| --- | --- | --- |
| layer direction | `ArchitectureRulesTest.no_new_layer_dependency` | any new import edge between `api`, `audit`, `config`, `security`, `service`, `util` |
| no resolver outside the service tier | `ArchitectureRulesTest.repository_access_stays_in_the_service_tier` | `ResourceResolver` in `model`, `config` or `util` |
| coverage floor | jacoco `coverage-ratchet` in `core/pom.xml` | a new service (or branch) with no test |
| binary compatibility | `bnd-baseline-maven-plugin` (`failOnMissing=false`) | a changed signature in an exported package, once a previous release can be resolved as the baseline |
| exported packages | bnd `Export-Package` in `core/pom.xml` | a new package that other bundles must see (add it there, or keep it internal) |

The allowlist is frozen and it fails in both directions — an edge you add and a stale entry you leave
behind:

```java
private static final Set<String> ALLOWED_LAYER_DEPENDENCIES = Set.of(
        "api->audit", "api->config", "api->security", "api->service", "api->util",
        "audit->config", "audit->service", "audit->util",
        "security->config",
        "service->api", "service->audit", "service->config", "service->security", "service->util",
        "util->api", "util->config", "util->service");
```

The failure message ends with "the layer order is what makes 'api calls service' a rule, not luck."
A service that needs a new collaborator should use `service -> …` (already allowed for `api`,
`audit`, `config`, `security`, `util`); needing `service -> model` is fine because `model` is outside
the frozen set.

Exported packages are `api`, `audit`, `config`, `model`, `security`, `service`. A new package under
`io.github.rohithv16.aem.jobmanager` is internal unless it is added to the `Export-Package`
instruction in `core/pom.xml` — and `service` is exported, so a public type added there is part of
the bundle's API surface as far as the baseline plugin is concerned.

Not enforced, so verify by hand after a deploy:

- the repoinit path and ACE (prove it with the `diagnostics.model.json` probe row);
- the subservice mapping under the right bundle symbolic name;
- whether a new configuration key is present in `config.author`/`config.publish` or intentionally
  left to its default.
