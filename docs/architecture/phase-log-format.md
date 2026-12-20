---
title: "Phase log format"
description: "The progress-log grammar the console renders as phase cards and other bundles can write and parse."
category: "Architecture"
order: 4
landing:
  - group: build
    order: 3
    title: "Richer job logs with PhaseLog"
    blurb: "Implement JobExecutor and write PhaseLog lines plus progress steps so Phases, Logs, progress and exports show what the job is doing."
---
# Phase log format

The contract between a job that reports stages and the console's **Phases** view.

A job owns its progress log. The console reads that log and turns each line it recognises into a
phase card. Both directions of that rule live in one class — `PhaseLog` in the exported
`io.github.rohithv16.aem.jobmanager.api` package — so a producing bundle writes lines with the same
implementation the console parses them with.

| Concern | Where |
| --- | --- |
| Write a conforming line | `PhaseLog.line(int number, String text)` |
| Parse a line | `PhaseLog.parse(String)` → `Optional<PhaseLog.Parsed>` |
| Quick test | `PhaseLog.isPhaseLine(String)` |
| Console-side parsing | `JobMapper.phases(...)` calls `PhaseLog.parse(...)` |
| Cards as JSON | `GET …/api/detail.model.json?id=<job>` → `phases[]`, `progressLog[]` |

## Prefer JobExecutor for new job code

**New job code should implement Sling's `JobExecutor`, not `JobConsumer`.** `JobExecutor.process(Job,
JobExecutionContext)` receives the execution context directly, so the job can report every source of
console detail from one component: initial progress and step increments, `PhaseLog` lines, a
cooperative stop check, and a success/failure/cancel result with a message. `JobConsumer` remains
supported for existing jobs (and is still discovered), but its `process(Job)` has no
`JobExecutionContext` parameter, so it cannot write progress or job-log lines through the context.
On AEMaaCS, register the executor with `JobExecutor.PROPERTY_TOPICS`:

```java
import io.github.rohithv16.aem.jobmanager.api.PhaseLog;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.service.component.annotations.Component;

@Component(
    service = JobExecutor.class,
    property = JobExecutor.PROPERTY_TOPICS + "=com/acme/import")
public class ImportExecutor implements JobExecutor {

    @Override
    public JobExecutionResult process(Job job, JobExecutionContext context) {
        context.initProgress(3, 0);

        context.log(PhaseLog.line(1, "PREPROCESSING — reading source records"));
        context.incrementProgressCount(1);
        if (context.isStopped()) {
            return context.result().cancelled();
        }

        context.log(PhaseLog.line(2, "IMPORTING — 250 records"));
        context.incrementProgressCount(1);

        context.log(PhaseLog.line(3, "FINALIZING — refreshing indexes"));
        context.incrementProgressCount(1);
        return context.result().message("Imported 250 records").succeeded();
    }
}
```

`TopicCatalog` discovers both `JobConsumer` and `JobExecutor` service registrations when
`enableDynamicDiscovery=true`; a discovered topic is added only when it starts with one of the
configured `topicPrefixes` values (`topicMappings` adds mapped topics independently), and the console
then filters the catalog to the caller's topic scope. A registered executor's topic therefore appears
in the console's topic filters and the **Trigger job** page only when discovery or a mapping adds it;
see [Configuration](../getting-started/configuration.md). The richer contract pays off directly in the
console:

- `initProgress(...)` and `incrementProgressCount(...)` drive the progress bar, step count, ETA and
  the derived phase-card statuses.
- `context.log(PhaseLog.line(n, ...))` lines populate the **Phases** cards and remain in the **Logs**
  tab, where they can be copied or downloaded; non-matching lines still appear in **Logs**.
- `context.result().message(...)` fills the **Result** block, and failures feed **Parked**
  quarantine capture and failure notifications (with a redacted log excerpt or `.txt` attachment).
- `context.isStopped()` between batches keeps the console's **Stop** action responsive instead of
  waiting for the whole job to finish.
- Progress logs are visible to console viewers and the notification relay and are **not** name-redacted
  by the property rules, so scrub secrets before logging and log phase milestones rather than every
  record.

The same `phases[]` and `progressLog[]` data is returned by the detail endpoint and by list rows with
`includeDetails=true`; the full endpoint shape is in [HTTP API](../reference/api.md). For a worked
`JobExecutor` example using `PhaseLog` plus parsing facts, see
[Library consumers](../reference/library-consumers.md#worked-example-a-jobexecutor-with-phase-lines).

## Where the cards come from

There are two sources, and only one of them needs a log line.

1. **Log lines.** Every `progressLog` line that matches the format becomes a card. The line is the
   card's message and the text after the separator is its detail.
2. **Synthesis from the step counter.** A job that calls `initProgress(steps, …)` and
   `incrementProgressCount(...)` but writes no lines still gets one card per step, with an empty
   message and the detail `Step N of M`, capped at **40** cards (the displayed total is clamped
   to 40 as well).

That is why a job can show 30 phases while its Logs tab is empty: 30 cards came from the step
counter, not from 30 lines. If you want real text on the cards, write lines. A job doing both gets
log-derived cards for the stages it writes, plus synthesized `Step N of M` cards for any numbered
steps left uncovered; the step counter also drives card status and the progress percentage.

## The format

```
Phase <number><separator><text>
```

| Part | Rule |
| --- | --- |
| `Phase` | Case-insensitive: `Phase`, `phase`, `PHASE` |
| whitespace | One or more spaces or tabs after `Phase` |
| `<number>` | 1–9 digits, **1-based**. Ten digits is not a phase number |
| `<separator>` | Optional: `:`, `-`, `–` (en dash) or `—` (em dash), with optional spaces or tabs |
| `<text>` | Everything after the separator, trimmed. May be empty |

The number is the card's identity. Two lines with the same number are **one** card and the later line
wins — writing the same stage twice shows its latest state, not two cards.

### Accepted

| Line | Number | Detail |
| --- | --- | --- |
| `Phase 1: PREPROCESSING` | 1 | `PREPROCESSING` |
| `Phase 2 - loading the delta` | 2 | `loading the delta` |
| `phase 3: done` | 3 | `done` |
| `Phase 4 — FINALIZE` | 4 | `FINALIZE` |
| `Phase 5` | 5 | *(empty)* |
| `  Phase 6: trimmed  ` | 6 | `trimmed` |

### Ignored

`Phases are 30 but logs are zero` · `Step 1 of 30` · `Phase` · `Phase abc: text` ·
`Phase 0: before the start` · `Phase 1234567890: too long` · `Started phase 2`

Non-matching lines are not errors — they still appear in the Logs tab, they just do not become
cards.

## Card status

Derived, never written by the producer:

| Status | When |
| --- | --- |
| `COMPLETED` | the job succeeded, or the card's number is within the finished step count |
| `IN_PROGRESS` | the card number is the finished step count + 1 while the job is still active |
| `PENDING` | every later card |
| `FAILED` | the card number is the finished step count + 1 when the job ended in a failed state |

A job that writes lines but never calls `initProgress` has `progressSteps = 0`: no percentage is
computed from steps (a succeeded job still reports 100%), and card statuses come only from the job
state and finished step count. Call `initProgress(steps, 0)` and `incrementProgressCount(1)` per
stage to get both.

## Writing a line from a JobExecutor

The only writer is `JobExecutionContext.log(String, Object...)`. A line written with SLF4J goes to
the instance log and never reaches the console — that is the usual reason a Logs tab is empty.

```java
import io.github.rohithv16.aem.jobmanager.api.PhaseLog;

