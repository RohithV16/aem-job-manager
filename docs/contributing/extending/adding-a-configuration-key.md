---
title: "Add a configuration key"
description: "Add a typed JobManagerConfig key, mirror it in JobManagerSettings, and handle deployment overrides."
category: "Contributing"
order: 6
---
# Add a configuration key

The key name is the **interface method name**, exactly; the file name is the PID. Make the two
required edits below, then handle the conditional cases only when needed.

1. `core/src/main/java/io/github/rohithv16/aem/jobmanager/config/JobManagerConfig.java` — the
   `@ObjectClassDefinition` member with a safe default. This example uses a fictional key,
   `exampleRetentionDays`; pick a name that does not already exist:

   ```java
   @AttributeDefinition(name = "Example retention (days)",
           description = "Example key used by the configuration recipe.",
           type = AttributeType.INTEGER)
   int exampleRetentionDays() default 14;
   ```

2. `core/src/main/java/io/github/rohithv16/aem/jobmanager/config/JobManagerSettings.java` — a
   `volatile` field initialized to the same default, the assignment added to the existing
   `activate(...)` with the clamp, and the accessor:

   ```java
   private volatile int exampleRetentionDays = 14;

   // Add this line to the existing activate(JobManagerConfig config, Map<String, Object> properties)
   // before revision.incrementAndGet():
   exampleRetentionDays = Math.clamp(config.exampleRetentionDays(), 1, 3650);

   public int exampleRetentionDays() { return exampleRetentionDays; }
   ```

   Do not add a second `activate(...)` method; the existing one already ends with
   `revision.incrementAndGet()`. Normalize in `activate(...)` with `Math.clamp(...)` for numbers,
   `trim(...)` for strings and `set(...)` / `AtomicReference<...>` for array-to-set/list/parsed
   fields (see existing `parse*`, `ticketPattern` and `validCron` helpers), never in the accessor:
   the
   accessor runs on every request and must be a cheap field read (or a trivial derivation), not a
   clamp or recomputation. `JobManagerSettings` is the only `@Designate` in the tree; tasks read
   configured values from it at run time.

3. **Optional shipped override:** `ui.config/src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config.author/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig.cfg.json`
   — no `JobManagerConfig` file ships in the repository; every key falls back to the annotation
   default unless a deployment supplies the PID (config pipeline or Web Console). If you add a
   shipped override, keep the file partial on purpose: absent keys come from the annotation default,
   so keys you do not set keep their defaults and existing config files do not need to list every
   key after upgrade. In a consuming project, put the same suffix under
   `ui.config/src/main/content/jcr_root/apps/<your-project>/osgiconfig/config.author/`.
4. **Optional absence handling:** if absence must be distinguishable from the default, read the
   properties map the way `activate(...)` already does
   (`properties != null && !properties.containsKey("topicPrefixes")`).
5. **Update docs and tests:**

   - **Optional diagnostics exposure:** If the key is non-secret and should appear in
     `GET …/api/diagnostics.model.json`, add it to both `EFFECTIVE_KEYS` (which populates
     `settingsKeys`) and `effectiveSettings(...)` in
     `core/src/main/java/io/github/rohithv16/aem/jobmanager/api/model/DiagnosticsModel.java`.
     Never add credential-bearing keys (webhook URLs, recipient addresses). Tuning bounds belong in
     `jobManager.bounds`.
   - **Optional readiness check:** If the key needs format validation, fails closed on invalid
     input, or needs an absence warning, add a check method in
     `core/src/main/java/io/github/rohithv16/aem/jobmanager/service/impl/ReadinessServiceImpl.java`
     and wire it into `report(...)`.
   - Add the key, default and clamp to [configuration.md](../../getting-started/configuration.md)
     and add a `CHANGELOG.md` `## Unreleased` entry (required by
     [`CONTRIBUTING.md`](../../../CONTRIBUTING.md)).
   - Add cases to `core/src/test/java/io/github/rohithv16/aem/jobmanager/config/JobManagerSettingsTest.java`
     for the default, clamp bounds, accessor and revision bump.
   - If the key drives scheduling, bind the same PID where the scheduler reads its configuration
     and update [scheduled-work.md](./scheduled-work.md).

A key that is not a method on `JobManagerConfig` has no accessor and the typed snapshot ignores it,
and the metatype UI will not show it. Read configured values through `JobManagerSettings`; do not
inject `JobManagerConfig` into other components or scrape the Felix console.
