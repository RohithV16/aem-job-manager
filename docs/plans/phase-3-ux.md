# Phase 3 — UX, navigation and accessibility

**Goal:** a support engineer with a keyboard, a 13" laptop and a shared link can work at full speed, and what they see is what they act on.
**Depends on:** Phase 1 (policy reasons for honest counts), Phase 2 (cursor + clustering).
**Exit criteria:** all eight features DONE; axe clean on the main surfaces; live keyboard walkthrough recorded.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F3.1 | Deep-linkable routes | #33 | M | DONE (route unit test deferred to F8.2) |
| F3.2 | Triage-first IA + saved views | #34 | M | DONE |
| F3.3 | Cursor pagination in the UI | #35 | M | DONE |
| F3.4 | Table keyboard model | #36 | M | DONE |
| F3.5 | Honest selection | #37 | M | DONE |
| F3.6 | Command palette | #38 | M | DONE |
| F3.7 | Live regions + focus repair | #39 | S | DONE |
| F3.8 | Reflow, density, column control | #40 | M | DONE (reflow + column chooser done; density + card collapse closed) |

---

## F3.1 — Deep-linkable routes
**Scope:** new `lib/route.ts`, `App.tsx`, `components/JobsPage.tsx`, `JobDetailPage.tsx`, `lib/urlState.ts`, `docs/operations.md`.
**Steps:** route model `{tab, filters, jobId, view, motion}` in the query string; `pushState` for scope/range/job/view, `replaceState` for debounced typing; `popstate` → state; on detail entry focus the back button and set `document.title`; restore `virtualizer.scrollToIndex` on return; restore the previous title on unmount.
**Acceptance:** pasting a detail URL opens that job; Back returns to the exact filter+scroll state; reload keeps the job; unknown job id renders a recoverable "no longer available" state, not a blank page.
**Verify:** manual browser (open link in a new tab, hit Back twice), plus a Vitest for the route parser/serialiser round-trip.

## F3.2 — Triage IA and saved views
**Scope:** new `lib/views.ts`, `components/TriageLane.tsx`, `components/Header.tsx`, `components/Filters.tsx`, `api` (needs `stuckSince` — coordinate with F1.4 warnings).
**Steps:** three built-in views (Needs triage / Running now / Today's failures) implemented as `Filters` presets with server-side predicates; triage lane above the table with counts and one-click filter; saved views in localStorage keyed by `instanceId`, nameable, shareable through the URL.
**Acceptance:** the default view answers "what is broken now" without a manual filter; a saved view survives reload and is encoded in the URL; switching views resets pagination.
**Note:** if `stuckSince` is not exposed server-side, "stuck" is limited to `ACTIVE` with `progressPercent` unchanged across two polls — label it "no progress observed", not "stuck".

## F3.3 — Cursor pagination in the UI
**Scope:** `hooks.ts` (`useInfiniteQuery`), `components/JobTable.tsx`, `JobsPage.tsx`.
**Steps:** flatten pages, `getNextPageParam` from `nextCursor`, `IntersectionObserver` sentinel + explicit "Load 500 more", poll page 0 only, "N new since you started" pill with jump-to-top, `aria-rowcount` = `available`.
**Acceptance:** loading 3 pages does not re-walk pages on each poll; the sentinel is keyboard-reachable via the button; `cursorExpired` shows a "filters changed, list reset" notice.

## F3.4 — Table keyboard model
**Scope:** `components/JobTable.tsx`, `styles.css` (focus ring), `docs/operations.md` (shortcuts).
**Steps:** roving tabindex (one focusable row), Arrow/Home/End/PageUp/PageDown, Enter opens, Space toggles selection, `aria-rowindex`/`aria-colindex`/`aria-selected`, `columnheader` buttons with `aria-sort`, skip link to the table, `/` focuses search.
**Acceptance:** 500-row table has exactly one tab stop in the body; arrow navigation keeps the focused row rendered; NVDA/VoiceOver announce row position (`3 of 42`).
**Constraint:** scope global handlers to `.ajm-shell` and bail when a Coral dialog is open.

## F3.5 — Honest selection
**Scope:** `JobsPage.tsx`, `components/JobTable.tsx` (header checkbox), `components/BulkBar.tsx` (extract), `api/client.ts`.
**Steps:** `selectionMode: explicit | allMatching`; per-item eligibility from `allowedActions` (F1.2); "N selected · M will be skipped" with reasons; orphaned ids retained in a "no longer visible" set; announce changes in a `role="status"` region; chunked submit above 100 ids with aggregated outcomes.
**Acceptance:** the count in the bar equals the number of jobs the endpoint will touch; a skipped item is named with its reason; selection survives a poll that drops unrelated rows.

## F3.6 — Command palette
**Scope:** new `components/CommandPalette.tsx`, `App.tsx`, `styles.css`.
**Steps:** ⌘K/Ctrl-K, combobox+listbox pattern with `aria-activedescendant`, ranked matches over loaded jobs + static commands (views, tabs, refresh, theme, motion, copy link), portalled inside `.ajm-shell`.
**Acceptance:** keyboard-only use from open → filter → open job; Escape closes and returns focus; no dynamic import and no `eval`-based matcher (CSP).
**Verify:** manual + Vitest for the ranker.

## F3.7 — Live-region layer and focus repair
**Scope:** `App.tsx` (single mounted status region), `components/Toast.tsx`, `ProgressBar.tsx`, `JobDetailPage.tsx`.
**Steps:** `role="progressbar"` with `aria-valuenow`/`aria-valuetext` (omitted when indeterminate), assertive errors vs polite rest, one throttled (≥30s) change announcer fed by a diff of the job map, opt-out preference, focus restored to the originating row after Back.
**Acceptance:** a state change is announced once; toasts do not double-announce; Back returns focus to the row, not `<body>`.

## F3.8 — Reflow, density, column control
**Scope:** `styles.css`, `components/JobTable.tsx`, `hooks.ts` (measure on resize).
**Steps:** row grid driven by a CSS custom property + `@container` query collapsing to two-line cards under ~900px; `rem` type scale; column chooser (fieldset of checkboxes) persisted per `instanceId`; `virtualizer.measure()` on resize; `@media (forced-colors: active)` borders.
**Acceptance:** no horizontal scroll at 720 px; 200% browser zoom keeps all columns reachable; hidden columns do not leave gaps; density setting changes row height and the virtualizer re-measures.

---

## Phase 3 report format
Files, screenshots (before/after), keyboard/a11y evidence, axe output, and any plan deviation.
