# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Stack

Astro + Starlight static site in `site/`, built from the canonical docs in `/docs` and the root `CHANGELOG.md`. The site is built by `.github/workflows/site.yml` (`npm run build`, which syncs docs, builds Astro, and runs `check-links.mjs`) and deployed to GitHub Pages under `/aem-job-manager/`.

## Users

The documentation portal is **developer documentation** for:

- **AEM developers and integrators** — Java/AEM engineers installing the package, configuring OSGi, understanding the architecture and request lifecycle, calling the HTTP API, extending the console, testing changes, or depending on the exported `core` bundle. They arrive with a build, integration, or debugging question and need exact contracts, defaults, and constraints.
- **Platform operations and support engineers** — the product landing page still explains the console and its safety model for teams evaluating or running AEM Job Manager, and operational/security guides remain in the developer docs because developers building and operating the console need them. Navigation and page metadata use a single unified structure across all guides.

## Product Purpose

AEM Job Manager is an operations console for Apache Sling jobs on AEM as a Cloud Service. It lets teams inspect jobs, stop or retry them, remove history, requeue work, capture failures for triage, trigger work, and review an audit trail without SSH, JMX, or the Felix console.

The website has two jobs:

1. **Landing** — explain what AEM Job Manager is, show the console at work, give notifications a visible feature card linking to the guide, establish the safety model, and route visitors to the developer docs, install guide, architecture, changelog, or GitHub/Maven.
2. **Developer documentation** — make the full guide set, HTTP API reference, architecture, security model, operational guides, and contribution guides fast to navigate and easy to read at depth, with a single developer quick path and no operator/developer audience split.

Success means a first-time visitor can understand the product and reach a working install path quickly, while a developer can land on any deep page and find the exact section, default, refusal code, or endpoint without guessing.

## Positioning

An operations console for Apache Sling jobs on AEM as a Cloud Service. Reads are service-backed API exporters; writes are resource-type servlets gated by role checks, CSRF validation, same-origin/body-size guards, and the effective write mode. `readOnlyMode` is on by default; writes require an explicit policy decision and may be opened per administrator through time-boxed break-glass elevation. Job actions are write-ahead audited, and audit/retention are separated across four least-privilege service users (`read`, `write`, `audit`, `retention`).

The product is not a generic job scheduler and does not replace AEM's Sling JobManager. It is a narrow, safety-first control surface over Sling jobs, with a split between a static React frontend and a small auditable backend.

## Operating Context

- Runs on AEM as a Cloud Service, or AEM SDK 2026.10+ runtime for local development (compiles against `aem-sdk-api` 2026.3).
- Installed from the `aem-job-manager.all` zip on GitHub Releases, embedded in a Cloud Manager project's `all` module, or via Maven Central (which can lag GitHub Releases).
- Operators open **Tools → General → Job Manager** (`/apps/aem-job-manager/content/dashboard.html`).
- The package ships four service users plus `/var/aem-job-manager` and `/conf/aem-job-manager` stores, and creates no user groups. Role groups come from OSGi configuration (`viewerGroups`, `operatorGroups`, `adminGroups`, `topicOperatorGroups`).
- A standard Cloud Manager install is author-only; a Dispatcher-fronted or custom mount needs the dispatcher deny fragment (`docs/dispatcher/ajm_filters.any`) included last in `filters.any`, after `default_filters.any` and all project allow rules (Dispatcher uses last-match-wins).
- Repository documentation lives in `docs/` and is the source of truth. The root `README.md` is the product overview; `docs/README.md` is the index.

## Capabilities and Constraints

Confirmed capabilities that the site should surface truthfully:

