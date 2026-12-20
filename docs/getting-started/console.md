---
title: "Using the console"
description: "Tour the Jobs, Trigger job and Parked views, job popup and full page, keyboard shortcuts, requeue and retrigger flows, saved views, pins, exports and audit trail."
category: "Getting Started"
order: 3
landing:
  - group: inspect
    order: 3
    title: "Popup, full page and keyboard flows"
    blurb: "Open a job in a popup or full page, use the command palette, requeue with lineage and retrigger with the same parameters."
---
# Using the console

This guide is the feature tour for **Tools → General → Job Manager**: navigation, keyboard shortcuts,
the Jobs and Trigger job views, the job popup and full page, safe write flows, requeue and retrigger,
saved views, pins, exports, Parked failures and the Audit, About and Admin pages. Each section links
to the reference page that owns the full contract.

## Console tour

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-tour-poster.webp" data-ajm-demo aria-label="Chaptered console tour: find and filter jobs, inspect and share a job, enable writes and preferences, trigger a job, retrigger with the same params, stop and requeue safely, Parked failures and redrive, and Audit, About and Admin">
    <source src="../website-assets/console/console-tour.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Chaptered console tour (2:51).</b> Eight focused chapters — find and filter jobs, inspect and share a job, enable writes and preferences, trigger a job, retrigger with the same params, stop and requeue safely, Parked failures and redrive, and Audit, About and Admin. Each chapter also plays separately in its section below. The player is muted and respects <code>prefers-reduced-motion</code>; use the controls to pause, seek or replay.</figcaption>
</figure>

<div class="ajm-shot-grid">
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-jobs.webp" alt="AEM Job Manager Jobs view with the state count strip, scope, topic, search, window and sort filters, status chips, Export CSV, Columns and density, and a job table." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Jobs.</b> State counts, filters, search, Export CSV and table layout controls.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-job-popup.webp" alt="Failed Payments Import job open in the job popup, showing Retry, Requeue and More actions, phases cards, progress and metadata." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Job popup.</b> A failed job opens over the list with the server-approved actions and phases.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-trigger.webp" alt="Trigger job page with the Payments Import topic selected, one typed parameter and a trigger reason." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Trigger job.</b> Pick a catalog topic, add typed parameters and submit with a reason.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-palette.webp" alt="Command palette open over the Jobs view with Payments typed and three matching Payments Import jobs listed." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Command palette.</b> Jump to a job, view, tab or command from the keyboard.</figcaption>
  </figure>
</div>

## Keyboard shortcuts

The console is usable without a pointer. These are the shortcuts wired in the current build.

| Key | Where | Result |
| --- | --- | --- |
| `⌘K` or `Ctrl+K` | Anywhere in the console, except an open confirmation or elevation dialog | Open or close the command palette. It can open over the job popup. |
| `↑` / `↓` or `Home` / `End` | Command palette | Move between ranked views, commands and jobs. |
| `Enter` | Command palette | Run the selected view, command or job. |
| `Esc` | Command palette | Close the palette and return focus. `Tab` also dismisses the palette. |
| `/` | Jobs view, when not typing in a field and no dialog is open | Focus the job search box. |
| `↑` / `↓`, `Home` / `End`, `PageUp` / `PageDown` | A focused job row in the table | Move row focus, scrolling the virtualised table as needed. |
| `Enter` | A focused job row | Open the job popup. |
| `←` / `→` or `Home` / `End` | Job detail **Phases / Logs / Properties** tabs | Switch detail tabs. |
| `Esc` | Popup, open menu or full-page detail | Close the innermost surface: an open disclosure first, then a dialog or popup, then the full page back to Jobs. |
| `Esc` | Confirmation or elevation dialog | Cancel the dialog unless the request is already in flight. |

The job table uses a roving tab index: one row is in the Tab order and the row's own open, copy-id,
Stop and Retry buttons are reached with `Tab`. Buttons and fields keep their normal browser keyboard
behavior; dialog focus returns to the control that opened it.

