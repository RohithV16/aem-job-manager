---
title: "Phase log format"
description: "The progress-log grammar the console renders as phase cards and other bundles can write and parse."
category: "Architecture and security"
order: 4
---
# Phase log format

The contract between a job that reports stages and the console's **Phases** view.

A job owns its progress log. The console reads that log and turns each line it recognizes into a
phase card. Both directions of that rule live in one class — `PhaseLog` in the exported
`io.github.rohithv16.aem.jobmanager.api` package — so a producing bundle writes lines with the same
implementation the console parses them with.

```mermaid
flowchart LR
    A["JobExecutor<br/>initProgress · incrementProgressCount"] --> B["Progress bar and step count"]
    A --> C["context.log(PhaseLog.line(n, text))"]
    C --> D["progressLog[] on the job"]
    D --> E["PhaseLog.parse<br/>JobMapper.phases"]
    E --> F["Phases cards<br/>COMPLETED · IN_PROGRESS · PENDING · FAILED"]
    G["context.result().message(text)"] --> H["Result block"]
```

<figure class="ajm-shot">
  <img src="../website-assets/console/console-job-popup.webp" alt="Failed job detail popup on the Phases tab: four numbered phase cards with Completed, Pending and Failed statuses, a 25% progress bar, and Logs and Properties tabs." width="1440" height="900" loading="lazy" decoding="async" />
  <figcaption><b>Phase cards in the console.</b> The same job detail renders the parsed phase cards beside progress, Metadata and the Result message; the raw lines stay available on the Logs tab.</figcaption>
</figure>

| Concern | Where |
| --- | --- |
| Write a conforming line | `PhaseLog.line(int number, String text)` |
| Parse a line | `PhaseLog.parse(String)` → `Optional<PhaseLog.Parsed>` |
| Quick test | `PhaseLog.isPhaseLine(String)` |
| Console-side parsing | `JobMapper.phases(...)` calls `PhaseLog.parse(...)` |
| Cards as JSON | `GET …/api/detail.model.json?id=<job>` → `phases[]`, `progressLog[]` |

## Producing lines

New job code should implement Sling's `JobExecutor` rather than `JobConsumer`: `process(Job,
JobExecutionContext)` receives the execution context that owns progress and log calls, while
`JobConsumer.process(Job)` cannot write progress or job-log lines. The dependency snippet and the
full producer example live in [Library consumers](../reference/library-consumers.md) — see
[Worked example: a JobExecutor with phase lines](../reference/library-consumers.md#worked-example-a-jobexecutor-with-phase-lines).

- `initProgress(...)` and `incrementProgressCount(...)` drive the progress bar, step count, ETA and
  the synthesized phase cards.
- `context.log(PhaseLog.line(n, ...))` populates the **Phases** cards and remains in the **Logs** tab.
- `context.result().message(...)` fills the **Result** block; failures feed **Parked** quarantine
  capture and failure notifications.
- `context.isStopped()` between batches keeps the console's **Stop** action responsive.
- `PhaseLog.line` folds newlines into spaces, returns `Phase N` with no separator when the text is
  `null` or blank after trimming, and throws `IllegalArgumentException` when `number < 1`. A line
  written with SLF4J goes to the instance log and never reaches the console.
- Progress logs are visible to console viewers and the notification relay and are **not**
  name-redacted by the property rules (inline credential scrubbing is still applied before they are
  returned), so scrub secrets before logging and log phase milestones rather than every record.

`TopicCatalog` discovers both `JobConsumer` and `JobExecutor` registrations when
`enableDynamicDiscovery=true`; a discovered topic appears only when it starts with a configured
`topicPrefixes` value (`topicMappings` adds mapped topics independently), and the console filters the
catalog to the caller's topic scope. See [Configuration](../getting-started/configuration.md).

## Where the cards come from

There are two sources, and only one of them needs a log line.

1. **Log lines.** Each distinct phase number in a matching `progressLog` line becomes a card; if the
   same number appears more than once, the last line wins. The trimmed line is the card's `message`
   and the trimmed text after the optional separator is its `detail`.
2. **Synthesis from the step counter.** A job that calls `initProgress(steps, …)` and
   `incrementProgressCount(...)` but writes no lines still gets one card per step, with an empty
   message and the detail `Step N of M`, capped at **40** cards. Only the `M` in the synthesized
   detail is clamped to 40; `progressSteps` itself is not clamped, and uncovered steps above 40 get
   no synthesized card.

That is why a job can show 30 phases while its Logs tab is empty: 30 cards came from the step
counter, not from 30 lines. If you want real text on the cards, write lines. A job doing both gets
log-derived cards for the stages it writes, plus synthesized `Step N of M` cards for any numbered
steps left uncovered (up to 40); the step counter also drives card status and the progress
percentage.

## The format

```
Phase <number><separator><text>
```

| Part | Rule |
| --- | --- |
| `Phase` | Case-insensitive: `Phase`, `phase`, `PHASE` |
| whitespace | One or more spaces or tabs after `Phase` |
| `<number>` | 1–9 digits, **1-based**. Ten digits is not a phase number |
| `<separator>` | Optional: `:`, `-`, `–` (en dash) or `—` (em dash), with up to 8 spaces or tabs before and after it |
| `<text>` | Everything after the separator, trimmed. May be empty |

The number is the card's identity. Two lines with the same number are **one** card and the later line
wins — writing the same stage twice shows its latest state, not two cards. Note that leading zeros
parse as the same integer (`Phase 01: init` collides with `Phase 1`), matching is single-line (no
`DOTALL`, so raw `\r`/`\n` fails to match), and 9+ spaces before `:` skips the optional separator
so `: text` becomes `detail`.

In the detail response, `phases[].message` is the trimmed line and `phases[].detail` is the text
after the separator (the `text` field returned by `PhaseLog.parse`).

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
| `IN_PROGRESS` | the card number is the finished step count + 1 while the job is `ACTIVE` |
| `PENDING` | every later card (including later cards on `QUEUED` or `STOPPED` jobs) |
| `FAILED` | the card number is the finished step count + 1 when the job ended in the `FAILED` bucket (`ERROR`, `GIVEN_UP`, `DROPPED` or null) |

A job that writes lines but never calls `initProgress` has `progressSteps = 0`: no percentage is
computed from steps (a succeeded job still reports 100%), and card statuses come only from the job
state and finished step count. Call `initProgress(steps, 0)` and `incrementProgressCount(1)` per
stage to get both.

## Verifying

Call `GET /apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job>`
(example for an `ACTIVE` job with `completedStep = 1` and `progressSteps = 2`):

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
`progressLog` unless the job has no log array (an empty log array returns `"progressLog": []`). The
list exporter returns the same data only with `includeDetails=true`; otherwise a list row omits
`progressLog` and has an empty `phases` array.

## Compatibility

- The format is additive: new accepted separators will not invalidate lines that already match; a
  line that stops matching stops producing a card.
- The parser is bounded on purpose (`\d{1,9}`, bounded whitespace, negative lookahead after the
  number) so a long non-matching log line cannot cause backtracking in a request.
- Only synthesized `Step N of M` cards are capped at 40; log-derived cards are not, so a producer
  writing 200 numbered stages gets 200 cards.
- Before returning lines, `JobMapper` applies a read-time redaction truncation ceiling of
  `MAX_REDACT_LINE_LENGTH = 8 * 1024` (8,192 UTF-16 characters), appending `…[truncated]` to
  oversized lines before inline credential scrubbing runs.

## Related

- [API reference](../reference/api.md) — the endpoint that returns `phases[]` and `progressLog[]`
- [Architecture](./architecture.md) — the bundle's exported packages
