---
title: "Add a configuration key"
description: "Add a typed JobManagerConfig key, mirror it in JobManagerSettings, and handle deployment overrides."
category: "Contributing"
order: 6
---
# Add a configuration key

The key name is the **interface method name**, exactly; the file name is the PID. Make the three
required edits below, then handle the conditional fourth case only if absence must be distinguished
from the default.

1. `config/JobManagerConfig.java` — the `@ObjectClassDefinition` member with a safe default:

   ```java
   @AttributeDefinition(name = "Quarantine retention (days)",
           description = "A captured failure older than this is evicted, oldest first.",
           type = AttributeType.INTEGER)
   int quarantineRetentionDays() default 14;
   ```

2. `config/JobManagerSettings.java` — a `volatile` field, the copy in `activate(...)` with the clamp,
   and the accessor:

   ```java
   private volatile int quarantineRetentionDays = 14;

   @Activate
   @Modified
   void activate(JobManagerConfig config, Map<String, Object> properties) {
       quarantineRetentionDays = Math.max(1, config.quarantineRetentionDays());
   }

   public int quarantineRetentionDays() { return quarantineRetentionDays; }
   ```

   Clamp in `activate(...)` (`Math.max`, `Math.min`, `trim`, `set(...)`), never in the accessor: the
   accessor runs on every request and must be a field read. `JobManagerSettings` is the only
   `@Designate` in the tree; tasks read configured values from it at run time.

3. `config.author/…JobManagerConfig.cfg.json` — no `JobManagerConfig` file ships in the repository;
   every key falls back to the annotation default unless a deployment supplies the PID (config
   pipeline or Web Console). If you add a shipped override, keep the file partial on purpose:
   absent keys come from the annotation default, keeping an existing PID valid after upgrade.
4. If absence must be distinguishable from the default, read the properties map the way
   `activate(...)` already does (`properties != null && !properties.containsKey("topicPrefixes")`).

A key that is not a method on `JobManagerConfig` has no accessor and is silently ignored, and the
metatype UI will not show it. Never read configuration with `@Reference` on another component or by
parsing the Felix console.

