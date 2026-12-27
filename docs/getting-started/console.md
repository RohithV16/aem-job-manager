---
title: "Using the console"
description: "Tour the Jobs, Trigger job and Parked views, job popup and full page, keyboard shortcuts, requeue and retrigger flows, saved views, pins, exports and audit trail."
category: "Start here"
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

## Tour

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-tour-poster.webp" data-ajm-demo aria-label="Chaptered console tour: open Job Manager from AEM Tools General, find and filter jobs, inspect and share a job, enable writes and preferences, trigger a job, retrigger with the same params, stop and requeue safely, Parked failures and redrive, and Audit, About and Admin">
    <source src="../website-assets/console/console-tour.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Chaptered console tour (2:15).</b> Opens with the <b>00</b> prelude launching <b>Job Manager</b> from AEM <b>Tools → General</b>, then eight focused chapters — find and filter jobs, inspect and share a job, enable writes and preferences, trigger a job, retrigger with the same params, stop and requeue safely, Parked failures and redrive, and Audit, About and Admin. The prelude was captured on a local AEM SDK author instance (Portfolio Demo Job); the chapters use the illustrative demo fixtures (Payments Import, Catalog Sync, Vendor Ingest). Each chapter also plays separately in its section below. The player is muted and respects <code>prefers-reduced-motion</code>; use the controls to pause, seek or replay.</figcaption>
</figure>

<div class="ajm-shot-grid">
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-jobs.webp" alt="AEM Job Manager Jobs view with counts on the Status filter chips, Scope and Topics filters, Search, Window, Sort, Export CSV, Columns and density, and the job table." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Jobs.</b> Window counts live on the Status chips beside filters, search, Export CSV and table layout controls.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-job-popup.webp" alt="Failed Payments Import job open in the job popup, showing Retry, Requeue and Remove actions, phase cards, progress and metadata." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Job popup.</b> A failed job opens over the list with the server-approved actions and phases.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-trigger.webp" alt="Trigger job page with a catalog topic selected, one typed parameter row and a trigger reason." width="1440" height="900" loading="lazy" decoding="async" />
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
| `Esc` | Command palette | Close the palette and return focus. `Tab` cycles focus within the palette instead of closing or leaving it. |
| `/` | Jobs view, when not typing in a field and no dialog is open | Focus the job search box. |
| `↑` / `↓`, `Home` / `End`, `PageUp` / `PageDown` | A focused job row in the table | Move row focus, scrolling the virtualized table as needed. |
| `Enter` | A focused job row | Open the job popup. |
| `←` / `→` or `Home` / `End` | Job detail **Phases / Logs / Properties** tabs | Switch detail tabs. |
| `Esc` | Popup, open menu or full-page detail | Close the innermost surface: an open disclosure first, then a dialog or popup, then the full page back to Jobs. |
| `Esc` | Confirmation or elevation dialog | Cancel the dialog unless the request is already in flight. |

The job table uses a roving tab index: one row is in the Tab order and the row's own open, copy-id,
Stop and Retry buttons are reached with `Tab`. Buttons and fields keep their normal browser keyboard
behavior; dialog focus returns to the control that opened it.

## Navigation and the shell

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-aem-navigation-poster.webp" aria-label="AEM Tools navigation demo: open the AEM global navigation on Tools with General selected, scroll to the highlighted Job Manager tile, select it, and open the Job Manager console inside AEM's author shell">
    <source src="../website-assets/console/console-aem-navigation.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Launching from AEM.</b> Open the AEM global navigation, choose <b>Tools → General</b>, scroll to the highlighted <b>Job Manager</b> tile, and select it. The tile opens <code>/apps/aem-job-manager/content/dashboard.html</code> inside AEM's author shell. This prelude uses a local AEM SDK author instance; the chapters below use the illustrative demo fixtures.</figcaption>
</figure>

- **Views (left rail):** **Jobs**, **Trigger job** pinned directly under it, and **Parked** for
  administrators. **System** holds **About** for every console role, plus **Audit** and **Admin**
  when the role allows them. The sidebar toggle collapses the rail; a narrow viewport starts
  collapsed. At ≤720 px the expanded rail is a drawer with a scrim; it closes on outside click,
  `Esc`, or after navigation and returns focus to the toggle.
