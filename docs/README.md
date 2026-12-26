# ![AEM Job Manager mark](./website-assets/brand/icon.svg) Documentation

AEM Job Manager is an author-tier operations console for Apache Sling jobs on AEM as a Cloud
Service. Use it to inspect jobs, stop, retry or requeue them, remove finished job history entries,
capture failures, trigger work, and review an append-only audit trail without SSH, JMX, or the Felix
console.

It is not a job scheduler and does not replace AEM's Sling JobManager. It is **author-only** — not
a publish or CDN-facing tool — and writes are off by default. Start with the
[install and first-run setup](./getting-started/install.md), then configure roles, topic scope and
safety in [configuration](./getting-started/configuration.md).


## Start here

- [install.md](./getting-started/install.md) — install the `all` package and the first-run checklist.
- [configuration.md](./getting-started/configuration.md) — every OSGi key with its shipped default and
  when to change it: role group lists, topic scope, write policy, environment identity, retention,
  notifications and tuning/storage limits, plus impersonation behavior and the fixed internal
  defaults.
- [console.md](./getting-started/console.md) — console tour, keyboard shortcuts, job popup and full
  page, requeue and retrigger flows, saved views, pins, exports, Parked redrive, `PhaseLog` job
  details and logs, and the Audit, About and Admin pages.

## Configuration and operations

- [operations.md](./operations/operations.md) — post-install checks, topology, scheduling, health,
  logs, performance, Cloud Manager notes, ownership profiles, runtime stores, freeze, upgrade cleanup
  and uninstall.
- [notifications.md](./operations/notifications.md) — outbound failure, operation and success-digest
  notifications across email, Slack and Teams.
- [dispatcher/README.md](./dispatcher/README.md) — defense-in-depth deny fragment to include last
  (after stock filters and all project allow rules), and how to verify the API is not exposed
  through a Dispatcher or CDN.

## Architecture and security

- [architecture.md](./architecture/architecture.md) — how the React console, Sling Models
  exporters, resource-type servlets (writes, exports and some reads) and split service users fit
  together.
- [modules.md](./architecture/modules.md) — which modules end up inside the deployed package and
  which are build-time only.
- [frontend.md](./architecture/frontend.md) — React console layout, hooks, console state, shared views
  and styling rules.
- [phase-log-format.md](./architecture/phase-log-format.md) — the progress-log grammar the console
  renders as phase cards and other bundles can write and parse via `PhaseLog`.
- [diagrams/](./diagrams/) — editable `.drawio` diagrams (with PNG/SVG exports and
  `build_diagrams.py`) referenced across the architecture and security docs.
- [access-control.md](./security/access-control.md) — roles, configured group lists, service-user
  split, repoinit ACLs, read-only mode and impersonation.
- [topic-scoped-permissions.md](./security/topic-scoped-permissions.md) — restricting non-admin
  roles (operators and viewers) to topic prefixes through `topicOperatorGroups`.
- [break-glass-elevation.md](./security/break-glass-elevation.md) — time-boxed, per-admin write
  windows with a reason and optional ticket pattern.
- [audit-trail.md](./security/audit-trail.md) — the append-only store, NDJSON SIEM sink, retention,
  querying and failure semantics.
- [property-redaction.md](./security/property-redaction.md) — sensitive-name rules, the built-in
  credential floor, nested values and redaction limits.
- [SECURITY.md](../SECURITY.md) — supported versions, vulnerability reporting, and security scope.

## Reference

- [api.md](./reference/api.md) — every endpoint: parameters, status codes, error codes, paging
  cursors and the `allowedActions` contract.
- [library-consumers.md](./reference/library-consumers.md) — how another bundle depends on
  `io.github.rohithv16:aem-job-manager.core` from Maven Central (which can lag GitHub Releases) and
  uses the supported `api` package (`PhaseLog`, `ApiResources`). See
  [install.md](./getting-started/install.md#embed-in-your-aem-project) for embedding the `all`
  package in a project. Browse the artifacts on
  [Maven Central](https://central.sonatype.com/namespace/io.github.rohithv16) (all modules),
  [repo1.maven.org](https://repo1.maven.org/maven2/io/github/rohithv16/aem-job-manager.all/), or the
  [Maven Repository](https://mvnrepository.com/artifact/io.github.rohithv16/aem-job-manager) mirror.

## Contributing

- [CONTRIBUTING.md](../CONTRIBUTING.md) — local verification commands, PR checklist, commit style,
  and coverage/contract rules.
- [development.md](./getting-started/development.md) — toolchain, module layout, build and publish
  loop, frontend workflow, test suites and the gates a pull request must pass.
- [extending.md](./contributing/extending.md) — choose a recipe for adding an API endpoint, OSGi
  service, store path, configuration key or scheduled job or listener, and the guardrails the build
  enforces.
  - [Add an API endpoint](./contributing/extending/adding-an-api-endpoint.md)
  - [Add an OSGi service](./contributing/extending/adding-an-osgi-service.md)
  - [Add a store path](./contributing/extending/adding-a-store-path.md)
  - [Add a configuration key](./contributing/extending/adding-a-configuration-key.md)
  - [Add scheduled work](./contributing/extending/scheduled-work.md)
  - [Extending reference and guardrails](./contributing/extending/reference.md)
- [testing.md](./contributing/testing.md) — which test layer proves what and how the harnesses are
  wired.
- [release.md](./contributing/release.md) — operator runbook for cutting a stable release or beta
  prerelease, and rolling back.
- [release-reference.md](./contributing/release-reference.md) — distribution channels, workflow
  internals, Maven Central, checksums, release gate and readiness limits.
- [roadmap.md](./contributing/roadmap.md) — idea catalog and remaining backlog; nothing there is a
  commitment.

## Conventions

**One document per concern.** A doc owns a question and answers it completely; when two docs touch the
same topic, one links to the other instead of restating it.

**Code is the source of truth.** Docs describe what the code does today. When the two disagree, fix
the doc (or the code) in the same change.

**Links are relative.** Cross-document links use `./name.md`, `./folder/name.md` or `../folder/name.md`.

**History lives in git.** [`CHANGELOG.md`](../CHANGELOG.md) and pull-request history carry the
record; [`release-drills/`](./release-drills/) holds dated rollback-drill transcripts.

**Assets and machine-readable output.** Brand assets live in
[`website-assets/brand/`](./website-assets/brand/) (see its
[README](./website-assets/brand/README.md)); console screenshots and videos live in
[`website-assets/console/`](./website-assets/console/) (see its
[README](./website-assets/console/README.md) for the media inventory and capture style). The
published docs site also generates `/llms.txt`, `/llms-full.txt` and per-page Markdown links (under
`/raw/docs/`).