- **Job inspection**: list and detail views, normalized state buckets, raw Sling state, keyset pagination, failure clustering, state filters pushed to Sling query types, explainability for why a job is not running, requeue lineage, ownership annotations, pinned jobs, local/UTC time-zone preference, sortable headers.
- **Job actions**: stop, retry, remove history, requeue, trigger a job from a catalog topic, dry-run and idempotent submit via `requestId`, `allowedActions` and `blockedReasons` shared between UI and endpoint, CSV export.
- **Failure triage**: event-driven quarantine capture, Parked view, redrive and redact actions, quarantine reads restricted to administrators and not audited.
- **Audit and compliance**: write-ahead append-only JCR audit store, records including `INTENT`, `OK`, `FORBIDDEN` and `PARTIAL`, NDJSON logger sink for SIEM forwarding, scheduled retention task (`auditRetentionCron`, default nightly `0 30 3 * * ?`), audit CSV, property redaction, user/role/impersonation attribution, request correlation id.
- **Access control**: viewer/operator/administrator roles from configured groups (built-in `admin` always resolves to Administrator), topic-scoped non-admin permissions, read-only default, out-of-the-box (OOTB) topic protection, CSRF and request guards, per-administrator break-glass elevation (5–120 min ceiling enforced by `ElevationServiceImpl` from `maxElevationMinutes`, within `ElevationService`'s absolute 5–240 min bounds — see `docs/security/break-glass-elevation.md`) with reason, optional ticket and expiry, impersonated sessions always read-only, four separate service users (`read`, `write`, `audit`, `retention`) verified by diagnostics.
- **Operations**: readiness doctor, on-demand queue health/wait SLO/drain ETA, diagnostics probes, request/elevation/quarantine stores, freeze and uninstall procedures, ownership profiles, exception statistics.
- **Notifications**: one outbound pipeline with three classes — immediate failures (redacted `.txt` attachment by email, bounded inline excerpt in chat), immediate write operations, and cron-batched success digest; Slack, Teams, and email transports; caps and refusal codes.
- **Developer surface**: HTTP API resource types under the dashboard API tree (split into generated endpoint pages by `site/scripts/`), exported `core` packages, supported API is `PhaseLog` and `ApiResources` (other exported packages are internal), `library-consumers` guide, extension recipes, test layers and gates.
- **Documentation set**: repository guides across Start here, Configuration and operations, Architecture and security, Reference, and Contributing; editable architecture diagrams with exported PNG/SVG images; inline Mermaid figures; brand assets and console screenshots.
- **Current release context**: GitHub Releases and Maven Central are independent channels and can lag each other. Read the current tagged release and latest Maven Central version from the repository README/release reference, and do not present unreleased features as shipped unless the content is updated.

Constraints:

- Do not invent customers, testimonials, benchmarks, pricing, uptime numbers, or capabilities.
- No fabricated metrics or stale counts in shipped imagery.
- Product claims must be traceable to the repository docs or code.
- Apache License 2.0.

## Brand Commitments

- **Name**: AEM Job Manager.
- **Existing mark**: three queue rows with the middle row accented and a solid advance arrow; `#101828` tile, white rows, `#84adff` middle row; `viewBox="0 0 40 40"`. Existing assets live under `docs/website-assets/brand/`.
- **Existing headline**: "See every Sling job, know why it is stuck, and act on it."
- **Existing console visual system**: small token set — one neutral surface scale, one blue accent, semantic success/warning/danger colors, 1 px rules, tabular numerals, light and dark themes, no gradients, illustrations, or decorative shadows in the console itself.
- **Voice**: direct, operational, evidence-first. Name the mechanism and the safety boundary; avoid hype.
- **License**: Apache-2.0.

## Evidence on Hand

- Root `README.md` — product overview, install script, Maven dependency, docs index.
- `docs/README.md` — documentation map and conventions.
- `docs/getting-started/install.md`, `configuration.md`, `development.md` — setup, every OSGi key, toolchain.
- `docs/architecture/architecture.md`, `modules.md`, `frontend.md`, `phase-log-format.md` — system shape, request lifecycle, packages, UI state, phase log API.
- `docs/security/access-control.md`, `topic-scoped-permissions.md`, `break-glass-elevation.md`, `audit-trail.md`, `property-redaction.md` — roles, groups, service users, topic scope, elevation, audit store, SIEM sink, redaction.
- `docs/operations/operations.md`, `notifications.md` — readiness, topology, scheduling, health, logs, performance, freeze, uninstall, notification pipeline.
- `docs/reference/api.md`, `library-consumers.md` — every endpoint and exported API contract.
- `docs/contributing/extending.md` and its recipe/reference pages, `testing.md`, `release.md`, `release-reference.md`, `roadmap.md` — extension recipes, shared guardrails, test layers, release runbook and reference, backlog.
- `docs/dispatcher/README.md` and `docs/dispatcher/ajm_filters.any` — dispatcher deny fragment and verification.
- `docs/diagrams/01-*.png` through `05-*.png` plus editable drawio/SVG.
- `docs/website-assets/brand/` (`icon.svg`, `banner.svg`, `banner@2x.png`, `JOB-Manager-DashBoard.png`, `icons.html`) and `docs/website-assets/console/` (WebP screenshots/posters and full-bleed MP4 walkthroughs; see its README).
- `docs/website-assets/` is the single canonical brand and screenshot source consumed by the site importer.

No customer logos, quotes, benchmarks, case studies, pricing, or third-party adoption evidence exist in the repository. Do not fabricate them.

## Product Principles

1. **Developer documentation first.** The docs portal is a single developer-docs surface with one quick path and no operator/developer audience routing. Keep operational, security, and notification guides in the docs because developers building and running the console need them, and use the product roles (viewer, operator, administrator) only as accurate product concepts.
2. **Prove, don't claim.** Show the real console, real endpoint contracts, and real refusal codes. Every factual statement should be traceable to the docs or code.
3. **Safety is a feature, not fine print.** Read-only by default, gated writes, break-glass elevation, write-ahead audit, and least-privilege service users deserve prominent, plain-language explanation.
4. **Make notifications a visible product capability.** The home page gives notifications a visible feature card: redacted failure `.txt` evidence, three event classes, caps and bounded queue, email/Slack/Teams delivery, and audited outcomes. The notifications guide stays the source of detail.
5. **Depth without disorientation.** The site should feel effortless even on a long API reference: keep global orientation, section navigation, and page outline visible at once.
6. **One source of truth.** The site should be generated from or stay closely bound to the repository's Markdown and assets; do not fork operational guidance into marketing copy.
7. **Machine-readable by default.** Offer clean page actions (copy page, view as Markdown, LLM-friendly index) without letting them clutter the reading experience.

## Accessibility & Inclusion

The existing console already treats light/dark themes, `prefers-reduced-motion`, keyboard command palette, ARIA grid semantics, deep-linkable routes, and empty states as baseline expectations. The website should meet WCAG 2.2 AA: semantic landmarks and heading order, full keyboard operation, visible focus, skip links, contrast-safe text on tinted surfaces, reduced-motion equivalents for every animation, and a usable mobile reading experience. The right-hand page outline should remain reachable on mobile, not simply disappear.
