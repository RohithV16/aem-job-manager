# Console media

Illustrative screenshots and walkthroughs for the console guide, operations/security docs and the
landing page. Console frames use the deterministic `?mock=1` fixtures from
`ui.frontend/src/api/mock.ts`; `console-aem-tools.webp` and `console-aem-navigation.mp4` are
captured from a local AEM SDK Tools → General screen with the Job Manager tile highlighted. No
customer data appears in the pack.

## Conventions

- **Screenshots** are 1440×900 WebP captures (`console-jobs.webp`, `console-job-popup.webp`,
  `console-trigger.webp`, `console-palette.webp`, `console-audit.webp`, `console-about.webp`,
  `console-about-diagnostics.webp`, `console-admin.webp`, `console-saved-views.webp`,
  `console-parked.webp`, `console-readonly.webp`, `console-elevation.webp`), except
  `console-aem-tools.webp` (`1920×1320` AEM Tools navigation capture with the Job Manager tile
  highlighted) and the phone layout: `console-jobs-mobile.webp` is a 780×1688 2× capture displayed
  at 390×844. The README hero is `../brand/JOB-Manager-DashBoard.png`.
- **Videos** are 1280×720, 24 fps H.264 MP4s with no audio track. The app fills the frame
  (full-bleed, no window chrome or wallpaper). Callouts use white bold Inter text on the `#b92d16`
  plate with a pop entrance; they sit bottom-centre on the console chapters so they clear the
  topbar, and top-centre on the AEM Tools navigation clip so they clear the highlighted tile.
  Clicks show the soft terracotta ring; the view eases into a subtle zoom; the pointer is scaled to
  about 60% of the OpenScreen default. Poster WebPs are 1280×720 frames from the matching video.
- **Chaptered tour:** `console-tour.mp4` opens with the `tour-intro` and `00` prelude cards, then
  plays `console-aem-navigation.mp4` as the AEM Tools navigation prelude, the original hard-cut
  chapter cards `01`–`08`, and a refreshed outro whose breadcrumb reads `Tools > General > Job
  Manager`. The navigation prelude is captured on a local AEM SDK author instance (`Portfolio
  Demo Job`); the chapters use the mock fixtures (`Payments Import`, `Catalog Sync`, `Vendor
  Ingest`). The eight chapter recordings are `console-jobs-filters.mp4`,
  `console-job-share.mp4`, `console-writes-preferences.mp4`, `console-trigger-job.mp4`,
  `console-retrigger-job.mp4`, `console-stop-requeue.mp4`, `console-parked-redrive.mp4`,
  `console-audit-about-admin.mp4`.

## Inventory

| Media | Used by | Shows |
| --- | --- | --- |
| `console-tour.mp4` + poster | `docs/getting-started/console.md`, landing page | AEM Tools navigation prelude followed by chaptered tour across Jobs/filtering, job inspection and sharing, writes/preferences/shared views, trigger, retrigger, stop/requeue, Parked redrive and Audit/About/Admin |
| `console-aem-navigation.mp4` + poster | Console guide, chaptered tour | Open AEM Tools → General, scroll to the highlighted Job Manager tile, select it and land in the console |
| `console-jobs.webp` | Console guide tour grid, landing page | Jobs table, status chips with window counts, filters, export and columns controls |
| `console-job-popup.webp` | Console guide, phase-log docs, landing page | Failed job popup with actions, phase cards, progress and metadata |
| `console-trigger.webp` | Console guide, landing page | Trigger job form with a catalog topic, a typed parameter and a reason |
| `console-palette.webp` | Console guide | Command palette with `Payments` matches |
| `console-jobs-filters.mp4` + poster | Console guide | Scope states, status chip multi-select, Failed chip / Today's failures view, search/reset, columns/density and Export CSV |
| `console-writes-preferences.mp4` + poster | Console guide, break-glass elevation | Time-boxed write elevation, dark theme, UTC, 10 s refresh and a shared view |
| `console-saved-views.mp4` + poster | Console guide | Apply, create, edit and delete shared views from Admin with confirmation |
| `console-job-share.mp4` + poster | Console guide | Popup tabs, log export/properties, pinning, command palette over the popup and copy job link |
| `console-stop-requeue.mp4` + poster | Console guide | Stop an active job and requeue a failed job through reasoned confirmations |
| `console-retry-remove.mp4` + poster | Console guide | Retry a failed job from its row and remove a succeeded job's history with confirmation |
| `console-trigger-job.mp4` + poster | Console guide | Add a typed parameter, enter a reason and trigger a new job |
| `console-retrigger-job.mp4` + poster | Console guide | Handoff from a failed job to a prefilled template, edit and trigger |
| `console-trigger-templates.mp4` + poster | Console guide | Load a template by job id, replace a redacted value and keep edits when switching topic |
| `console-parked-redrive.mp4` + poster | Console guide | Parked failure list and reasoned redrive |
| `console-parked.webp` | Console guide | Parked failures table |
| `console-audit-about-admin.mp4` + poster | Console guide | Audit/About/Admin orientation |
| `console-audit.webp` | Console guide | Audit trail filters and records |
| `console-audit-filters.mp4` + poster | Console guide | Quick ranges, action/outcome/job/My actions filters and Export CSV |
| `console-about.webp` | Console guide | About access, readiness, health and queues |
| `console-about-diagnostics.mp4` + poster | Console guide, install guide | Readiness/health/queues, run diagnostics and copy JSON |
| `console-about-diagnostics.webp` | Operations guide, landing page | Expanded redacted diagnostics report with query limits, edge protection and API surface |
| `console-admin.webp` | Console guide | Admin instance, access and notifications with Saved views beginning below |
| `console-saved-views.webp` | Console guide | Admin saved views management panel |
| `console-readonly.webp` | Console guide, access-control guide | Viewer read-only state with no write actions or Audit/Admin tabs |
| `console-elevation.webp` | Break-glass elevation guide | Enable writes dialog with reason, ticket and window fields |
| `console-jobs-mobile.webp` | Console guide | Phone-width Jobs layout with collapsed navigation and card rows |
| `console-aem-tools.webp` | Install guide, landing page | AEM global navigation Tools → General grid with the Job Manager tile highlighted |

## Updating

Recapture console screenshots from the mock console (`cd ui.frontend && npm run dev`, then open
`http://localhost:5173/?mock=1`) and regenerate videos from the same fixtures. Capture the AEM
Tools still/navigation clip from a local AEM SDK with the Job Manager tile highlighted. Keep the
16:9 full-bleed frame, 24 fps output, callout plate/type, pop/ring/zoom treatment and the hard-cut
chapter cards in the tour. Update captions and alt text whenever a flow changes, and run
`npm run build` in `site/` to validate links and generated pages.
