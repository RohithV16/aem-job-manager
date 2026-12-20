# ![AEM Job Manager mark](./website-assets/brand/icon.svg) Documentation

AEM Job Manager is an author-tier operations console for Apache Sling jobs on AEM as a Cloud
Service. Use it to inspect jobs, stop or retry them, remove history, requeue work, capture failures,
trigger work, and review an audit trail without SSH, JMX, or the Felix console.

It is not a job scheduler and does not replace AEM's Sling JobManager. It is **author-only** — not
a publish or CDN-facing tool — and writes are off by default. Start with the
[install and first-run setup](./getting-started/install.md), then configure roles, topic scope and
safety in [configuration](./getting-started/configuration.md).


## Start here

- [install.md](./getting-started/install.md) — install the `all` package and the first-run checklist.
- [configuration.md](./getting-started/configuration.md) — every OSGi key with its shipped default and
  when to change it: groups, topic scope, write policy, environment identity, retention,
  impersonation, notifications, plus the fixed internal defaults.
- [console.md](./getting-started/console.md) — console tour, keyboard shortcuts, job popup and full
  page, requeue and retrigger flows, saved views, pins, exports, Parked redrive and richer job logs.

## Configuration and operations

- [operations.md](./operations/operations.md) — post-install checks, topology, scheduling, health,
  logs, performance, freeze, upgrade cleanup and uninstall.
- [notifications.md](./operations/notifications.md) — outbound failure, operation and success-digest
  notifications across email, Slack and Teams.
- [dispatcher/README.md](./dispatcher/README.md) — the deny fragment to include after the stock
  filters, and how to verify the CDN no longer serves the API.

## Architecture and security

- [architecture.md](./architecture/architecture.md) — how the browser, exporters, write servlets and
  split service users fit together.
- [modules.md](./architecture/modules.md) — which modules end up inside the deployed package and
  which are build-time only.
- [frontend.md](./architecture/frontend.md) — React console layout, hooks, console state, shared views
  and styling rules.
- [phase-log-format.md](./architecture/phase-log-format.md) — the progress-log grammar the console
  renders as phase cards.
- [access-control.md](./security/access-control.md) — roles, configured group lists, service-user
  split, repoinit ACLs, read-only mode and impersonation.
- [topic-scoped-permissions.md](./security/topic-scoped-permissions.md) — restricting operators and
  reads to topic prefixes through `topicOperatorGroups`.
- [break-glass-elevation.md](./security/break-glass-elevation.md) — time-boxed, per-user write
  windows with a reason and optional ticket pattern.
- [audit-trail.md](./security/audit-trail.md) — the append-only store, NDJSON SIEM sink, retention,
  querying and failure semantics.
- [property-redaction.md](./security/property-redaction.md) — sensitive-name rules, the built-in
  credential floor, nested values and redaction limits.

## Reference

- [api.md](./reference/api.md) — every endpoint: parameters, status codes, error codes, paging
  cursors and the `allowedActions` contract.
- [library-consumers.md](./reference/library-consumers.md) — how another bundle depends on
  `io.github.rohithv16:aem-job-manager.core` from Maven Central and uses the exported API. Browse
  the artifacts on [Maven Repository](https://mvnrepository.com/artifact/io.github.rohithv16/aem-job-manager).

## Contributing

- [development.md](./getting-started/development.md) — toolchain, architecture, test layers and the
  gates a pull request must pass.
- [extending.md](./contributing/extending.md) — choose a recipe for adding an API endpoint, OSGi
  service, store path, configuration key or scheduled task, and the guardrails the build enforces.
  - [Add an API endpoint](./contributing/extending/adding-an-api-endpoint.md)
  - [Add an OSGi service](./contributing/extending/adding-an-osgi-service.md)
  - [Add a store path](./contributing/extending/adding-a-store-path.md)
  - [Add a configuration key](./contributing/extending/adding-a-configuration-key.md)
  - [Add scheduled work](./contributing/extending/scheduled-work.md)
  - [Extending reference and guardrails](./contributing/extending/reference.md)
- [testing.md](./contributing/testing.md) — which test layer proves what and how the harnesses are
  wired.
- [release.md](./contributing/release.md) — operator runbook for cutting a release, beta or rollback.
- [release-reference.md](./contributing/release-reference.md) — distribution channels, workflow
  internals, Maven Central, checksums, release gate and readiness limits.
- [roadmap.md](./contributing/roadmap.md) — idea catalog and remaining backlog; nothing there is a
  commitment.

## Conventions

**One document per concern.** A doc owns a question and answers it completely; when two docs touch the
same topic, one links to the other instead of restating it.

**Code is the source of truth.** Docs describe what the code does today. When the two disagree, fix
the doc (or the code) in the same change.

**Links are relative.** Cross-document links use `./name.md` or `../folder/name.md`.

**History lives in git.** `CHANGELOG.md` and the pull-request history carry the record;
`release-drills/` holds dated drill transcripts; brand assets live in
[`website-assets/`](./website-assets/). Machine-readable output is available from `llms.txt` and
the per-page Markdown links in the site.