context.initProgress(4, 0);
context.log(PhaseLog.line(1, "PREPROCESSING — reading 42 records"));
context.incrementProgressCount(1);
```

`PhaseLog.line` folds newlines into spaces, so a multi-line message stays one card, returns
`Phase N` with no separator when the text is empty, and refuses a number below 1 (a `Phase 0` would
sort before every real stage).

### Dependency

The class ships in the bundle's exported `api` package, so it is an ordinary compile dependency —
`provided` scope, because AEM supplies it at runtime:

```xml
<dependency>
  <groupId>io.github.rohithv16</groupId>
  <artifactId>aem-job-manager.core</artifactId>
  <version>1.1.0</version>
  <scope>provided</scope>
</dependency>
```

bnd then generates the `Import-Package` entry from the usage. The service user of the producing
bundle needs no extra permissions: job logs are written through the job manager, not the repository.

### API generations differ

`JobExecutionContext.log` is present in **Sling Event 4.x** but absent from the **AEM 6.5 uber-jar**
(`com.adobe.aem:uber-jar:6.5.x`), which only exposes `initProgress`, `incrementProgressCount`,
`isStopped` and `result`. A bundle that compiles against the uber-jar therefore cannot call it
directly. Two ways out:

1. Compile against the Sling Event API (`org.apache.sling:org.apache.sling.event`, `provided`) so the
   method is visible, or
2. Reach it reflectively:

```java
private static final Method LOG = findLog();   // JobExecutionContext.class.getMethod("log", String.class, Object[].class)

static void write(JobExecutionContext context, String line) {
    if (LOG == null) {
        return;                       // an older job API: the job still runs, without a job log
    }
    try {
        LOG.invoke(context, line, new Object[0]);
    } catch (ReflectiveOperationException | RuntimeException ignored) {
        // a job log is diagnostic; never fail the job it describes
    }
}
```

Whichever route, keep the fallback: on an instance without the method the job must still run.

## Verifying

Call `GET …/api/detail.model.json?id=<job>`:

```json
"progressLog": [
  "Phase 1: PREPROCESSING — reading 42 records",
  "Phase 2: PROCESSING"
],
"phases": [
  { "number": 1, "message": "Phase 1: PREPROCESSING — reading 42 records",
    "detail": "PREPROCESSING — reading 42 records", "status": "COMPLETED" },
  { "number": 2, "message": "Phase 2: PROCESSING", "detail": "PROCESSING", "status": "IN_PROGRESS" }
]
```

The detail exporter always includes details: it returns `phases` (possibly empty) and includes
`progressLog` when the job has lines. The `includeDetails=true` query parameter belongs to the list
exporter, where it adds phase, log and property details to each row; without it a list row omits
`progressLog` and has an empty `phases` array.

## Compatibility

- The format is additive: new accepted separators will not invalidate lines that already match. A
  line that stops matching simply stops producing a card (it still appears in the Logs tab).
- The parser is bounded on purpose (`\d{1,9}`, bounded whitespace, negative lookahead after the
  number) so a long non-matching log line cannot cause backtracking in a request.
- Card numbers are not capped for log-derived cards; the 40-card cap applies only to the synthesised
  `Step N of M` cards, so a producer writing 200 numbered stages gets 200 cards.

## Related

- [API reference](../reference/api.md) — the endpoint that returns `phases[]` and `progressLog[]`
- [Architecture](./architecture.md) — the bundle's exported packages
