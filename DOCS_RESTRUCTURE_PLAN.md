# Documentation restructure plan

Status: proposed — not yet implemented
Date: 2026-12-20
Scope: inline comments and Javadocs across code modules (Phase 0),
homepage (`site/`), all guides in `docs/`, generated sidebar, and
`PRODUCT.md` where it drives the site. Phase 0 touches comments/Javadocs only
(no behavioral code changes); Phases 1–8 touch docs/site only.

> This file lives at the repo root on purpose: `site/scripts/sync-docs.mjs`
> publishes everything under `docs/`, and this plan must not become a public
> guide. Delete or move it before the first implementation PR if it is not
> wanted in git history.

## Verdict on the original audit

The audit ("the docs site reads like an internal architecture spec for the
documentation site itself") is **mostly right and worth acting on, in phases —
not as one big-bang rewrite**. Verified against the current tree:

| Audit claim | Verified? | Evidence |
| --- | --- | --- |
| Homepage is 7 dense editorial sections | Yes | Entry 001–007 in `site/src/pages/index.astro` (lines 143, 226, 287, 316, 356, 384, 457); 544 lines total |
| Entry 006 is meta-docs about the docs build | Yes | Lines 382–399: "40 public pages. Two sidebars. One source of truth.", `llms.txt`, split `api.md` |
| API over-prominent for an Author-only console | Yes | Hero stat "16 API resources" (line 62), top-nav `API` (line 119), "Browse the API" (line 403), 22 generated API pages in 5 groups |
| Post-install checks lead with curl-able endpoints | Partly | `operations.md:18` does lead with `.model.json` URLs, but `install.md:53–56` already leads with the About readiness doctor. Fix = reorder `operations.md`, keep endpoints as fallback |
| All videos crammed into `console.md` | Yes | `console.md` is 419 lines with 9 `<video>` clips; `install.md` and `notifications.md` have no screenshots at all |
| No "why / when NOT to use" | Yes | No overview page states Author-only non-goals; `docs/README.md` is a file index, not a product overview |
| `notifications.md` is an implementation walkthrough | Yes | Diagram + `ChatOpsRelayImpl` + Mermaid (lines 21–52) before any setup (line 63); jargon headings throughout |

Corrections to the audit, based on the code:

1. **Do not collapse the 22 API pages into one.** They are generated per
   resource from `docs/reference/api.md` by `sync-docs.mjs`; one giant page
   would be worse to navigate and search. Demote the API (remove from hero,
   nav, and landing groups); keep the collapsed subtree, relabelled.
2. **Do not delete `llms.txt` / "AI-ready" entirely.** It is a genuine
   differentiator for agent-assisted AEM work. Move it off the homepage
   headline into the footer or Contributing — demote, don't cut.
3. **Do not rewrite the homepage from scratch.** The hero headline, lede, and
   real screenshots in Entry 004 are good. Promote the real console
   screenshot into the hero, delete duplication, keep the brand voice minus
   the Entry-chip density.
4. **`notifications.md` already contains its best content** — the 3-class
   table (lines 31–35), the example failure message (lines 158–175), and the
   symptom table (lines 236–242). The rewrite promotes and renames these; it
   is a reorder, not a rewrite from blank.
5. **Splitting `console.md` is the riskiest item.** It breaks URLs, deep
   links, `llms-full.txt`, and the landing-group frontmatter. Defer it to a
   final, separately-judged phase (Phase 8); redistribute clips first, split later only
   if the page still hurts.

### A correctness bug the audit missed (Phase 1, after Phase 0)

The dispatcher fragment order is stated inconsistently, and the wrong version
is the majority:

| Location | Says | Correct? |
| --- | --- | --- |
| `docs/getting-started/install.md:60` | **after** `default_filters.any` (last-match-wins) | ✅ |
| `docs/operations/operations.md:390` | **after** | ✅ |
| `docs/dispatcher/README.md:36` + `ajm_filters.any:12` | **after** (authoritative fragment) | ✅ |
| `site/src/pages/index.astro:54` | before | ❌ |
| `docs/README.md:70` | before | ❌ |
| `README.md:66–67` (install step 4) | before | ❌ |
| `PRODUCT.md:43` | before | ❌ |
| `SECURITY.md:92` | before | ❌ |

> **Stale synced copies:** `site/src/content/docs/` currently holds stale output from an earlier sync where `getting-started/install.md:56`, `operations/operations.md:381`, and `operations/dispatcher.md:32` also still say `before`. Re-running `cd site && npm run build` (which invokes `sync-docs.mjs`) refreshes them automatically — never edit `site/src/content/docs/` or `site/src/generated/` by hand.

Homepage/docs duplication has already drifted into a security-relevant error.
This is the strongest argument for the audit's core point: restate less,
link more.

## Heading and title consistency audit

Headings were audited across all 20 guides (296 headings). The baseline is
better than the audit implies — frontmatter is disciplined (every guide has
`title`/`description`/`category`/`order`, and H1 always matches `title`) —
but heading *style* is inconsistent in several specific ways (captured as 10 rules below).

### Rule set to adopt (applies to every guide after this plan)

1. **Sentence case for all headings** (already dominant — keep it). H1 is
   exactly the frontmatter `title`. No Title Case.
2. **H2 = descriptive noun phrase** ("What you receive", "Setup: email,
   Slack, Teams"). Reserve imperative verbs for numbered procedure steps
   inside `extending.md`/`development.md`, where a sequence is being taught.
   Today these styles are mixed on the same page (`console.md`: "Jobs view"
   next to "Make job details richer with a JobExecutor").
3. **No vague one-word H2s.** "Outcomes", "The store", "The format",
   "Related" force the reader to open the section to learn anything. Say
   what the reader gets: "Delivery outcomes and what they mean".
4. **No internal tracking IDs in headings.** `(F2.3)`, `(F7.4)`, `(Gap #2)`,
   `(#13)`, `(#5)` appear in ~15 public headings in `api.md` and
   `frontend.md`. They mean nothing to a reader and they leak into the
   right-hand outline. Remove from headings; keep the traceability note in
   body text or the changelog if it is needed at all.
5. **No implementation class names in headings.** `ChatOpsRelayImpl` belongs
   in the bottom "internal details" section, not in a reader's outline.
6. **No parenthetical caveats in headings.** "(not exposed)", "(cron)",
   "`.txt`" — move the caveat to the lead sentence:
   "Internal tuning (not exposed)" → lead with the limit, bury the heading
   at the bottom as "Built-in limits".
7. **US spelling** (`behavior`, `authorization`). Today `behaviour` (5×) and
   "authorisation order" (`extending.md:145`) drift against the dominant
   US spelling used by AEM documentation and the code identifiers.
8. **One numbered sequence per page.** `extending.md` restarts numbering
   (1–9 under "Adding an API endpoint", then 1–6 under "Adding a service") —
   the outline becomes unreadable. Either number continuously or drop
   numbers below H2.
9. **Every guide ends the same way:** reference/task content, then
   "Troubleshooting" (where relevant), then a short "Related pages" list.
   Today only `configuration.md` and `phase-log-format.md` have a `Related`
   section, and troubleshooting is where each author happened to put it.
10. **Keep API method headings as-is** (`## GET …/api/list.model.json`) —
    they are the one perfectly consistent pattern in the set. Only strip
    their `(F…)` suffixes (see rename map).

### Anchor safety (read before renaming anything)

Heading renames change URL anchors (`sync-docs.mjs` uses `github-slugger`).
There are **35 cross-document anchor links** in `docs/`. Two classes:

- **Do-not-rename headings** (linked from many pages, likely externally too):
  `break-glass-elevation` (`access-control.md`), `groups-start-here`,
  `scope-and-topics`, `safety-and-write-policy`, `outbound-notifications`
  (`configuration.md`), `property-redaction` (`audit-trail.md`),
  `topic-scoped-permissions`, `console-state`, `shared-views-and-job-links`.
- **Renames that must update their linkers in the same commit:**
  `api.md` headings losing `(F2.5)` etc. — e.g. `console.md:376` links to
  `#get-apiquarantine-and-post-apiquarantine-f25`; every `(F…)` removal
  changes that slug and must update `console.md`, `operations.md`, and any
  other linker found by `grep -rn '\.md#' docs/`.

There is no heading-redirect mechanism in Starlight config here, so a rename
without a linker sweep is a broken link. `npm run build` runs
`check-links.mjs` and will catch internal ones — run it every phase.

### Heading rename map (highest-value fixes)

| File | Now | Proposed | Why |
| --- | --- | --- | --- |
| `notifications.md` | One pipeline, three event classes | What AEM Job Manager sends you | Reader benefit, not architecture |
| `notifications.md` | Transports and configuration | Setup: email, Slack, and Teams | Task, not component name |
| `notifications.md` | Internal tuning (not exposed) | Built-in limits | Rule 6; move to page bottom |
| `notifications.md` | Failure `.txt` attachments | What you receive when a job fails | Merge into the example block |
| `notifications.md` | What is sent | (deleted — becomes the first section) | |
| `notifications.md` | Outcomes | Why an alert did not arrive | Troubleshooting framing |
| `notifications.md` | Health and status | Alert delivery status | Says what the JSON block is |
| `notifications.md` | Failure modes worth knowing | Troubleshooting | Standard closing section (rule 9) |
| `operations.md` | Post-install checks | Check the install in the console | About doctor first, endpoints after |
| `operations.md` | Edge protection | Dispatcher protection | Matches the dispatcher guide title |
| `console.md` | Console tour | Tour | Shorter; the 2:51 video leads |
| `console.md` | Make job details richer with a JobExecutor | Richer job details with PhaseLog | Consistent noun phrase; `PhaseLog` is the API readers use |
| `console.md` | Stop, retry, requeue and remove | Job actions | Noun phrase (rule 2); detail goes in lead sentence |
| `api.md` (×12) | `… (F2.3)`, `… (F7.4)`, `… (Gap #2)`, `… (#13)` | Same heading, suffix removed | Rule 4; update anchor linkers |
| `frontend.md` | Trigger dashboard and the removed scheduling UI (#13) | Trigger dashboard | History belongs in the changelog, not the outline |
| `frontend.md` | Pins, time zone, sorting and other console affordances | Pins, time zone, and sorting | "…and other…" is a smell; name the set or split it |
| `access-control.md` | What the audit trail proves | What the audit record proves | Actually a security page section-duplicating `audit-trail.md`; consider replacing with a link |
| `audit-trail.md` | The store / What was removed, and why | Where audit records are stored / (move to changelog or delete) | Rules 3–4 |
| `extending.md` | Renumbered 1–9 then 1–6 | Continuous per-procedure numbering with procedure name in H2 | Rule 8 |

## Target information architecture

Keep **file paths and URLs unchanged in Phases 1–7** (only frontmatter
`category` values change, which changes sidebar grouping but not URLs —
verify: routes derive from file paths, categories from frontmatter in
`sync-docs.mjs:818–845`). Category rename is cheap; file moves are not.

| New category | Files (current → new category) |
| --- | --- |
| Start here | `install.md`, `configuration.md`, `console.md` (from Getting Started); new short overview content added as a section of `install.md` or the docs hub, not a new page in Phase 2 |
| Configuration and operations | `operations.md`, `notifications.md`, `dispatcher/README.md` (from Operations) |
| Architecture and security | `architecture.md`, `modules.md`, `frontend.md`, `phase-log-format.md`, `access-control.md`, `audit-trail.md` |
| Reference | `api.md`, `library-consumers.md` (sidebar subtree relabelled "HTTP API", not "API reference" — update `sync-docs.mjs:487, 831, 916, 918`) |
| Contributing | `development.md` (moved from Getting Started), `extending.md`, `testing.md`, `release.md`, `roadmap.md` |

> **Do not create an empty category:** only add `"Using the console"` to `CATEGORY_ORDER` if/when Phase 8 splits `console.md`. Keep `development.md` under **Contributing** (it targets contributors building this repo, not operators installing the package).

Mechanics for the rename: `CATEGORY_ORDER` + `CATEGORY_SLUGS` in
`sync-docs.mjs:22–30`, the `category:` frontmatter in all 20 files,
`docs/README.md` index headings, and `PRODUCT.md:58` counts. The generated
`hub` page (`renderHubHtml`, `sync-docs.mjs:744`) follows automatically.
Never hand-edit `site/src/generated/*` or `site/src/content/docs/*`.

Landing groups are the other homepage driver: `LANDING_GROUPS`
(`sync-docs.mjs:31–36`) has a "Build on it" group whose items come from
frontmatter `landing:` blocks (11 files). Removing API prominence on the
homepage means removing/retargeting those `landing:` items, not just
editing `index.astro`.

## Phase plan

### Phase sequence and PR boundaries

```mermaid
flowchart LR
    P0["Phase 0<br/>Comments & Javadocs<br/>(parallel subagents)"] --> P1["Phase 1<br/>Dispatcher fix<br/>(after default_filters.any)"]
    P1 --> P2["Phase 2<br/>Homepage<br/>(5 sections)"]
    P1 --> P3["Phase 3<br/>Notifications<br/>rewrite"]
    P1 --> P4["Phase 4<br/>Install & ops<br/>reorder"]
    P3 --> P5["Phase 5<br/>Media<br/>redistribution"]
    P4 --> P5
    P2 --> P6["Phase 6<br/>Sidebar &<br/>heading sweep"]
    P5 --> P6
    P6 --> P7["Phase 7<br/>Tech-writer review<br/>(20 parallel agents, >95%)"]
    P7 -. "optional" .-> P8["Phase 8<br/>Split console.md"]
```

Phase 0 **must merge before Phase 1** so every doc edit is written against
accurate, aligned Javadocs and comments. Phases 2, 3, and 4 can run in parallel
after Phase 1; Phase 6 runs next, followed by the Phase 7 wording verification
pass (no URL changes until optional Phase 8).

### Phase 0 — Targeted Javadoc & comment alignment (small parallel subagents, own PR)

**Must run before any documentation fixes** so that `docs/` and the website are
written against accurate, aligned source-of-truth Javadocs and comments.

> **Why Javadocs drifted:** `core/pom.xml` currently configures
> `maven-javadoc-plugin` (3.12.0) with `<doclint>none</doclint>` (lines 152,
> 240), so Maven builds never flagged broken `@param`/`@return`/reference tags
> or stale descriptions.

**Tight scope (high-signal files only — ~5–18 files per subagent):**
Only audit the **`core` Java files that directly drive documentation**.
Do **not** touch `ui.frontend`, `ui.apps`, `ui.config`, `all`, `site/scripts`,
`scripts/`, `core/.../util`, or internal `core/.../service` helpers unless a
specific doc mismatch points to them.

| Subagent | Exclusive ownership (~file count) | Focus |
| --- | --- | --- |
| Agent 1 | `core/src/main/java/.../{config,model,relay,security}/**` (11 files) | OSGi config defaults, `ChatOpsRelay`, access-control Javadocs & comments |
| Agent 2 | `core/src/main/java/.../audit/**` (11 files) | Audit store, sinks, retention, and redaction Javadocs & comments |
| Agent 3a | `core/src/main/java/.../api/**` (first half, ~17 files — interfaces & models) | Public contracts, `@param`/`@return`, doclint fixes |
| Agent 3b | `core/src/main/java/.../api/**` (second half, ~18 files — servlets/endpoints) | Endpoint Javadocs, refusal/status comments, doclint fixes |
| Agent 4 | `core/src/main/java/.../service/` doc-facing entrypoints only (~10–12 files: `JobControlService*`, `JobActionPolicy*`, `SuccessDigest*`, `Quarantine*`, readiness doctor) | Only classes directly referenced by `docs/`; skip internal helpers |

**Explicitly out of scope for Phase 0:**
- `ui.frontend/**`, `ui.apps/**`, `ui.config/**`, `all/**`, `site/**`, `scripts/**`
- `core/src/main/java/.../util/**` and remaining non-doc-facing `service/**` files
- All tests (`core/src/test/**`, `ui.frontend/src/test/**`)
- Generated/built outputs (`ui.frontend/dist/**`, `site/dist/**`,
  `site/src/content/docs/**`, `site/src/generated/**`)

Rules for every subagent:
- Fix **only** broken Javadoc tags, stale/wrong claims, and misaligned comments
  referencing defaults, behavior, or dead tracking IDs (`F2.3`, `Gap #2`, etc.).
- Do **not** rewrite accurate comments or add new Javadocs to untouched methods.
- **Zero behavioral changes** — never touch code, signatures, OSGi property
  names, defaults, or annotations.
- **Required return format** (feeds Phases 1–6):
  1. Files modified (count + list)
  2. Misaligned comments / broken Javadocs fixed (1 line each)
  3. **Code-vs-docs mismatches discovered** (file:line + what `docs/` or
     `README.md` currently claims vs what the code does)

**Mismatch handoff log:** collect all item #3 findings from the 5 subagents
into the Phase 0 PR description (or a checklist linked from this plan) so
Phases 1–6 fix every surfaced drift instead of dropping it.

Acceptance:
- `mvn -pl core javadoc:javadoc -Ddoclint=syntax,reference` passes cleanly on
  the touched packages (do not change `<doclint>none</doclint>` in
  `core/pom.xml` unless separately approved)
- `mvn -pl core test-compile` passes
- `git diff --stat` confirms only files inside the 5 small `core` scopes changed
- `git diff` confirms comments/Javadocs only (zero logic diffs)

### Phase 1 — Correctness sweep (own PR, ~1 hour)

- Fix dispatcher order to **after** `default_filters.any` in:
  `site/src/pages/index.astro:54`, `docs/README.md:70`, `README.md:66–67`,
  `PRODUCT.md:43`, `SECURITY.md:92`.
- Grep gate: `grep -rn 'default_filters' docs/ site/src/ README.md PRODUCT.md SECURITY.md`
  (do **not** rely on `'before.*default_filters'` alone — `README.md:66–67` splits
  `before` and `default_filters.any` across two lines). After `npm run build`, every
  non-historical hit — including synced copies under `site/src/content/docs/` — must say `after`.
- Acceptance: `cd site && npm run build` passes (runs `sync-docs.mjs` + `check-links.mjs`).

### Phase 2 — Homepage (own PR)

Target: 5 sections, from 7. File: `site/src/pages/index.astro` only (plus
any `landing:` frontmatter removals in `docs/`).

| # | Section | Keep / change |
| --- | --- | --- |
| 1 | Hero | Keep headline + lede + Install CTA. Replace synthetic jobs table with the real `console-dashboard.webp` already imported (line 5). Hero stats: drop "16 API resources" → read-only-by-default, write-ahead audit, break-glass (already in `heroFeatures`, lines 58–63) |
| 2 | Why this exists / where it runs | New short section near the top: no SSH/JMX/Felix, read-only default, every write audited + explicit **Author-only, not Publish** callout |
| 3 | Embed in your project | Keep the existing Maven snippet (`mavenDependency`, lines 23–28) + quick-install curl + local SDK note as three clearly-labelled options; link to `install.md` instead of restating its 5 steps |
| 4 | What you get (visual tour) | Promote Entry 004's real screenshots to 3–4 cards using existing assets in `docs/website-assets/console/` (`console-jobs.webp`, `console-job-popup.webp`, `console-trigger.webp`, `console-audit-about-admin-poster.webp`), each linking to the owning guide section |
| 5 | Safety and architecture summary | Keep the 6-gate list (lines 41–48) and the `01-architecture.webp` diagram (line 6) — both are genuinely good — shorten copy, link to Architecture/Access control |

Cut entirely: Entry 006 (meta-docs build section, lines 382–453) and the
`build` group in `LANDING_GROUPS` (`sync-docs.mjs:35`) along with its
API `landing:` frontmatter entries; remove unused `developerPath`/`totals`
imports in `index.astro` if nothing else renders them. Move `llms.txt` mention
to site footer. Top nav becomes: Docs · Install · Architecture · Changelog · GitHub
(drop `API` at line 119). Keep `HTTP API` in the footer Resources column for
direct discoverability.

Acceptance: page renders with no Entry 001–007 chips; no `apiUrl` link in
hero/nav; `npm run build` passes; screenshot checked in a browser at
desktop + mobile width.

### Phase 3 — Notifications rewrite (own PR)

File: `docs/operations/notifications.md` (same URL). New heading tree,
following the rule set above and demonstrating it:

```
# Notifications
## What AEM Job Manager sends you        (promote lines 31–35 table + example, lines 158–175)
## Setup: email, Slack, and Teams        (copy-paste JobManagerConfig snippet for the
                                          config.author path per configuration.md:18–20,
                                          plus Web Console alternative; $[secret:…] tip)
## Success digest (optional)             (cron in ~5 steps; cursor caveats in one paragraph)
## Troubleshooting                      (promote lines 236–242 symptom table; rename
                                          symptom keys from raw enums to plain symptoms)
## Built-in limits                       (30/hour cap, queue 100, timeouts — old lines 91–100,
                                          plus outcomes/health JSON moved here)
## Related pages                         (configuration.md#outbound-notifications, audit-trail.md)
```

Add one real screenshot/example (anonymised failure email or Slack message
card). Move the existing `02-notifications.png` diagram and Mermaid flowchart
down into **Built-in limits** so they stay maintained without blocking setup.
Keep every factual claim from the current page — caps, budgets,
validation rules — just moved down. `ChatOpsRelay`/`ChatOpsRelayImpl`
mentions survive only in "Built-in limits" or a contributor note.

Acceptance: a reader can configure email alerts from this page without
opening `configuration.md`; the copy-paste `JobManagerConfig.cfg.json` snippet
matches the exact PID and property names/defaults in
`core/src/main/java/.../config/JobManagerConfig.java` (verified against Phase 0
handoff); no heading contains a class name, enum, or parenthetical; all anchors
into this page from `configuration.md` still work (`#outbound-notifications`
lives in `configuration.md`, not here — verify with grep).

### Phase 4 — Install and operations reorder (own PR)

- `operations.md`: rename "Post-install checks" → "Check the install in the
  console"; lead with Tools → General → Job Manager → About (readiness
  doctor), endpoints (`health.model.json`, `meta.model.json`) second as
  "if the console will not load".
- `install.md`: add the About/readiness screenshot (reuse
  `console-audit-about-admin` poster asset or capture fresh); add the
  Author-only / when-not-to-use callout near Requirements. Keep the
  "If the table is empty" endpoint section — it is correctly placed there
  already; audit overstated this one.
- Acceptance: first-screen action on both pages is a UI action, not a URL.

### Phase 5 — Media redistribution (own PR, no URL changes)

Keep the chaptered tour video on `console.md` as the hub. Move or duplicate
each chapter clip to the page that teaches that feature (same asset files,
no re-recording):

| Clip (in `docs/website-assets/console/`) | Primary home after Phase 5 |
| --- | --- |
| `console-tour.mp4` | `console.md` (hub, unchanged) |
| `console-jobs-filters.mp4` | `console.md` Jobs view (already there) |
| `console-trigger-job.mp4`, `console-retrigger-job.mp4` | `console.md` actions sections (already there) |
| `console-stop-requeue.mp4` | `console.md` actions (already there) |
| `console-parked-redrive.mp4` | `console.md` Parked (already there) |
| `console-writes-preferences.mp4` | Also embed/link from `access-control.md` break-glass section (new) |
| `console-audit-about-admin.mp4` | Also embed/link from `install.md` readiness step (new) |

Note the honest scope: most clips already sit in their sections inside
`console.md`; the real fix is adding the missing two embeds above and the
`install.md`/`notifications.md` screenshots from Phase 3–4, not moving
files. Splitting `console.md` into pages is Phase 8, judged separately.

### Phase 6 — Sidebar categories + heading sweep (own PR)

- Apply the category rename table above (`sync-docs.mjs`, frontmatter,
  `docs/README.md`, `PRODUCT.md`).
- Apply the heading rename map, updating all 35 anchor linkers in the same
  commit; US-spelling sweep (`behaviour`→`behavior`, `authorisation`→
  `authorization`); strip `(F…)`/`(#…)` heading suffixes in `api.md` /
  `frontend.md`.
- Acceptance: `npm run build` + `check:links` green; outline of every page
  readable without body text (spot-check `notifications`, `operations`,
  `api`, `console`).

### Phase 7 — Technical writer wording verification (parallel subagents, one per doc)

Runs **after Phases 1–6 are complete** (once structure, headings, media, and
sidebar categories are settled). Dispatch **20 parallel subagents — one per
Markdown file under `docs/`** (19 guides + `docs/README.md`; exclude
`docs/website-assets/**` and `docs/release-drills/**`). Because every subagent
owns exactly one file, there are zero merge conflicts.

**Persona:** senior technical writer auditing developer documentation for
clarity, precision, active voice, scannability, grammar, US spelling, sentence
case, and compliance with the 10 heading rules above.

**Strict confidence gate (> 95%):**
- **Apply the edit directly only when confidence > 95%** — e.g., clear typos,
  grammar errors, US-spelling drift (`behaviour` → `behavior`), sentence-case
  or heading-rule violations, redundant filler words, awkward phrasing with an
  unambiguously clearer rewrite, or confirmed wording-vs-code mismatches.
- **Report only (do not edit) when confidence ≤ 95%** — e.g., stylistic
  preferences, major section reordering, alternative phrasing where both read
  well, or anything that could shift technical meaning.

**Hard guardrails (never alter in Phase 7):**
- Do not change URLs, file paths, frontmatter `category`/`order`, or any
  heading on the **do-not-rename** anchor list.
- Do not alter code blocks, JSON/XML snippets, OSGi PIDs, property names,
  defaults, HTTP paths, CLI flags, or Mermaid node IDs.
- Do not invent new claims, benchmarks, or features.

**Required return format per subagent:**
1. **Edits applied (confidence > 95%):** table of `line` · `before` · `after` · `confidence %` · `reason`
2. **Flagged for human review (confidence ≤ 95%, not edited):** suggestions with `line` · `confidence %` · `rationale`
3. **Open factual questions:** anything that looked ambiguous or worth verifying against code

Acceptance:
- All 20 doc reviews complete and summaries collected.
- `cd site && npm run build` passes (runs `sync-docs.mjs` + `check-links.mjs`) with zero broken links or anchors.
- Spot-check `git diff` confirms edits are wording-only and genuinely high-confidence (no churn on technical contracts).

### Phase 8 (optional, decide later) — Split `console.md`

Only if Phases 1–7 leave `console.md` still un-navigable: split into
"Finding and inspecting jobs", "Safe actions and triggering", "Parked
failures and audit trail" with redirects for the old `console/` URL and
updated `llms-full.txt` generation. This is the only phase that changes
public URLs — scope and link-breakage risk must be accepted explicitly
before starting.

## `PRODUCT.md` reconciliation (do inside the matching phase PR)

`PRODUCT.md` currently mandates several things this plan reverses, and
leaves will drift back if it is not updated:

- Line 43: dispatcher "before" → fix in Phase 1.
- Line 26 / principle 4 (line 99): "notifications get a prominent home-page
  feature section" → soften to "a visible feature card linking to the
  guide" (Phase 2). Keeping a full pipeline section on the homepage is what
  made it read as an internal spec.
- Line 27: landing routes visitors to "API reference" as a headline job →
  demote to Reference (Phase 2/6).
- Line 57: "16 HTTP API resource groups" vs 22 generated pages — state both
  counts precisely or drop the number (Phase 6).
- Line 58: guide/line counts — regenerate after the restructure (Phase 6).

## Verification (every phase)

For Phase 0 (targeted `core` Javadocs/comments only):
```bash
mvn -pl core javadoc:javadoc -Ddoclint=syntax,reference
mvn -pl core test-compile
git diff --stat
```
Confirm zero behavioral changes in `git diff`.

For Phases 1–8, per `AGENTS.md`, docs/site changes are verified with the site
build and a browser check, not an AEM deploy (no bundle changes):

```bash
cd site && npm run build        # sync-docs + astro build + check-links
grep -rn 'default_filters' ../docs ../site/src ../README.md ../PRODUCT.md ../SECURITY.md
grep -rn '(F[0-9]\|Gap #\|(#[0-9]*)' ../docs --include='*.md'   # headings only after Phase 6
grep -rn '\.md#' ../docs        # anchor linkers after any heading rename
```

Then open the built site (or `npm run dev`) and check the edited pages at
desktop and mobile widths, including the right-hand outline — that outline
is where heading problems are actually visible.

## Risks and non-goals

- **Anchor breakage** is the main risk; mitigated by the do-not-rename list
  and the build-time link checker.
- **Landing-group coupling:** homepage content is partly generated from
  `landing:` frontmatter (`sync-docs.mjs:704–723`). Phase 2 must edit
  frontmatter, not only `index.astro`, or the next sync resurrects it.
- **Non-goals:** no new marketing claims, benchmarks, or counts that are not
  traceable to code/docs (per `PRODUCT.md` constraints); no URL changes
  before Phase 8; no rewriting of accurate deep-reference content
  (`api.md` contracts, `configuration.md` key tables) beyond headings.
- **Brand:** keep the direct, evidence-first voice and the existing visual
  system; this plan changes information architecture and headings, not
  identity.

## Definition of done

- [ ] Phase 0: 5 small, non-overlapping `core` subagents fixed broken Javadocs
      and misaligned doc-facing comments (~10–18 files each); `javadoc:javadoc
      -Ddoclint=syntax,reference` and `test-compile` pass; mismatch handoff log
      captured.
- [ ] Phase 1: zero "before `default_filters`" statements remain.
- [ ] Homepage: 5 sections, no Entry chips, no API in hero/nav, real
      screenshot in hero.
- [ ] `notifications.md`: reader can configure alerts from the page alone;
      internal detail confined to the bottom section.
- [ ] `install.md` / `operations.md`: UI-first checks, screenshots present,
      Author-only callout present.
- [ ] Headings: sentence case, no internal IDs, no class names, no vague
      one-worders, US spelling — verified by grep + outline spot-checks.
- [ ] Sidebar: renamed categories live, API subtree collapsed under
      Reference.
- [ ] Phase 7: all 20 docs reviewed by parallel technical-writer subagents;
      only > 95% confidence edits applied; ≤ 95% suggestions reported for
      review; `cd site && npm run build` green.
- [ ] `PRODUCT.md` reconciled; `npm run build` green on final commit.