## Navigation and the shell

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-writes-preferences-poster.webp" aria-label="Enable writes and preferences demo: request time-boxed write access with a reason and ticket, show the amber writes-on status and its Disable control, switch to dark theme, UTC time zone and 10-second auto-refresh, and apply the shared Commerce failures view">
    <source src="../website-assets/console/console-writes-preferences.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Enabling writes, preferences and shared views (25s).</b> Request time-boxed write access with a reason, ticket and window, confirm the amber status and its <b>Disable</b> control, switch theme, time zone and auto-refresh, then apply the shared <b>Commerce failures</b> view.</figcaption>
</figure>

- **Views (left rail):** **Jobs**, **Trigger job** pinned directly under it, and **Parked** when the
  current identity can read audit data. **System** holds **Audit**, **About** and **Admin** when the
  role allows them. The sidebar toggle collapses the rail; a narrow viewport starts collapsed.
- **Breadcrumb:** `Tools · <console title> · <page>` keeps the current page named even with the rail
  collapsed.
- **Writes status:** the topbar shows whether writes are off (read-only mode), live for the current
  user, or available through **Enable writes** / **Disable**. An administrator eligible for
  break-glass can open the elevation dialog; the countdown and ticket appear in the status while the
  window is live. See [Access control](../security/access-control.md#break-glass-elevation).
- **Role and impersonation:** the role chip names the effective role. When an administrator is
  impersonating another user, a banner names both identities; every audit row keeps both.
- **Views, Preferences and Refresh:** **Views** applies built-in or shared filter presets. **Preferences**
  stores theme, Local/UTC time zone, auto-refresh cadence (Off / 5 / 10 / 30 / 60 seconds, default 30)
  and screen-reader change announcements per browser. The refresh button forces a refresh now; the
  job list also shows its next refresh countdown. Preferences are stored under `localStorage` keys
  described in [Frontend](../architecture/frontend.md#console-state).
- **Search and commands:** the search icon (and `⌘K` / `Ctrl+K`) opens the command palette. It ranks
  views, navigation, Refresh now, theme switch, **Copy link to this job** and jobs; palette job
  searches are debounced and query the server across all scopes, not only the current list or scope.
- **Palette results and copy link:** command palette results show a hint and group (Views, Navigate,
  Commands, Appearance, Jobs). **Copy link to this job** copies the current URL, including `?job=` when
  a job is open; if clipboard access is unavailable, the link appears in a selectable shell banner
  below the topbar, with a toast pointing to it.

## Jobs view

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-jobs-filters-poster.webp" aria-label="Jobs dashboard demo: switch Scope between Platform jobs for built-in OOTB jobs and Application jobs for custom topics, multi-select Active and Succeeded status chips, match the Failed preset, type payments in Search to narrow to one failed job, reset filters, toggle Compact and Comfortable density in Columns and density, and peek at Export CSV">
    <source src="../website-assets/console/console-jobs-filters.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Filtering the queue (24s).</b> Switch Scope from <b>Platform jobs</b> (built-in OOTB platform topics) to <b>Application jobs</b> (custom bundle topics) and back, multi-select <b>Active</b> and <b>Succeeded</b> status chips, then narrow with the <b>Failed</b> preset and Search <code>payments</code> before resetting; finish with <b>Compact</b> / <b>Comfortable</b> density in <b>Columns &amp; density</b> and an <b>Export CSV</b> peek.</figcaption>
</figure>

- **State strip:** the five counts (Active, Queued, Succeeded, Failed, Stopped) are facet counts for
  the current window before the status filter. Clicking a cell toggles that state filter, matching
  the status chips below the filter row.
- **Filters:** Scope (`Application jobs` for custom/application topics such as `com/…`, `Platform
  jobs` for built-in OOTB Sling/platform topics such as `org/apache/sling/…`, and `All jobs` for
  both), searchable multi-select Topics, Search (debounced, matches id/topic/queue/result), Window
  (`Last hour` through `All retained`), Sort (newest, oldest, longest, status, topic) and
  multi-select status chips (for example `Active` + `Succeeded` together, with the applied state
  count shown beside **Reset filters**). `Given up` and `Dropped` live under **Failed family** and
  narrow the `FAILED` bucket by raw Sling state. **Reset filters** returns to the default window;
  filters are stored per browser and are not in the URL.
- **Liveness:** the heading names what is filtered and the liveness line shows the refresh
  countdown. Polling pauses while the tab is hidden and stops when auto-refresh is Off. While active
  or queued work exists, list polling shortens to at most 5 seconds. A **N new since you started**
  pill jumps to the top and acknowledges arrivals once.
- **Table:** columns can be shown, hidden or moved up/down under **Columns & density**, and column
  headers can be dragged to reorder them; rows switch between **Compact** and **Comfortable** density.
  Required columns stay visible. The **Status** and other sortable headers write the same sort state as
  the Sort select. At narrow widths rows collapse to cards instead of hiding data.
- **Row controls:** copy the job id, open the job, and use the inline **Stop** or **Retry** icon when
  policy allows it. There is no bulk-selection mode: every write action targets one job, and the
  endpoint rejects multiple ids with `BULK_NOT_SUPPORTED`. Refused actions are not offered; the job
  popup explains each refusal under **More**.
- **Orphaned rows:** an active job whose executing pod is no longer heartbeating shows an **ORPHAN**
  pill under its status in the list. Opening it shows the warning banner that its instance has not
  written a heartbeat in the last 30 minutes and that Sling will reassign the job; the flag is an
  observation, not an action.
- **Exports:** **Export CSV** downloads the current filter set through `api/list.csv`, capped by
  `limits.maxExportRows`. If the matching count exceeds the cap, a confirmation shows the cap and
  available count before downloading the truncated file; the response headers carry
  `X-Jobs-Returned` / `X-Jobs-Available`. See [Operations](../operations/operations.md#performance)
  and the [HTTP API](../reference/api.md).
- **Paging:** the footer shows the loaded range and **Previous** / **Next**; scrolling to the end
  loads more pages. A refused or expired cursor shows a banner and resets the list to page one
  rather than mixing pages.
- **Views:** the **Views** menu offers the built-in presets **Needs triage** (failed jobs, last 7 days,
  newest first), **Running now** (active and queued, last 6 hours) and **Today's failures** (last 24
  hours). Shared team views are saved in `/conf/aem-job-manager/views`; every console member can apply
  them, only an administrator can create, replace or remove them (and only while writes are enabled).
  A shared view restores every saved filter dimension and respects each recipient's own role and
  topic scope. The applied view chip appears in the topbar next to the **Views** and **Preferences**
  controls and its `×` clears back to the default view. See
  [Shared views and job links](../architecture/frontend.md#shared-views-and-job-links).
- **Pins:** the pin button on a job detail adds the job to the sidebar **Pinned** section for this
  browser and instance (up to 20). Pinned jobs keep their state snapshot and live state poll while
  non-terminal and auto-refresh is on; state changes use the same screen-reader announcements.
  Pins are local to the browser, not shared team state.

## Job popup and full page

Clicking a row or pressing `Enter` on a focused row opens the same job detail in a **popup over the
Jobs list**. Arriving with a `?job=<id>` URL (from an audit row, a shared link or a bookmark) opens
the **full page** directly, because a link requests the page rather than a dialog. The popup's
**Open full page** button switches to the full-page view, and **Back to jobs** or `Esc` returns to
the list with its scroll position and row focus restored.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-job-share-poster.webp" aria-label="Job popup and share link demo: open the orphaned Catalog Sync job in the popup to see its ORPHAN warning banner, point at Copy log and Download log in Logs, view Properties, expand to full page, pin the job to the sidebar, then use Copy link to this job from the command palette with command-K or Ctrl-K and confirm Link copied">
    <source src="../website-assets/console/console-job-share.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Inspecting, pinning and sharing a job (21s).</b> Open the orphaned <b>Catalog Sync</b> job to see its <b>ORPHAN</b> warning banner, review Logs export controls and Properties, expand to full page, pin it to the sidebar, then open the command palette with <code>⌘K</code> / <code>Ctrl+K</code> and copy a direct job link.</figcaption>
</figure>

<figure class="ajm-shot ajm-shot--feature">
  <img src="../website-assets/console/console-job-more.webp" alt="Failed Payments Import job in the popup with the Logs tab active and the More menu open, showing Trigger new job with same params, Remove, and the refusal explaining that Stop is unavailable." width="1440" height="900" loading="lazy" decoding="async" />
  <figcaption><b>Popup detail with Logs and More open.</b> Retry and Requeue stay beside More; More contains Trigger new job with same params, Remove, and the explanation for each refused action.</figcaption>
</figure>

- **Popup behavior:** the popup is a modal over the list. `Esc` or the backdrop closes it, `Tab`
  stays inside it, the page behind does not scroll, and focus returns to the row that opened it.
  The list stays mounted underneath, so returning does not reload it. Confirmation dialogs opened
  from the popup sit above it and own `Esc` until they close.
- **Header:** status pill, raw `Sling · <state>` chip when it differs from the bucket, copyable job
  id, topic label and path, created instance and assigned instance, plus the **orphaned** warning
  when a non-terminal job's executing pod is no longer heartbeating. Requeue lineage links
  (**Requeued from**, **root**, **Requeued as**) open the related job. A queued job whose queue is
  suspended or has no handler shows a **Not processing now** banner with the queue's counts,
  suspended state, retry/max-parallel metadata and assignment.
- **Progress and metadata:** the progress bar and step count come from Sling's job context; an active
  job without a step count shows **No step count reported by this job**, while terminal jobs show
  their state label, and ETA appears when supplied. The **Metadata** side panel
  lists State, Queue, Created/Started/Finished (zoned timestamps on hover), Duration, Retries,
  Progress and Job id. **Result** shows the job's result message. **Related** links jump to recent
  jobs on the topic and the last successful run on the topic within the retained window.
- **Tabs:** **Phases** renders the parsed phase cards and their statuses; **Logs** shows the raw
  progress log with **Copy log** and **Download log** (a `.txt` file named from the short job id);
  **Properties** lists sorted readable properties. Empty states name what is missing. Use the
  arrow/Home/End keys while a tab has focus. Phase card derivation is specified in
  [Phase log format](../architecture/phase-log-format.md).
- **Missing job:** a job that fell out of retention or was removed shows a clear empty state with
  **Back to jobs** and **Retry**, not a blank panel.

## Stop, retry, requeue and remove

The action bar is built from the server's per-job capability matrix: a **FAILED** job leads with
**Retry**, a live job leads with **Stop**, other eligible verbs stay inline next to it, and **Remove**
plus refused verbs live under **More**. A job with no available actions says **Read-only mode —
actions unavailable** or **No actions available for this job**; it never renders a dead button.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-stop-requeue-poster.webp" aria-label="Stop and requeue demo: stop an active Payments Import job from its row with a reason, show the row and counts change to STOPPED, then open a failed Payments Import job, requeue it with a reason in the confirmation dialog, and click the Requeued as job-0014-import lineage link to open the new job detail">
    <source src="../website-assets/console/console-stop-requeue.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Stopping and requeuing safely (21s).</b> Stop an active job from its row with a reason — the row and counts update to <b>STOPPED</b> — then open a failed job and requeue it through the confirmation dialog; click <b>Requeued as job-0014-import</b> to open the new job's lineage.</figcaption>
</figure>

| Action | What it does | Notes |
| --- | --- | --- |
| **Stop** | Asks Sling's Job Manager to stop an active or queued job, then observes the job for a short window. | Outcomes include `STOPPED`, `STOP_REQUESTED` when it is still pending, and `CANCELLED_OTHER` when the job finished another way. A pending stop is `202` and the list keeps polling. |
| **Retry** | Asks Sling's Job Manager to queue the existing job for another attempt. | Requires an eligible state and retry budget; `RETRIES_EXHAUSTED` explains a spent budget. |
| **Requeue** | Creates a **new** job on the same topic with the source job's payload properties and lineage. | The clone carries `ajm:requeuedFrom`, `ajm:requeuedBy`, `ajm:requeuedAt` and `ajm:rootJobId`; platform bookkeeping (`event.job.*`, `slingevent:`, `jcr:`, `rep:`) is not copied (the current filter does not strip `sling:` properties). A second requeue returns the existing clone (`ALREADY_REQUEUED`). Requeueing a `SUCCEEDED` job needs `allowRerun=true`, otherwise it is refused `RERUN_NOT_ALLOWED`; a suspended queue or non-terminal job is refused. |
| **Remove** | Removes the job history entry. | This does **not** undo side effects. Removing the currently open job closes its detail. |

**Confirmation and proof.** Choosing an action opens a confirmation dialog. The console sends a
server dry-run plan before you submit: the dialog shows how many jobs will be affected, lists
blocked rows with the refusal clause, and requires a reason when `requireReason` is enabled (minimum
length from `minReasonLength`, 3 by default, 500 characters maximum in the dialog). A fresh
`requestId` is minted when the dialog opens, so a repeated click or retry returns the stored result
and reports **Replayed** rather than running the action twice. The applied outcome is shown in a
toast; refused or skipped outcomes include the reason and message. Every applied action writes
write-ahead `INTENT` and outcome audit records, and an **Audit incomplete** warning appears if the
action succeeded without its audit row. Write gates, role rules, dry-run/idempotency fields and
outcome codes are defined in [Access control](../security/access-control.md),
[Audit trail](../security/audit-trail.md) and [HTTP API](../reference/api.md#post-apiaction).

## Trigger a job and retrigger with the same parameters

The **Trigger job** page creates one job immediately on a catalog topic. It is a standalone page
pinned under **Jobs** in the sidebar; there is no schedule editor and nothing in the console
schedules future work.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-trigger-job-poster.webp" aria-label="Trigger a job demo: select the Payments Import topic, add a batchSize parameter, change its Type from Text to Number and enter value 250, enter a trigger reason, submit the form, and open the newly created job detail with its Job triggered toast">
    <source src="../website-assets/console/console-trigger-job.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Triggering a job (14s).</b> Pick the <b>Payments Import</b> topic, add a typed parameter (<code>batchSize</code>, Type <b>Number</b>, value <code>250</code>), enter a reason and submit; the new job opens in the detail view.</figcaption>
</figure>

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-retrigger-job-poster.webp" aria-label="Retrigger from an existing job demo: open the More actions menu on a failed job and read the Remove action and disabled Stop explanation, choose Trigger new job with same params, edit the prefilled runId value, and show the Trigger job page with the source job's topic and three parameters prefilled from the source job">
    <source src="../website-assets/console/console-retrigger-job.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Retriggering from an existing job (14s).</b> The detail <b>More</b> menu shows <b>Remove</b> and why Stop is unavailable; <b>Trigger new job with same params</b> opens the Trigger job page with three prefilled parameters, and editing the prefilled <code>runId</code> shows why to edit rather than requeue.</figcaption>
</figure>

- **Permission and topics:** an operator or administrator with writes enabled can use the form.
  A viewer, or any user in read-only mode, sees why the form is disabled. The Topic list comes from
  the catalog, filtered to the caller's topic scope (`topicOperatorGroups`). Dynamic discovery adds a
  registered `JobConsumer` or `JobExecutor` topic only when `enableDynamicDiscovery` is on and the
  topic starts with a configured `topicPrefixes` entry; `topicMappings` adds mapped topics
  independently. A registered handler whose topic is neither mapped nor covered by a configured
  prefix is not listed. See [Configuration](./configuration.md).
- **Start from an existing job:** paste a job id under **Start from an existing job** and click
  **Load parameters** to use that job's payload as a template. On a clean form, changing the Topic
  automatically loads the last successful job on that topic; if you have edits, the console asks
  **Replace mine** or **Keep mine** instead of discarding your work. The detail page's **More** menu
  has **Trigger new job with same params**, which opens this page with the current job already
  loaded as the template.
- **Parameters:** edit text, number or true/false typed rows, add new rows, rename keys or remove
  template rows. Redacted and size-truncated template values are display-only placeholders; their
  real server-side values stay in the template unless you replace or remove them, so secrets never
  need to be shown. Platform-owned keys (`event.job.*`, `slingevent:`, `sling:`, `jcr:`, `rep:`,
  `ajm:requeued*`, `ajm:rootJobId`) cannot be set. Only edited/added rows travel as overrides;
  untouched template rows keep their raw server values and removed rows are sent in `removeKeys`.
- **Reason, idempotency and audit:** the form requires a reason under the same `requireReason` /
  `minReasonLength` rule, then **Trigger job now** submits one `POST …/api/trigger.json` with a
  `requestId` that rotates whenever the form changes. A repeated submission with the same request
  replays the created job instead of creating another one. The action is audited `JOB_TRIGGER`
  (`INTENT`, then `OK` or `ERROR`), the new job opens in the detail view on success, and parameter
  values are **not** written to the audit trail or notification relay. Job properties are stored on
  the job itself, so do not paste secrets into parameters.
- **Retrigger vs requeue:** **Requeue** is the single-job clone of a finished job with lineage and no
  parameter editing; it still goes through the confirmation and reason dialog. **Trigger new job with
  same params** opens an editable template so you can
  change a few parameters, add or remove keys, or trigger another job on the same topic before the
  source job ages out of history. The full endpoint contract, including template topic mismatch and
  preserved raw values, is in the [HTTP API reference](../reference/api.md).

## Make job details richer with a JobExecutor

The console renders whatever your job reports. If you own a custom job topic and want useful
**Phases**, **Logs**, progress and **Result** in the detail view, notifications and exports,
implement Sling's `JobExecutor` and write progress plus `PhaseLog` lines through its
`JobExecutionContext`:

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

- **Why JobExecutor:** `JobExecutor.process(Job, JobExecutionContext)` receives the execution context
  directly, so one component can report initial progress, increment steps, write progress log lines,
  check cooperative stop requests and return a success/failure/cancel result with a message.
  `JobConsumer` remains supported for existing jobs and is still discovered, but its `process(Job)`
  does not receive an execution context; new job code gets the richer surface from `JobExecutor`.
- **What lights up in the console:** `context.initProgress(...)` and `incrementProgressCount(...)`
  drive the progress bar, step count, ETA and phase card statuses; `PhaseLog.line(...)` lines become
  **Phases** cards and remain in the **Logs** tab, where they can be copied or downloaded. The result
  message from `context.result().message(...)` appears under **Result**; failed jobs can be captured
  into **Parked** failures and failure notifications include a redacted log excerpt or `.txt`
  attachment. The same `phases[]` / `progressLog[]` data is returned by the detail endpoint and
  list `includeDetails=true`, and the `PhaseLog` helpers are available to any bundle from the
  exported `api` package. See [Phase log format](../architecture/phase-log-format.md) and
  [Library consumers](../reference/library-consumers.md).
- **Keep logs useful:** log phase boundaries and meaningful progress rather than every record; scrub
  secrets before logging; call `context.isStopped()` between batches so Stop remains responsive; and
  return `context.result().failed(...)` (optionally with a retry delay) on failure so the Result
  message explains what went wrong. Progress logs are not name-redacted by the property rules, so
  treat them as visible to viewers and the notification relay.

## Parked failures and redrive

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-parked-redrive-poster.webp" aria-label="Parked failures and redrive demo: open the Parked view with three stored failure records, choose Redrive on Payments Import, enter a required reason in the confirmation dialog, and show the redriven record with its audit success toast">
    <source src="../website-assets/console/console-parked-redrive.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Parked failures and redrive (14s).</b> Open <b>Parked</b> to see failures kept after their history entries are gone, choose <b>Redrive</b>, record a required reason, and watch the stored payload requeue as a new job with a reasoned, audited outcome.</figcaption>
</figure>

**Parked** lists terminal failures (`ERROR`, `GIVEN_UP`, `DROPPED`; not a manual `STOPPED` job) that
the package snapshotted from Sling's cancelled-job persistence before the job history entry was
removed. It is visible to administrators and identities with `canViewAudit`; the list shows the
topic, short job id, fingerprint, captured time and a result snippet, with **Refresh**.

- **Redrive:** when the caller can requeue and writes are enabled, a record without a prior redrive
  shows **Redrive**. Confirming sends `POST …/api/quarantine` with the record `id` and `reason`; the
  action is audited `REDRIVE` with `INTENT` then `REDRIVEN` on success (`ERROR` if creation fails),
  creates a new job from the stored properties with `ajm:requeuedFrom` lineage, and marks the record as
  redriven. Repeating work is intentional and audited.
- **Refusals:** a record with redacted or omitted properties (`propertiesOmitted` or a property
  containing `[REDACTED]`) answers `outcome: "REFUSED"`, is audited only as `REFUSED` without an
  `INTENT` row, and never creates a job; the console shows the refusal message. Redrive requires an
  operator role, effective writes and a topic in the caller's scope, plus a reason when
  `requireReason` is enabled; an out-of-the-box topic still follows `allowOotbOperations`.
- **Capture limits and retention:** snapshots cap the result message, properties, stack and log tail
  and are bounded by `quarantineRetentionDays` (14) and `quarantineMaxMegabytes` (64). Lists and
  record reads are administrator-only and both are audited as `QUARANTINE_READ`; detailed payload
  limits, redaction/redact actions and API shapes are in
  [HTTP API](../reference/api.md#get-apiquarantine-and-post-apiquarantine-f25) and
  [Access control](../security/access-control.md#triage-and-scheduling-endpoints).

## Audit, About and Admin pages

Use the **System** section in the left rail to switch between **Audit**, **About** and **Admin**; the active page is highlighted and the rail stays visible on each page.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-audit-about-admin-poster.webp" aria-label="Audit, About and Admin demo: open the Audit trail table, hover Export CSV, Purge retention and a job link, then the About page with healthy PASS readiness and console health cards, then the Admin page with instance, access, notifications and saved views cards">
    <source src="../website-assets/console/console-audit-about-admin.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Audit, About and Admin (20s).</b> Walk the audit trail and its <b>Export CSV</b>, <b>Purge retention</b> and job-link controls, then the About readiness, healthy console health and queue cards, then the Admin instance, access, notifications and shared-views cards.</figcaption>
</figure>

- **Audit** (administrator / `canViewAudit`): the append-only trail of writes, refusals, elevation,
  read rows when read auditing is enabled, exports, redrives and purge, with columns Time, Action,
  Actor, Job, Outcome, Message, Duration and Request. Filter by presets **Today**, **Last 24 hours**,
  **Last 7 days**, **My actions**, or exact From/To dates, Action, Outcome, Actor, Job id and Request
  id; choose limit 100/500/2000. **Refresh**, **Export CSV** (same filters, capped by
  `maxExportRows`) and **Purge retention** (administrator plus effective writes, confirmed against
  the configured retention days) sit in the heading. Job ids open the job detail; request ids copy to
  the clipboard; the table is a keyboard-focusable scroll region. See
  [Audit trail](../security/audit-trail.md).
- **About:** the readiness doctor (same checks as the `AEM Job Manager readiness` Sling health
  check, with a fix line on failures), console health rows, the queue board with SLO state, depth,
  p95/oldest wait, completion rate, drain ETA and stalled detail, a queue CSV link, the
  administrator-only **Diagnostics** report, and the **Query limits**, **Edge protection** and
  **API surface** panels. See [Operations](../operations/operations.md).
- **Admin** (administrator / `canViewAudit`): instance facts (instance id, version, profile, tier,
  run modes, environment), **Your access** (identity, role, writes, per-action capabilities, topic
  scope, audit and elevation statement), the **Notifications** status card (configured channels,
  failure/operation toggles, success digest, last outcome/error and per-instance counters, with no
  recipients or webhook URLs), shared view management, readiness rows, AEM tool links and limits
  (page cap, export cap, minimum reason length, audit retention). See
  [Notifications](../operations/notifications.md) and [Configuration](./configuration.md).

## Reset local console state

The console stores browser preferences under console-wide `aem.jobmanager.*` keys (filters, last tab
and view, theme override, time zone, refresh cadence) and instance-scoped `ajm.<instanceId>.*` keys
(columns, density, screen-reader announcements and pins). To reset this browser's console state, clear
those keys from `localStorage` and reload; saved team views live on the instance under
`/conf/aem-job-manager/views`, not in the browser. See
[Frontend — Console state](../architecture/frontend.md#console-state).
