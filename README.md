# AEM Job Manager

[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=coverage)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Duplicated Lines](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=duplicated_lines_density)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=bugs)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Code Smells](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=code_smells)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=RohithV16_aem-job-manager&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=RohithV16_aem-job-manager)

[![Maven Central](https://img.shields.io/badge/maven%20central-not%20yet%20published-lightgrey)](#release-and-distribution)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![AEM as a Cloud Service](https://img.shields.io/badge/AEM-as%20a%20Cloud%20Service-red)](https://experienceleague.adobe.com/en/docs/experience-manager-cloud-service)

> The badges read SonarCloud for the `main` branch. A verified local run of the same code measures
> **0 issues and 0.8% duplicated lines** (`scripts/sonar-local.sh`); the gate badge turns green as
> those analyses land on `main`.

An operations console for Apache Sling jobs on AEM as a Cloud Service. It turns the read-only
M&G jobs dashboard into a permission-aware control surface: inspect jobs, stop or retry them,
remove history, requeue work, attribute work to a vendor and review an audit trail.

Built as a standard AEM Maven archetype project. The UI is React 19 + TypeScript, bundled into a
single AEM client library. The backend is an OSGi bundle that talks to the Sling `JobManager` and
protects every write with role checks and CSRF validation.

## Why this exists

The reference dashboard could only list jobs. Production support needs to answer three questions
quickly and safely:

1. **What is running, what is stuck, and who owns it?**
2. **Can I stop or retry this without SSH, JMX or the Felix console?**
3. **Who changed what, when, and with what reason?**

AEM Job Manager answers those with a dense, keyboard-friendly console and a server-side audit log.

## Features

**All planned features are implemented except the three the owner removed before release:**
federation (F8.10), the extension SPI (F8.9) and tenant profiles (F5.5). The plan files in
[docs/plans/](docs/plans/) are the ordered record; `CHANGELOG.md` carries the per-feature detail and
the removal rationale.
The table below summarises by phase and names the evidence for each area, because "built" and
"proven" are different claims.

| Phase | What it adds | Verified by |
| --- | --- | --- |
| 1 — Correctness and safety floor | Real `slingState` beside the failure bucket; one `JobActionPolicy` for button, API and executor; stop outcomes observed, not assumed; state filters pushed to Sling query types; `dryRun` + `requestId`; break-glass elevation; traffic-independent metrics sampler; dispatcher deny fragment | Live AEM SDK smoke, core JUnit suite, servlet harness (CSRF, role, 207, replay) |
| 2 — Triage at scale | Requeue lineage + duplicate guard; “why is this not running” (`queueState`); keyset cursor; failure clustering by fingerprint; quarantine + redrive; one-shot scheduled retries | Servlet/unit tests for cursor, clustering, quarantine caps and scheduling; live SDK capture |
| 3 — UX, navigation, accessibility | Deep-linkable routes; sidebar views with live counts; saved views; page-by-page paging; table keyboard model; honest selection; job popup plus deep-linked detail page; command palette; live regions and focus repair | Frontend Vitest suite, browser keyboard walkthrough, axe/Playwright specs (outside `mvn verify`) |
| 4 — Motion | Motion tokens and preference; changed-since-poll tint; progress interpolation; overlay enter/exit; bulk-bar reveal; non-hijacking log tail | 240 ms motion-budget test that fails on a hard-coded duration; `canAnimate()` false at subtle/off/reduced; visual specs outside the reactor |
| 5 — Enterprise adoptability | Bring-your-own groups + readiness doctor; topology probe; environment identity; tier detection + capability descriptor; ownership registry | Unit tests for the descriptor, a forced-tier live check (`topologyOverride=publish`), live readiness rows |
| 6 — Observability | Self-instrumentation; structured logs + correlation id; tagged health checks; queue board + wait SLO; diagnostics endpoint; audit sinks (JCR + NDJSON logger) | Endpoint tests, live mock Slack/Teams delivery, diagnostics probes, health status mapping |
| 7 — Audit and access hardening | Four-way service-user split; SHA-256 audit chain + HMAC seal; legal holds, purge receipts, redaction; permission explainer + attestation; IMS org binding and impersonation rows | 15 `hasPermission` probes run as each user, tamper test that fails at the edited record, live range verify and seal |
| 8 — Quality gates and notifications | Coverage ratchet; servlet harness + ArchUnit; DTO↔TS contract; Playwright E2E; axe + visual regression; load/soak profile; determinism and flake quarantine; three-stage release gate + rollback drill; outbound Slack/Teams/email notifications after every write | CI gates, recorded rollback drill `20261211T121426Z-6354`, contract test, notification unit tests |

### What the build does not claim

- The audit chain is **tamper-evident, not tamper-proof**. The optional HMAC seal or an off-instance
  copy is what raises the bar; a principal who can write `/var/aem-job-manager/audit` can recompute
  an unkeyed chain.
- **Notifications are one-way, on by default, and email-first.** Slack, Teams and email are outbound
  only; there is no inbound chat command, and delivery never blocks or fails the write that
  triggered it. Email is the default channel (set `relayEmailRecipients`); Slack and Teams are
  opt-in by setting their webhook URL in OSGi.
- The **publish tier is detected, not shipped.** No `config.publish` is packaged: the console is an
  author tool. The tier probe and the `403 TIER_READ_ONLY` write gate are unit-tested and can be
  exercised with `topologyOverride=publish`, but no publish instance ran in this build.
- **Playwright E2E, axe and visual regression run outside `mvn verify`** — they need a running
  instance and a browser. A green reactor does not prove the deployed UI rendered.
- **Quarantine lives in its own tree** (`/var/aem-job-manager/quarantine/<fingerprint>/<jobId>`),
  created and granted to the write service user by repoinit.
- **IMS claims are trusted from headers.** The org/email binding is sound only when the edge strips
  client-supplied `x-ims-*` copies; with the shipped empty `allowedImsOrg`, no binding is enforced.

The UI is deliberately a **console**, not a marketing dashboard: flat surfaces, one accent colour,
tabular numbers, 13 px type, a full-width data table and a full-page job detail view.

## Requirements

- AEM as a Cloud Service, or AEM SDK 2026.10+ for local development.
- Java 21 toolchain. `.cloudmanager/java-version` is `21`, so Cloud Manager builds with JDK 21 and
  does **not** opt the target environment into the Java 25 runtime. A JDK 25 local build works too
  (the enforcer accepts 21+); use `-Pjava25` to emit Java 25 bytecode once every target environment
  has moved to that runtime.
- Maven 3.9+.
- Node 22.14+ only when building the frontend locally. The Maven build downloads its own Node.

## Install

### Package Manager

1. Build the package locally (`mvn clean install`) or, once the first release is published,
   download `aem-job-manager.all-<version>.zip` from GitHub Releases.
2. In AEM, open **Tools → Deployment → Packages** and upload/install the zip.
3. Open **Tools → Jobs** (`/apps/aem-job-manager/content/dashboard.html`).

`ui.config` creates the five service users and the `/var/aem-job-manager` stores. It creates **no
groups**: the role groups are yours, named in configuration (see *First-run setup*).

### Cloud Manager / Maven

The `all` module is the deployable artifact. It embeds the core bundle and the `ui.apps` and
`ui.config` packages. Add it to a pipeline as the single content package, or unpack it into an
existing `all` module with `content-package-maven-plugin` and the `aem-job-manager.all` dependency
(type `zip`).

For a project that wants the Java API only, depend on
`io.github.rohithv16:aem-job-manager.core:<version>`; it is an OSGi bundle with no compile-time
dependencies on the frontend.

### First-run setup

1. **Point the console at your own groups.** The add-on ships no principals and creates no
   groups: permissions come only from the three configuration keys, whatever your organization
   calls its groups. Set `viewerGroups` (required to read anything), and `operatorGroups` /
   `adminGroups` as needed:

   ```json
   {
     "viewerGroups":   ["acme-jobs-viewers"],
     "operatorGroups": ["acme-jobs-operators"],
     "adminGroups":    ["acme-jobs-admins"],
     "managedGroups":  false
   }
   ```

   The shipped configuration leaves all three lists empty. With them empty, only the AEM `admin`
   user (and members of a configured admin group) can read data; everyone else gets a 403 whose
   message names `viewerGroups`, `operatorGroups` and `adminGroups`. The readiness doctor on
   **About** (and the `AEM Job Manager readiness` health check) FAILs — naming the same three
   keys — until a viewer group is configured, and FAILs again if a configured name does not exist.
   `managedGroups` is kept only so an old PID still deserializes; it no longer changes anything.
2. Set **Custom topic prefixes** to your application namespaces. The shipped default is empty,
   and empty means the *Application jobs* scope (`scope=custom`) is empty: it returns no rows and
   says why, rather than showing every topic on the instance. `scope=all` remains the explicit
   "show me everything" scope. Configure `topicPrefixes` (or `topicMappings`, or a vendor) to make
   the application scope real.
3. If this deployment fronts a vendor, set **Vendor enabled** and **Vendor id** plus
   **Vendor topic patterns** in the same configuration; leave them empty to run without a vendor.
4. **Read-only mode is on by default**, so a fresh install cannot act on jobs. Enable writes either
   by turning read-only off deliberately, or — preferably — through an administrator's break-glass
   elevation, which is bounded, attributable and audited. Turn read-only back on for change freezes.
5. **Operations on out-of-the-box topics**: `allowOotbOperations` defaults to `false` and the
   shipped `config.author` keeps it `false`, so platform topics are not operable. Set it to `true`
   only if support explicitly owns Adobe platform jobs. An upgrade whose PID does not set the key
   keeps the historical default (`false`); the readiness doctor names the key rather than changing
   what is operable.
6. Keep **Require a reason** on (the default).
7. Optionally set `environmentId`/`regionId`/`environmentLabel` (the `$[env:...]` placeholder is
   supported). The id appears in the header, every audit row and the audit CSV header; an unresolved
   placeholder is reported on About and by the doctor, never printed as a name and never used in a
   download file name.
8. On AEM as a Cloud Service the console detects the platform and hides the OSGi console, config
   manager, CRX/DE and package manager links instead of offering links that 403. On an SDK/AMS
   author, each caller only sees the links their own account can open; a viewer gets a reason
   (`needs console admin`) instead of a link. Nothing to configure; `topologyOverride` exists for
   diagnostics only.
9. The console ships for the **author** tier (`cloudManagerTarget=author`). There is no
   `config.publish`: a publish instance is detected at runtime and every write answers
   `403 TIER_READ_ONLY` before a job is resolved, but the read-only publish configuration and its
   repoinit are no longer packaged, because nothing here tested them on a real publish. Installing
   the package on publish by hand therefore gives you the shared config (`readOnlyMode` defaults to
   `true`) and needs its own `viewerGroups`; it is supported as a read-only view, not as a shipped
   tier.

### Dispatcher fragment

The console's API is ordinary `.model.json` under the page, and the stock AEMaaCS filter set allows
that shape (`/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }`). A
dispatcher that is not told otherwise will serve job data through the CDN.

The `dispatcher/` module ships `src/conf.dispatcher.d/filters/ajm_filters.any`. It is **not part of
the `all` content package** and cannot be installed from Package Manager: dispatcher configuration
is pipeline code on AEMaaCS. Copy the fragment into the dispatcher configuration and `$include` it
**before** `default_filters.any` and `filters.any`, because rules are evaluated in order and the
first match wins. See [dispatcher/README.md](dispatcher/README.md) for the exact order and the
verification command.

### If the table is empty

The list endpoint is the page's Sling Models exporter; there is no `/jobs` or `/bin` servlet:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json?scope=all&limit=10
```

`pagination.available = 0` means the instance has no `ACTIVE`/`QUEUED` jobs and no retained
history to open. A job detail is fetched from:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job-id>
```

The dashboard must be installed as `aem-job-manager.all` so the page has the `jcr:content/api`
resources. There are 17 of them: `meta`, `health`, `stats`, `metrics`, `diagnostics`, `queue`,
`list`, `detail`, `explain`, `audit`, `auditverify`, `attestation`, `action`, `elevation`, `hold`,
`quarantine`, `scheduled` (listed with verbs in [docs/api.md](docs/api.md)). Reinstalling only the
core bundle leaves the UI without those resources.

## Permissions

| Role | Configured with | Can do |
| --- | --- | --- |
| Viewer | `viewerGroups` | Open the console, list jobs, read details |
| Operator | `operatorGroups` | Everything a viewer can do, plus stop, retry and requeue |
| Administrator | `adminGroups` | Everything an operator can do, plus remove history, read the audit trail and purge it |

The add-on ships **no principals**: there is no `aem-job-manager-*` group to add anyone to, and
the repoinit creates none. Put the names of groups your organization already manages into the three
lists. Members of the platform `administrators` group do **not** get a console role; only the
configured admin groups do, plus the local `admin` user. The console *shell* (the page and its
clientlib) is readable by `everyone` so the SPA can load and explain what to configure; the data is
the security boundary and stays gated. Tenancy is filtering, not isolation — see
[docs/permissions.md](docs/permissions.md).

Role checks run on the **request** resource resolver; only the membership lookup falls back to the
read-only service user when a member's session cannot read the group node it belongs to (the caller
gains no content permission from it). The console never elevates the caller to the bundle's service
user for reads or writes. F7.1 splits the service side into four principals — read
(no `/var` access), write (no audit tree), append-only audit (cannot delete a record) and retention
(only path that deletes an expired bucket) — and `diagnostics.model.json` proves the split with
`hasPermission` checks run as each one.

See [docs/permissions.md](docs/permissions.md) for the full model and the ACLs created by repoinit.

## Vendor

A deployment fronts one vendor, configured in the **AEM Job Manager** OSGi configuration
(`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig`): `vendorEnabled`, `vendorId`,
`vendorName`, `vendorTopicPatterns`, `vendorOwner`, `vendorContact` and `vendorSlaMinutes`. The
mapping attributes job topics to the vendor (label, owner, SLA, the `vendor:<id>` scope) and is
owned by a single admin setting; there is no separate vendor console. See
[docs/vendor.md](docs/vendor.md).

## API

All endpoints are resources under `/apps/aem-job-manager/content/dashboard/jcr:content/api` and require an authenticated AEM session:

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `meta.model.json` | Capabilities (including `writable`), elevation state, topology/tier, topics, vendor mapping, defaults, instance identity |
| GET | `health.model.json` | Liveness, `JobManager` availability, readiness rows, the edge probe and the console's tagged health rows |
| GET | `metrics.model.json` / `metrics.prom` | The console's own counters (JSON / Prometheus text) |
| GET | `queue.model.json` / `queue.csv` | Queue health board and the wait SLO |
| GET | `diagnostics.model.json` | Administrator-only self-diagnosis, including service-user probes |
| GET | `list.model.json` / `list.csv` | Filtered job list and summary; keyset pagination via `nextCursorToken`; CSV export |
| GET | `detail.model.json?id=...` | Job detail, phases, progress log and properties (Sling Models exporter) |
| GET | `stats.model.json` | Overall and per-topic statistics plus history |
| GET | `audit.model.json` | Audit records (administrators) |
| GET | `audit.csv` | Audit export as CSV (administrators) |
| POST | `audit` | Purge audit buckets (administrators) |
| GET / POST | `auditverify.model.json` | Verify a chain range; `POST` seals it (administrators) |
| GET / POST / DELETE | `hold` | List, create or release a legal hold (administrators) |
| GET | `explain.model.json` | Why an action would be refused, from the same policy gate |
| GET | `attestation.model.json` / `.csv` | Point-in-time access attestation (administrators) |
| GET / POST | `quarantine` | List/read the Parked store (administrator); redrive or redact |
| GET / POST | `scheduled.model.json` / `scheduled` | List one-shot schedules; `POST` cancels one |
| POST | `action` | Stop / retry / remove / requeue / schedule one or more jobs; accepts `dryRun` and `requestId` |
| POST | `elevation` | Open a break-glass write window (administrators) |
| DELETE | `elevation` | Close the write window early (administrators) |

`list.model.json` returns an opaque `nextCursorToken`, not an offset: the next page seeks past the
last row, and an expired or mismatched cursor reports `cursorExpired` and starts at the top. Integer
offsets are refused with `400`.

Write requests must be `application/json`, carry a Granite `CSRF-Token` header, and stay under
16 KB. See [docs/api.md](docs/api.md).

## Build and test

```bash
# Java 21 toolchain (JDK 25 also works; see docs/operations.md)
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
mvn clean install

# Frontend only — node/ is gitignored and downloaded by Maven, so put it on PATH first
mvn -pl ui.frontend generate-resources
cd ui.frontend
export PATH="$PWD/node:$PATH"
npm ci
npm run typecheck
npm test
npm run test:coverage
npm run build
```

`mvn clean install` runs the frontend build, copies the client library into `ui.apps`, packages the
bundle and produces `all/target/aem-job-manager.all-<version>.zip`.

A green reactor does not cover everything. It runs the Java suites, the JaCoCo floors, the
architecture rules, the DTO contract and the SPA's `test`, `typecheck` and `build` — but **not**
`npm run test:coverage`, so the Vitest thresholds only fail when you run them explicitly. The
Playwright/axe/visual specs are outside it too. See [docs/development.md](docs/development.md) for
the day-one setup and [docs/testing.md](docs/testing.md) for what each suite proves.

## Release and distribution

- **GitHub Releases** carry the `all` zip and the core bundle. This is the supported way to install
  the console into an AEM project or upload it manually.
- **Maven Central** is the release target for the parent POM and the core bundle
  (`io.github.rohithv16:aem-job-manager.core`) — see [docs/release.md](docs/release.md). It is not
  published yet: the coordinates and the publishing workflow exist, the first upload happens with
  the 1.0.0 release. Until then, install the bundle from a local build. Content packages are also
  attached to the GitHub release because AEM projects normally consume a single `all` zip, not a
  set of library jars.
- **GitHub Packages** can host snapshots if a team wants a Maven-repository dependency before a
  Central release.

Nothing is published by a normal `mvn install`. Publishing requires the `release` profile, a GPG
key and the `central` server in `~/.m2/settings.xml`.

## Troubleshooting and logs

The console is designed to be diagnosable from the AEM error log:

- Servlet failures are logged by `io.github.rohithv16.aem.jobmanager.api`.
- Job action failures are logged by `...service.JobControlServiceImpl`.
- Audit write failures are logged by `...audit.AuditServiceImpl`.

For the local SDK, the log is at `crx-quickstart/logs/error.log`. During development this package
was validated against the Merkle author SDK log directory. The checks that matter are:

```bash
tail -f crx-quickstart/logs/error.log | grep -i aem.jobmanager
grep -i "Unable to write audit\|Unable to obtain the audit" crx-quickstart/logs/error.log
grep -i "JSC_PARSE_ERROR\|GCCScriptProcessor" crx-quickstart/logs/error.log
```

A `JSC_PARSE_ERROR` for `jobmanager-dashboard/js/app.js` means the AEM GCC minifier cannot parse
the modern bundle. The client library sets `jsProcessor="[min:none]"`; keep that setting when
upgrading the frontend toolchain.

## Documentation

Start with the [documentation index](docs/README.md), then:

- **Building and contributing** — [Development setup](docs/development.md),
  [CONTRIBUTING](CONTRIBUTING.md), [Testing](docs/testing.md)
- **Recipes** — [Add an API endpoint](docs/adding-an-api-endpoint.md),
  [Add a service](docs/adding-a-service.md)
- [Architecture](docs/architecture.md), [modules](docs/modules.md) and the
  [editable diagram](docs/diagrams/architecture.drawio)
- [HTTP API](docs/api.md) and [library consumers](docs/library-consumers.md)
- [Permissions and roles](docs/permissions.md)
- [Console state](docs/console-state.md) — what lives in the URL (`?job=`) and what lives in `localStorage`
- [Frontend](docs/frontend.md), [motion](docs/motion.md)
- [Phase log format](docs/phase-log-format.md) — how a job reports stages and what the console renders
- [Operations, build and logs](docs/operations.md)
- [Vendor mapping](docs/vendor.md)
- [Release and Maven Central](docs/release.md), [release readiness](docs/release-readiness.md)
- [CHANGELOG](CHANGELOG.md) — per-feature detail behind each release

`docs/plans/` and `docs/reviews/` are append-only history, not current documentation.

## License

Apache License 2.0. See [LICENSE](LICENSE).