- **Breadcrumb:** `Tools · Jobs · <page>` keeps the current page named even with the rail collapsed;
  on the Jobs page itself it collapses to `Tools · Jobs`.
- **Writes status:** the topbar shows whether writes are off (read-only mode), live for the current
  user, or available through **Enable writes** / **Disable**. An administrator eligible for
  break-glass can open the elevation dialog; the countdown and ticket appear in the status while the
  window is live. See [Break-glass elevation](../security/break-glass-elevation.md).
- **Role and impersonation:** the role chip names the effective role. When a session is
  impersonating (named `x-ims-impersonator` claim or the `sling.sudo` cookie alone), the topbar
  shows an impersonation banner; with a named impersonator it names both identities, and every
  audit row keeps both.
- **Views, Preferences and Refresh:** **Views** applies built-in or shared filter presets;
  administrators with effective writes can create, edit (rename and optionally replace its stored
  filters) and delete saved views from the Views menu and from the **Admin** saved-views panel
  (deleting asks for confirmation, because it removes the view for the whole team). When
  more than six views exist the list shows an inline search over names, descriptions and creators.
  **Preferences** stores theme, Local/UTC time zone, auto-refresh cadence (Off / 5 / 10 / 30 / 60
  seconds, default 30) and screen-reader change announcements per browser. The refresh button forces
  a refresh now; the job list also shows its next refresh countdown. Preferences are stored under
  `localStorage` keys described in [Frontend](../architecture/frontend.md#console-state).
- **Search and commands:** the search icon (and `⌘K` / `Ctrl+K`) opens the command palette. It ranks
  views, navigation, Refresh now, theme switch, **Copy link to this job** and jobs; palette job
  searches are debounced, query the server for 2+ character queries across all scopes (not only the
  current list or scope), and search only loaded jobs for shorter queries.
- **Palette results and copy link:** command palette results show a hint and group (Views, Navigate,
  Commands, Appearance, Jobs). **Copy link to this job** copies the current URL, including `?job=` when
  a job is open; if clipboard access is unavailable, the link appears in a selectable shell banner
  below the topbar, with a toast pointing to it.

<figure class="ajm-shot">
  <img src="../website-assets/console/console-readonly.webp" alt="Jobs view for a read-only Viewer: the role chip reads Viewer, write actions and the Audit and Admin tabs are absent, and the header and filter bar say writes are off (read-only mode)." width="1440" height="900" loading="lazy" decoding="async" />
  <figcaption><b>Read-only viewer.</b> Role and write mode gate the controls: a Viewer sees jobs, filters and details, with no write actions and no Audit or Admin tab.</figcaption>
</figure>

<figure class="ajm-shot ajm-shot--phone">
  <img src="../website-assets/console/console-jobs-mobile.webp" alt="Jobs view at a 390 pixel phone width: the collapsed sidebar toggle, stacked filters, Status chips with counts and job cards." width="390" height="844" loading="lazy" decoding="async" />
  <figcaption><b>Phone layout.</b> At phone widths the rail starts collapsed to icons, filters wrap and job rows become cards; expanding the rail opens it as a drawer.</figcaption>
</figure>

## Enabling writes, preferences, and shared views

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-writes-preferences-poster.webp" aria-label="Enable writes and preferences demo: request time-boxed write access with a reason and ticket, show the amber writes-on status and its Disable control, switch to dark theme, UTC time zone and 10-second auto-refresh, and apply the shared Commerce failures view">
    <source src="../website-assets/console/console-writes-preferences.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Enabling writes, preferences and shared views.</b> Request time-boxed write access with a reason, ticket and window, confirm the amber status and its <b>Disable</b> control, switch theme, time zone and auto-refresh, then apply the shared <b>Commerce failures</b> view.</figcaption>
</figure>

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-saved-views-poster.webp" aria-label="Saved views demo: apply the shared Commerce failures view, open Admin Saved views, save Payments failures, rename it to Payments failures triage, then delete it with confirmation">
    <source src="../website-assets/console/console-saved-views.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Managing shared views.</b> Apply the shared <b>Commerce failures</b> view, create <b>Payments failures</b> in Admin, rename it, then delete it through the team-wide confirmation.</figcaption>
</figure>

## Jobs view

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-jobs-filters-poster.webp" aria-label="Jobs dashboard demo: start on Application jobs, switch Scope to Platform jobs for built-in OOTB jobs and back to Application jobs, multi-select Active and Succeeded status chips, clear the status filter, select the Failed status chip so the topbar shows Today's failures, search payments, reset filters, add Retries and switch to Compact density in Columns and density, and point at Export CSV">
    <source src="../website-assets/console/console-jobs-filters.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Filtering the queue.</b> Start on <b>Application jobs</b> (custom bundle topics), switch Scope to <b>Platform jobs</b> (built-in OOTB platform topics) and back, multi-select <b>Active</b> and <b>Succeeded</b> status chips, then clear the status filter and choose <b>Failed</b> (the topbar matches the built-in <b>Today's failures</b> view), search <code>payments</code> and reset; finish with <b>Retries</b>, <b>Compact</b> density and an <b>Export CSV</b> peek.</figcaption>
</figure>

- **Status chips and window counts:** the five status chips carry the window's pre-filter facet counts
  (Active, Queued, Succeeded, Failed, Stopped), with accessible names such as `Failed 3, in this window`.
  Counts stay steady when a status is selected because they describe the current window before the
  status filter; they remain visible at zero when a filter matches nothing. `All` clears the status
  filter and the count of applied state filters appears beside **Reset filters**. `Given up` and
  `Dropped` live under **Failed family** and narrow the `FAILED` bucket by raw Sling state.
- **Filters:** Scope (`Application jobs` for custom/application topics such as `com/…`, `Platform
  jobs` for built-in OOTB Sling/platform topics such as `org/apache/sling/…`, and `All jobs` for
  both), searchable multi-select Topics, Search (debounced; case-insensitive substring over id, topic, label, queue, redacted result message, and property names plus redacted property values), Window
  (`Last hour` through `All retained`), Sort (newest, oldest, recently started, recently finished,
  longest, status, topic) and the multi-select status chips. **Reset filters** restores all defaults
  (Application jobs scope, last 24 hours, no search/topics/states, status sort); filters are stored
  per browser and are not in the URL.
- **Liveness:** the heading names what is filtered and the liveness line shows the refresh
  countdown. Polling pauses while the tab is hidden and stops when auto-refresh is Off. While active
  or queued work exists, list polling shortens to at most 5 seconds; an open job detail polls a
  non-terminal job at 5–10 seconds scaled by the preference, and pinned jobs follow
  `max(20 seconds, auto-refresh)`. An **N new since you started** pill jumps to the top and
  acknowledges arrivals once.
- **Table:** columns can be shown, hidden or moved up/down under **Columns & density**, and column
  headers can be dragged to reorder them; rows switch between **Compact** and **Comfortable** density.
  Required columns stay visible (`Retries` is hidden by default, and `Sling state` appears only when
  a row's raw Sling state differs from its bucket state). The **Status** and other sortable headers
  write the same sort state as the Sort select. At narrow widths rows collapse to cards; the Sling
  state and Duration columns are omitted from cards (the job detail still shows every field).
- **Row controls:** copy the job id, open the job, and use the inline **Stop** or **Retry** icon when
  policy allows it. There is no bulk-selection mode: every write action targets one job, and the
  endpoint rejects multiple ids with `BULK_NOT_SUPPORTED`. Refused actions are not offered anywhere;
  the job detail action bar shows only the verbs that apply inline.
- **Exports:** **Export CSV** downloads the current filter set through `api/list.csv`, capped by
  `limits.maxExportRows`, and is disabled when there are no matching rows. If the matching count
  exceeds the cap, a confirmation shows the cap and available count before downloading the truncated
  file; both paths fetch the CSV through `downloadCsv`, so an error or expired session surfaces as
  an **Export failed** notification instead of a silent browser navigation; the response headers
  carry `X-Jobs-Returned` / `X-Jobs-Available` and `X-Jobs-Truncated` (`true` when the Sling scan
  window was capped or the export hit the row cap). See
  [Operations](../operations/operations.md#performance) and the [HTTP API](../reference/api.md).
- **Paging:** the footer shows the loaded range (50 jobs per page) and **Previous** / **Next** to
  page through results. A refused or expired cursor shows a banner and resets the list to page one
  rather than mixing pages.
- **Views:** the topbar **Views** menu applies the built-in presets **Needs triage** (failed jobs,
  last 7 days, newest first), **Running now** (active and queued, last 6 hours) and **Today's
  failures** (last 24 hours), plus shared team views stored in `/conf/aem-job-manager/views`. Every
  console member can apply views from the topbar or command palette; administrators with effective
  writes can create, edit (rename and optionally replace stored filters) and delete shared views
  from both the topbar **Views** menu and the **Admin** saved-views panel, with a confirmation
  before a delete removes the view for everyone. A shared view restores
  every saved filter dimension and respects each recipient's own role and topic scope. The applied
  view chip appears in the topbar on the **Jobs** view next to **Views** and **Preferences** and
  its `×` clears back to the default view. See
  [Shared views and job links](../architecture/frontend.md#shared-views-and-job-links).
- **Pins:** the pin button on a job detail adds the job to the sidebar **Pinned** section for this
  browser and instance (up to 20). Pinned jobs keep their state snapshot and poll live state while
  non-terminal and auto-refresh is on, at `max(20 seconds, auto-refresh)`; state changes use the
  same screen-reader announcements. Pins are local to the browser, not shared team state.

## Job popup and full page

Clicking a row or pressing `Enter` on a focused row opens the same job detail in a **popup over the
Jobs list**. Arriving with a `?job=<id>` URL (from an audit row, a shared link or a bookmark) opens
the **full page** directly, because a link requests the page rather than a dialog. The popup has
one primary **Open full page** action and **Close** (also `Esc` or the backdrop), returning to the
list with its scroll position and row focus restored. On the full page, **Back to jobs** or `Esc`
returns to the list the same way.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-job-share-poster.webp" aria-label="Job popup and share link demo: open the failed Payments Import job in the popup, point at Copy log and Download log in Logs, view Properties, pin the job to the sidebar, then open the command palette with Control-K and copy the direct job link">
    <source src="../website-assets/console/console-job-share.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Inspecting, pinning and sharing a job.</b> Open the failed <b>Payments Import</b> job, review log export controls and Properties, pin it to the sidebar, then open the command palette with <code>⌘K</code> / <code>Ctrl+K</code> over the popup and copy a direct job link.</figcaption>
</figure>

- **Popup behavior:** the popup is a modal over the list. `Esc` or the backdrop closes it, `Tab`
  stays inside it, the page behind does not scroll, and focus returns to the row that opened it.
  The list stays mounted underneath, so returning does not reload it. Confirmation dialogs opened
  from the popup sit above it and own `Esc` until they close.
- **Header:** status pill, raw `Sling · <state>` chip when it differs from the bucket, copyable job
  id, topic label and path, plus created instance and assigned instance. Requeue lineage links
  (**Requeued from**, **root**, **Requeued as**) open the related job. A queued job whose queue has
  an explanation (for example suspended or no handler) shows a **Not processing now** banner with
  the queue's counts, explanation, retry/max-parallel metadata and assignment.
- **Progress and metadata:** the progress bar and step count come from Sling's job context; a job
  without a step count shows its state label (an active job says **No step count reported by this
  job**), while a job with a step count shows `X of Y steps` and its percent, and ETA appears as a
  relative time when supplied (the full zoned timestamp is in its tooltip). The **Metadata** side
  panel lists State, Queue, Created/Started/Finished (zoned timestamps on hover), Duration (compact
  format matching the list), Retries and Progress; the job id is in the header copy control.
  **Result** shows the job's result message. **Related** links return to the jobs list filtered to
  recent jobs on the topic, or to successful jobs on the topic (newest first), within the retained
  window.
- **Tabs:** **Phases** renders the parsed phase cards and their statuses; **Logs** shows the raw
  progress log with **Copy log** and **Download log** (a `.txt` file named from the short job id);
  **Properties** lists sorted readable properties. Empty states name what is missing. Use the
  arrow/Home/End keys while a tab has focus. Phase card derivation is specified in
  [Phase log format](../architecture/phase-log-format.md).
- **Missing job:** a job that fell out of retention or was removed shows a clear empty state with
  **Retry** and, on the full page, **Back to jobs** rather than a blank panel.

## Job actions

The action bar is built from the server's per-job capability matrix and renders every applicable
action inline: a **FAILED** job leads with **Retry**, a live job leads with **Stop**, other eligible
verbs follow, **Trigger new job with same params** opens the Trigger form (which enforces write and
  role gates), and **Remove** stays last. The job's status pill, raw-state chip and copy-id control sit on the left of that same
line, opposite the write operations on the right, in both the popup and full page. Refused verbs are
not rendered. A job with no available actions names the shared cause directly (for example **Protected topic —
actions unavailable**, **Read-only mode — actions unavailable**, **Outside your topic scope —
actions unavailable**, or **Role too low — actions unavailable**) with a hover tooltip explaining
what to change; when reasons differ it shows **No actions available for this job** with a per-action
summary tooltip. It never renders a dead button.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-stop-requeue-poster.webp" aria-label="Stop and requeue demo: stop an active Payments Import job from its row with a reason and see Job stopped, then open a failed Payments Import job and requeue it with a reason in the confirmation dialog and see Job requeued">
    <source src="../website-assets/console/console-stop-requeue.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Stopping and requeuing safely.</b> Stop an active job from its row with a reason and see the <b>Job stopped</b> outcome, then open a failed job and requeue it through the reason dialog to see <b>Job requeued</b>.</figcaption>
</figure>

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-retry-remove-poster.webp" aria-label="Retry and remove demo: retry a failed job from its row with a reason and see Job retried, then open a succeeded job and remove its history entry with confirmation to see Job removed and the row disappear from the list">
    <source src="../website-assets/console/console-retry-remove.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Retrying and removing.</b> Retry a failed job from its row with a reason, then open a succeeded job and remove its history entry with confirmation; the detail closes back to the list and the row is gone.</figcaption>
</figure>

| Action | What it does | Notes |
| --- | --- | --- |
| **Stop** | Asks Sling's Job Manager to stop an active or queued job, then observes the job for a short window. | Outcomes include `STOPPED`, `STOP_REQUESTED` when it is still pending, and `CANCELLED_OTHER` when the job finished another way. A pending stop is `202` and the list keeps polling. |
| **Retry** | Asks Sling's Job Manager to queue the existing job for another attempt. | Requires an eligible state and retry budget; `RETRIES_EXHAUSTED` explains a spent budget. |
| **Requeue** | Creates a **new** job on the same topic with the source job's payload properties and lineage. | The clone carries `ajm:requeuedFrom`, `ajm:requeuedBy`, `ajm:requeuedAt` and `ajm:rootJobId`; platform bookkeeping (`event.job.*`, `slingevent:`, `sling:`, `jcr:`, `rep:`) is not copied. A second requeue returns the existing clone (`ALREADY_REQUEUED`); if the bounded lineage scan hits its per-type cap without finding one, requeue fails closed (`ERROR`) and creates no duplicate clone. Requeueing a `SUCCEEDED` job needs `allowRerun=true`, otherwise it is refused `RERUN_NOT_ALLOWED`; a suspended queue or non-terminal job is refused. |
| **Remove** | Removes the job history entry. | This does **not** undo side effects. Removing the currently open job closes its detail and refetches the list without the row. |

**Confirmation and proof.** Choosing an action opens a confirmation dialog. The console sends a
server dry-run plan before you submit: the dialog shows how many jobs will be affected, lists
blocked rows with the refusal clause, and requires a reason when `requireReason` is enabled (minimum
length from `minReasonLength`, 3 by default, 500 characters maximum in the dialog). The reason field
has one field-level hint (no repeated requirement copy), the plan summary uses the action's own
icon, and destructive submit buttons keep danger styling while blocked. Plan-loading status and
server refusals are announced to assistive technology. A fresh `requestId` is minted when the
dialog opens, so a repeated click or retry returns the stored result and reports **Replayed**
rather than running the action twice. Applied outcomes use plain-language toast titles (for
example **Job stopped**, **Retry skipped**); errors stay until dismissed while routine toasts
pause on hover/focus and auto-dismiss. Every applied action writes write-ahead `INTENT` and outcome
audit records, and an **Audit incomplete** warning appears if the action succeeded without its
audit row. Write gates, role rules, dry-run/idempotency fields and outcome codes are defined in
[Access control](../security/access-control.md), [Audit trail](../security/audit-trail.md) and
[HTTP API](../reference/api.md#post-apiaction).

## Trigger a job and retrigger with the same parameters

The **Trigger job** page creates one job immediately on a catalog topic. It is a standalone page
pinned under **Jobs** in the sidebar; there is no schedule editor and nothing in the console
schedules future work.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-trigger-job-poster.webp" aria-label="Trigger a job demo: select the Payments Import topic, add a batchSize parameter, change its Type from Text to Number and enter value 250, enter a trigger reason, submit the form, and open the newly created job detail with its Job triggered toast">
    <source src="../website-assets/console/console-trigger-job.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Triggering a job.</b> Pick the <b>Payments Import</b> topic, add a typed parameter (<code>batchSize</code>, Type <b>Number</b>, value <code>250</code>), enter a reason and submit; the new job opens in the detail view.</figcaption>
</figure>

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-retrigger-job-poster.webp" aria-label="Retrigger from an existing job demo: open a failed job and use Trigger new job with same params from the detail action bar, edit the prefilled runId value, enter a reason, trigger the new job and land on its detail page">
    <source src="../website-assets/console/console-retrigger-job.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Retriggering from an existing job.</b> The detail action bar shows <b>Remove</b> inline and offers <b>Trigger new job with same params</b>; that opens the Trigger job page with the source job's topic and parameters prefilled. Edit the prefilled <code>runId</code>, enter a reason and submit to create a new job from the template.</figcaption>
</figure>

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-trigger-templates-poster.webp" aria-label="Trigger templates demo: load a saved job template by job id, inspect the redacted apiToken value, replace it with a new token, change the topic to Catalog Sync and choose Keep mine when asked whether to load the last successful job's parameters">
    <source src="../website-assets/console/console-trigger-templates.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Templates, redaction and edit safety.</b> Load a template by job id, replace the hidden <code>apiToken</code> placeholder, then change topic and choose <b>Keep mine</b> when the form offers to replace your edits with the last successful job's parameters.</figcaption>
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
  **Replace mine** or **Keep mine** instead of discarding your work. The detail page's action bar
  has **Trigger new job with same params**, which opens this page with the current job already
  loaded as the template.
- **Parameters:** edit text, number or true/false typed rows, add new rows, rename keys or remove
  template rows. A newly added blank row does not emit a validation alert until you edit or leave
  its fields, while submit stays disabled until required values are present. Redacted and
  size-truncated template values are display-only placeholders; their real server-side values stay
  in the template unless you replace or remove them, so secrets never need to be shown. Template
  keys omitted entirely from the display by the size cap are carried over unchanged and cannot be
  edited or removed from this page.
  Platform-owned keys (`event.job.*`, `slingevent:`, `sling:`, `jcr:`, `rep:`, `ajm:requeued*`,
  `ajm:rootJobId`) cannot be set. Only edited/added rows travel as overrides; untouched template
  rows keep their raw server values and removed rows are sent in `removeKeys`.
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

## Richer job details with PhaseLog

To drive the **Phases** cards, progress bar and **Result** in this view, implement Sling's
`JobExecutor`: `initProgress`/`incrementProgressCount` drive the progress bar and step count,
`PhaseLog.line` populates the phase cards and log, and `context.result().message(...)` fills the
Result block. The producer-to-card flow is diagrammed in
[Phase log format](../architecture/phase-log-format.md), with the grammar and a worked example in
[Library consumers](../reference/library-consumers.md#worked-example-a-jobexecutor-with-phase-lines).

## Parked failures and redrive

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-parked-redrive-poster.webp" aria-label="Parked failures and redrive demo: open the Parked view with three stored failure records, choose Redrive on Payments Import, enter a required reason in the confirmation dialog, and see the record marked redriven with a success toast">
    <source src="../website-assets/console/console-parked-redrive.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Parked failures and redrive.</b> Open <b>Parked</b> to see failures kept after their history entries are gone, choose <b>Redrive</b>, record a required reason, and watch the record become <b>redriven</b> with a success toast.</figcaption>
</figure>

**Parked** lists terminal failures (`ERROR`, `GIVEN_UP`, `DROPPED`; not a manual `STOPPED` job) that
the package snapshotted from Sling's cancelled-job persistence before the job history entry was
removed. It is administrator-only (the sidebar feature flag and the quarantine API are both
administrator-only); the list shows up to 200 records with topic, short job id, fingerprint, captured
time and a result snippet, with **Refresh**.

- **Redrive:** when the caller can requeue and writes are enabled, a record without a prior redrive
  shows **Redrive**. Confirming sends `POST …/api/quarantine` with the record `id`, `reason`, and a
  per-dialog `requestId` (so a double-click or retry recovers the job already created rather than
  creating a duplicate); the action is audited `REDRIVE` with `INTENT` then `REDRIVEN` on success
  (`ERROR` if creation fails), creates a new job from the stored properties with `ajm:requeuedFrom`
  lineage (and `ajm:redriveRequestId` / `ajm:redriveQuarantineId`), and marks the record as
  redriven.
- **Refusals:** a record with redacted or omitted properties (`propertiesOmitted` or a property
  containing `[REDACTED]`) answers `outcome: "REFUSED"`, is audited only as `REFUSED` without an
  `INTENT` row, and never creates a job; the console shows the refusal message. Redrive requires an
  operator role, effective writes and a topic in the caller's scope, plus a reason when
  `requireReason` is enabled; an out-of-the-box topic still follows `allowOotbOperations`.
- **Capture limits and retention:** snapshots cap the result message, properties, stack and log tail
  and are bounded by `quarantineRetentionDays` (default 14) and `quarantineMaxMegabytes` (default
  64). Lists and record reads are administrator-only and are not audited;
  detailed payload limits, redaction/redact actions and API shapes are in
  [HTTP API](../reference/api.md#get-apiquarantine-and-post-apiquarantine) and
  [Access control](../security/access-control.md#triage-and-trigger-endpoints).

<figure class="ajm-shot">
  <img src="../website-assets/console/console-parked.webp" alt="Parked failures view listing three stored failure records with topic label, short job id, fingerprint, captured timestamp, result summary and Redrive controls." width="1440" height="900" loading="lazy" decoding="async" />
  <figcaption><b>Parked failures.</b> Failures are listed with their topic, short job id, fingerprint, capture time, result summary and a <b>Redrive</b> action.</figcaption>
</figure>

## Audit, About and Admin pages

Use the **System** section in the left rail to switch between **Audit**, **About** and **Admin**; the active page is highlighted and the rail stays visible on each page.

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-audit-about-admin-poster.webp" aria-label="Audit, About and Admin demo: open the Audit trail table, point at Export CSV and a job link, then the About page with access, readiness, console health and queue cards, then the Admin page with instance, access, notifications and saved views cards">
    <source src="../website-assets/console/console-audit-about-admin.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Audit, About and Admin.</b> Walk the audit trail and its <b>Export CSV</b> and job-link controls, then the About access, readiness, console health and queue cards, then the Admin instance, access, notifications and saved-views cards.</figcaption>
</figure>

- **Audit** (administrator / `canViewAudit`): the append-only trail of writes, refusals, elevation,
  read rows when read auditing is enabled, exports, redrives and the nightly retention purge, with
  columns Time, Action, User, Job, Outcome, Message, Duration and Request. Filters and rows use
  plain-language labels for actions and outcomes (for example **List jobs**, **Stop requested**,
  **Cancelled (other)**, **Vanished**, **Expired**, **Elevation**) with matching outcome tone
  colors; the Action and Outcome selects also cover the newer emitted codes (redaction, redrive,
  trigger, saved views, attestation, relay, retention, and refusal/partial outcomes). Filter by the
  segmented quick-range presets **Today**, **Last 24 hours**, **Last 7 days**,
  **My actions**, or exact From/To dates, Action, Outcome, User, Job id and Request id; choose
  limit 100/500/2000. **Refresh** and **Export CSV** (same filters, capped by `maxExportRows`) sit in
  the heading. There is no manual purge control: retention is enforced only by the nightly scheduled
  task against `auditRetentionDays`. Job ids open the job detail; request ids copy to the clipboard;
  the table is a keyboard-focusable scroll region, and the footer count/truncation status is
  announced. Date inputs filter UTC calendar days to match the audit day buckets while timestamps use
  the display time zone, with a hint in the filter card. See [Audit trail](../security/audit-trail.md).
- **About:** a read-only **Your access** summary, the readiness doctor (same checks as
  `/api/health.model.json`, with a fix line on failures), console health rows, the queue board with
  SLO state, depth, p95/oldest wait, completion rate, drain ETA and stalled detail (a stale or failed
  sample is marked stale with its age, notes and any truncation instead of reading as NO_DATA),
  a queue CSV link, the administrator-only **Diagnostics** report (results and errors announced;
  once loaded it can be copied or downloaded as the full redacted JSON), and the
  **Query limits**, **Edge protection** and **API surface** panels. The access summary names the
  configured `viewerGroups` / `operatorGroups` / `adminGroups` keys and states that the package
  creates no groups (the built-in `admin` user is always an administrator). See
  [Operations](../operations/operations.md).
- **Admin** (administrator / `canViewAudit`): instance facts (instance id, version, profile, tier,
  run modes, environment), **Your access** (identity, role, writes, per-action capabilities with
  screen-reader labels, topic scope, audit, elevation statement and an **Export access attestation
  CSV** button), the **Notifications** status
  card (configured channels, failure/operation toggles, success digest, last outcome and last error
  message with its timestamp, and
  per-instance counters, with no recipients or webhook URLs), **Saved views** management panel (the
  same create, edit and delete controls are available to administrators with effective writes from
  the topbar **Views** menu), a readiness summary pointing to
  About for full check rows, AEM tool links and limits (page cap, export cap, minimum reason length,
  audit retention). See [Notifications](../operations/notifications.md) and
  [Configuration](./configuration.md).

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-audit-filters-poster.webp" aria-label="Audit filters demo: open the Audit trail, use the Today preset, filter by Action Stop, Outcome Retried, exact job id and My actions, then point at Export CSV">
    <source src="../website-assets/console/console-audit-filters.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Filtering and exporting the audit trail.</b> Use quick ranges, Action and Outcome selects, the exact Job id field and <b>My actions</b>, then point at <b>Export CSV</b> with the same filters.</figcaption>
</figure>

<figure class="ajm-demo">
  <video class="ajm-demo__video" width="1280" height="720" controls muted loop playsinline preload="metadata" poster="../website-assets/console/console-about-diagnostics-poster.webp" aria-label="About diagnostics demo: open About, show readiness, console health and queue wait SLO, run the redacted diagnostics report and copy its JSON">
    <source src="../website-assets/console/console-about-diagnostics.mp4" type="video/mp4" />
  </video>
  <figcaption><b>Readiness, queues and diagnostics.</b> Walk readiness, console health and the queue wait SLO, then run the administrator-only redacted diagnostics report and copy its JSON.</figcaption>
</figure>

<div class="ajm-shot-grid">
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-audit.webp" alt="Audit trail view with quick ranges, From and To dates, Action, Outcome, User, Job id, Request id and Limit filters above the audit records table." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Audit trail.</b> Filters, quick ranges and the UTC date hint sit above the record table.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-about.webp" alt="About this console view with Your access, Readiness, Console health and Queues and the wait SLO panels, and the start of Diagnostics and Query limits." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>About.</b> Access, readiness, console health and queue SLO at a glance.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-admin.webp" alt="Admin view with Instance, Your access and Notifications panels above the start of Saved views." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Admin.</b> Instance and access facts, notifications and saved views.</figcaption>
  </figure>
  <figure class="ajm-shot">
    <img src="../website-assets/console/console-saved-views.webp" alt="Admin Saved views panel listing built-in views and a shared Commerce failures view with edit and delete controls, plus a Save view button." width="1440" height="900" loading="lazy" decoding="async" />
    <figcaption><b>Saved views in Admin.</b> Built-in and shared views, with edit and delete controls on the shared view.</figcaption>
  </figure>
</div>

## Reset local console state

The console stores browser preferences under console-wide `aem.jobmanager.*` keys (filters, last tab
and view, theme override, time zone, refresh cadence) and instance-scoped `ajm.<instanceId>.*` keys
(columns, density, screen-reader announcements and pins). To reset this browser's console state, clear
those keys from `localStorage` and reload; saved team views live on the instance under
`/conf/aem-job-manager/views`, not in the browser. See
[Frontend — Console state](../architecture/frontend.md#console-state).
