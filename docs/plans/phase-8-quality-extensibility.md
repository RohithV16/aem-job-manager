# Phase 8 — Quality gates and extensibility

**Goal:** changes cannot regress silently, releases are promotable artifacts with a rehearsed way back, and other teams extend the console without forking it.
**Depends on:** everything above (tests target the final surfaces).
**Exit criteria:** the nine retained features DONE; CI enforces the ratchet and the contract. F8.9 and F8.10 were removed by owner decision; F8.11 was kept and extended to Slack, Teams and email.

| # | Feature | Idea | Effort | Status |
|---|---|---|---|---|
| F8.1 | Coverage ratchet | #58 | S | DONE |
| F8.2 | AemContext servlet harness + ArchUnit | #59 | M | DONE |
| F8.3 | DTO ↔ TS contract | #60 | M | DONE |
| F8.4 | Playwright E2E on containerised SDK | #61 | L | DONE (harness + 4 specs; outside `mvn verify` by design) |
| F8.5 | axe + visual regression | #62 | M | DONE |
| F8.6 | Load and soak profile | #63 | L | DONE |
| F8.7 | Determinism + flake quarantine | #64 | S | DONE |
| F8.8 | Three-stage release gate + rollback drill | #65 | M | DONE (gate scripted + drill `20261211T121426Z-6354`; `docs/release.md` written) |
| F8.9 | Extension SPI | #57 | M | REMOVED (owner decision: fork rather than an SPI the UI cannot render) |
| F8.10 | Federation (read-only peers) | #17 | L | REMOVED (owner decision: one instance, no peers) |
| F8.11 | Outbound notifications | #54 | L | DONE + EXTENDED (Slack, Teams Workflows and email after every write; async, capped, redacted) |

---

## F8.1 — Coverage ratchet
**Steps:** `jacoco:report-aggregate` in `all`; `jacoco:check` on `service`/`util` (60% instr / 50% branch), DTO/model excluded, floors from a checked-in baseline ratcheted +5 per release; Vitest v8 thresholds (lines 70 / branches 60); bind `check` to `test`/`package` (Cloud Manager runs `package`).
**Acceptance:** a deliberately uncovered method fails the build in CI; the report aggregates across modules.

## F8.2 — Servlet harness + ArchUnit
**Steps:** shared base with AemContext + Sling Mock; golden-file bodies (JSONassert `NON_EXTENSIBLE`) for list/detail/meta/error envelopes; the matrix: no CSRF, wrong role, unknown topic, bad verb, CSV quoting, `dryRun`, 207 partial; ArchUnit rules (no `com.day.cq.*` in DTOs, servlets only in `api`, no static mutable state).
**Acceptance:** the harness runs headless in CI; removing a CSRF check fails a test.

## F8.3 — DTO ↔ TS contract
**Steps:** `types.ts` authoritative → JSON Schema → JUnit validation of serialised DTOs; CI `git diff --exit-code` on regenerated types; pinned `@JsonProperty`/`NON_NULL`/ISO-8601.
**Acceptance:** renaming a DTO field breaks the Java build before the SPA build.

## F8.4 — Playwright E2E
**Steps:** quickstart container, package install, seeded jobs, Playwright flows (dashboard, deep link, confirm dialog, bulk stop refused in read-only, CSV export, keyboard open/back).
**Acceptance:** suite green nightly; a broken clientlib path fails it.

## F8.5 — axe + visual regression
**Steps:** `vitest-axe` on the main components; `@axe-core/playwright` on the deployed page; screenshots of empty/populated/dialog/error states with animations frozen and charts masked.
**Acceptance:** zero serious/critical violations; a z-index or CSS-order regression produces a diff.

## F8.6 — Load and soak
**Steps:** seed ~50k jobs; k6 smoke/load/4h soak; thresholds on p95 and error rate; JFR during soak to catch heap growth.
**Acceptance:** baseline recorded in the repo; a deliberate N+1 trips the p95 threshold.

## F8.7 — Determinism and quarantine
**Steps:** injected `Clock`, `user.timezone=UTC`, `@Timeout`, `Locale.ROOT`, sorted assertions; `@Tag("quarantine")` with owner + 10-day expiry, excluded from PR runs, `rerunFailingTestsCount=1` only there.
**Acceptance:** the suite passes on a UTC CI box and an IST workstation; quarantined tests are listed in the build summary.

## F8.8 — Release gate and rollback drill
**Steps:** `bnd-baseline` API check + FileVault validation + analyser strict pre-merge; tag-driven build; artifact + SHA-256 + CHANGELOG promoted to stage behind manual approval; post-deploy smoke; quarterly rollback runbook with a recorded run id.
**Acceptance:** an intentional API break fails pre-merge; the rollback runbook was executed once and the run id is in `docs/release.md`.

## F8.9 — Extension SPI (removed)
**Status:** removed before release. The `spi` package, `ExtensionRegistry`, the OSGi export and the optional guard/backing-action call sites are gone. The core `JobActionPolicy` is the only gate; a customer that needs different actions or columns forks.

## F8.10 — Federation (removed)
**Status:** removed before release. Only one instance will run, so there are no peers. The endpoint, six configuration keys, `meta.federation` and the peer-fetch code are gone.

## F8.11 — Outbound notifications
**Steps:** after every successful write (not only an action batch), post one redacted summary to each configured transport: Slack incoming webhook (`{"text": ...}`), Microsoft Teams Workflows adaptive card, and email through the Day CQ Mail Service. Delivery runs on one daemon thread behind a bounded queue; webhook URLs must be HTTPS; `relayMaxPerInterval` is a hard cap. No inbound endpoint, no command parser, no chat identity mapping.
**Acceptance:** a Slack, Teams and email delivery is proven against local/mocked endpoints; a slow or failing endpoint never delays or changes the write; over-cap and full-queue refusals are audited; the payload is redacted by `JobMapper.redactText`.
