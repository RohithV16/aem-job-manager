# Phase 4 — Motion

**Goal:** the interface answers "what changed", "where did I come from" and "is it working" in under 250 ms, at zero bundle cost, and goes calm on request.
**Depends on:** Phase 3 (routes and the detail view must be stable first), Phase 1 (the progress and row-flash cues need trustworthy counters).
**Exit criteria:** the six retained features DONE; `prefers-reduced-motion` honoured everywhere; no motion library in `package.json`; bundle delta recorded. F4.5 and F4.8 were dropped from the plan before release.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F4.1 | Motion grammar + preference | #42 | S | DONE |
| F4.2 | Changed-since-poll row flash | #44 | S | DONE |
| F4.3 | Progress bar interpolation | #45 | M | DONE |
| F4.4 | Overlay enter/exit | #46 | M | DONE |
| F4.5 | KPI value deltas | #47 | S | DROPPED (not implemented; plan row removed) |
| F4.6 | Bulk bar reveal (+ no row exit) | #48 | S | DONE |
| F4.7 | Log tail without scroll hijack | #49 | M | DONE |
| F4.8 | Row → detail shared-element handoff | #43 | M | DROPPED (not implemented; plan row removed) |

---

## F4.1 — Motion grammar
**Steps:** `--ajm-t-fast/base/slow`, `--ajm-ease` (and exit easing) on `.ajm-shell`; replace the blanket `.01ms` reduced-motion override with `@media (prefers-reduced-motion: no-preference)` gating; `motion: full|subtle|off` preference (localStorage + URL); under reduced motion spinners/skeletons degrade to a 1.6s opacity pulse rather than disappearing.
**Acceptance:** `motion=off` renders a completely static UI except loading text; every animated rule is inside the no-preference gate; both themes use the same tokens.
**Verify:** DevTools "Emulate prefers-reduced-motion" + `?motion=off`, screenshots of both.

## F4.2 — Row flash
**Steps:** diff `jobId+state` between polls; one-shot overlay animation (900 ms) tinted by the new state; overlay `aria-hidden`, `pointer-events:none`; cancel on unmount.
**Acceptance:** only changed rows flash; the row element's `transform` is untouched; nothing flashes on first paint.

## F4.3 — Progress interpolation
**Steps:** `scaleX` fill; read current matrix → cancel → animate 420 ms to the new value → `commitStyles()`+`cancel()`; negative delta snaps with a 200 ms warning pulse; queued/no-step jobs get a gradient sweep.
**Acceptance:** forward moves interpolate, regressions never animate backwards; the numeric label always shows the true value; no layout thrash (verify with Performance panel).

## F4.4 — Overlay enter/exit
**Steps:** `@starting-style` + `transition-behavior: allow-discrete` on `.ajm-modal`/popovers/toasts; hold the node one frame on close so exit is visible; never transform an ancestor of the fixed backdrop.
**Acceptance:** dialog and toasts animate both ways; Escape still closes instantly enough to feel responsive (<200 ms); no z-index change vs Coral.

## F4.5 — KPI deltas (dropped)
**Status:** not implemented and removed from the plan. The KPI strip has no delta chip or roll; the changed-since-poll row flash is the one change cue. The `F4.5` label in the motion budget now refers to progress truthfulness.

## F4.6 — Bulk bar reveal
**Steps:** `grid-template-rows: 0fr → 1fr` (160 ms), `inert` when empty; status-pill pulse for in-flight rows; no row exit animation.
**Acceptance:** no layout jump; keyboard users cannot tab into a collapsed bar; rows leave on the next poll.

## F4.7 — Log tail
**Steps:** pinned detection (<24 px), conditional autoscroll, per-line one-shot highlight, "N new lines" pill when unpinned, `overflow-anchor: none`.
**Acceptance:** scrolling up to read a stack trace is never yanked; the pill jumps to the bottom on click; copy/paste of multiple lines still works.

## F4.8 — Shared-element handoff (dropped)
**Status:** not implemented and removed from the plan. The row→detail navigation is a plain route change; there is no `view-transition-name` handoff and no `::view-transition-group(job-hero)` rule.
