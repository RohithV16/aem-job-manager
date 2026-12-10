# AEM Job Manager

An operations console for Apache Sling jobs on AEM as a Cloud Service. It turns the read-only
M&G jobs dashboard into a permission-aware control surface: inspect jobs, stop or retry them,
remove history, requeue work, track vendor SLAs and review an audit trail.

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

| Area | Capability |
| --- | --- |
| Jobs | Live list, status/topic/scope filters, search, sort, URL-persisted state, adaptive refresh |
| Detail | Phases, progress log, properties, queue, retry count, timing, result message |
| Actions | Stop, retry, remove history, requeue (clone) with confirmation and required reason |
| Permissions | Viewer / operator / administrator groups, read-only freeze switch, per-action flags |
| Audit | Append-only JCR audit trail, filters, CSV export, retention task, admin purge |
| Vendors | Topic-to-vendor mapping, ownership, SLA, OAG health checks, credential-presence checks |
| Metrics | Lightweight snapshots, 24-hour trends, topic statistics |
| API | JSON over `/bin/aem-job-manager/*`; ETags, cursor pagination, bounded queries |
| Packaging | One `all` content package, installable from Package Manager, Cloud Manager or Maven |

The UI is deliberately a **console**, not a marketing dashboard: flat surfaces, one accent colour,
tabular numbers, 13 px type, a full-width data table and a detail drawer.

## Requirements

- AEM as a Cloud Service, or AEM SDK 2026.10+ for local development.
- Java 25 toolchain. `.cloudmanager/java-version` is `25`, so Cloud Manager builds with JDK 25.
  The bundle targets Java 21 bytecode by default so it installs on the AEM SDK and on environments
  that have not opted into the Java 25 runtime; use `-Pjava25` when every target environment is on
  Java 25.
- Maven 3.9+.
- Node 22.14+ only when building the frontend locally. The Maven build downloads its own Node.

## Install

### Package Manager

1. Download `aem-job-manager.all-<version>.zip` from GitHub Releases.
2. In AEM, open **Tools → Deployment → Packages** and upload/install the zip.
3. Open **Tools → Jobs** (`/apps/aem-job-manager/content/dashboard.html`).

`ui.config` creates the service user, the three role groups and the `/var/aem-job-manager` store.
It does **not** add anyone to those groups.

### Cloud Manager / Maven

The `all` module is the deployable artifact. It embeds the core bundle and the `ui.apps` and
`ui.config` packages. Add it to a pipeline as the single content package, or unpack it into an
existing `all` module with `content-package-maven-plugin` and the `aem-job-manager.all` dependency
(type `zip`).

For a project that wants the Java API only, depend on
`io.github.rohithv16:aem-job-manager.core:<version>`; it is an OSGi bundle with no compile-time
dependencies on the frontend.

### First-run setup

1. Add support users to `aem-job-manager-viewers`, `aem-job-manager-operators` or
   `aem-job-manager-admins` (or change the group names in **AEM Job Manager** OSGi config).
2. Set **Custom topic prefixes** to your application namespaces. The shipped default is
   `com/mandg/` and `com/prudential/`. Every other topic is treated as a platform topic.
3. Keep **Allow operations on out-of-the-box topics** off unless you explicitly want support staff
   to act on Adobe platform jobs.
4. Set **Require a reason** (default on) and **Read-only mode** during change freezes.

### If the table is empty

The list endpoint is the page's Sling Models exporter, not a `/jobs` servlet:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json?scope=all&limit=10
```

`pagination.available = 0` means the instance has no `ACTIVE`/`QUEUED` jobs and no retained
history to open. A job detail is fetched from:

```text
/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job-id>
```

The dashboard must be installed as `aem-job-manager.all` so the page has the `jcr:content/api/list`
and `/detail` resources. Reinstalling only the core bundle leaves the UI without those resources.

## Permissions

| Role | Groups | Can do |
| --- | --- | --- |
| Viewer | `aem-job-manager-viewers` | Open the console, list jobs, read details and vendors |
| Operator | `aem-job-manager-operators` | Everything a viewer can do, plus stop, retry and requeue |
| Administrator | `aem-job-manager-admins` | Everything an operator can do, plus remove history, purge audit and manage vendors |

Members of the built-in `administrators` group are always administrators.

Role checks run on the **request** resource resolver. The console never elevates the caller to the
bundle's service user for reads or writes; the service user is used only to write audit and metric
records.

See [docs/permissions.md](docs/permissions.md) for the full model and the ACLs created by repoinit.

## Vendors and OAG

Each vendor is a factory configuration of
`io.github.rohithv16.aem.jobmanager.config.VendorOagConfig`. It maps topic patterns to an owner, an
SLA and an outbound API gateway (OAG) endpoint.

Credentials are **never stored in the configuration**. A config property holds the *name* of a
Cloud Manager environment variable; the value is read at call time and never appears in the API,
the audit log or the UI. See [docs/vendors-oag.md](docs/vendors-oag.md) and the disabled
`vendor-example` configuration shipped in `ui.config`.

## API

All endpoints are below `/bin/aem-job-manager` and require an authenticated AEM session:

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/meta` | Capabilities, topics, vendors, defaults, instance identity |
| GET | `/health` | Liveness and JobManager availability |
| GET | `/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json` | Filtered, paginated job list and summary (Sling Models exporter) |
| GET | `/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=...` | Job detail, phases, progress log and properties (Sling Models exporter) |
| GET | `/stats` | Overall and per-topic statistics plus history |
| GET | `/vendors` | Vendor definitions and credential-presence flags |
| GET | `/audit` | Audit records, filters, CSV export |
| POST | `/action` | Stop / retry / remove / requeue one or more jobs |

The two job read endpoints use the existing M&G Sling Models exporter pattern
(`@Model` + `@Exporter`) rather than a path-bound `/jobs` servlet. There is no `/jobs` or `/job`
servlet in the bundle; the dashboard page owns the exporter resources under `jcr:content/api`.


Write requests must be `application/json`, carry a Granite `CSRF-Token` header, and stay under
16 KB. See [docs/api.md](docs/api.md).

## Build and test

```bash
# Java 25 toolchain
export JAVA_HOME=/opt/homebrew/opt/openjdk@25
mvn clean install

# Frontend only
cd ui.frontend
npm ci
npm run typecheck
npm test
npm run build
```

`mvn clean install` runs the frontend build, copies the client library into `ui.apps`, packages the
bundle and produces `all/target/aem-job-manager.all-<version>.zip`.

## Release and distribution

- **GitHub Releases** carry the `all` zip and the core bundle. This is the supported way to install
  the console into an AEM project or upload it manually.
- **Maven Central** carries the parent POM and the core bundle; see
  [docs/release.md](docs/release.md). Content packages are also attached to the GitHub release
  because AEM projects normally consume a single `all` zip, not a set of library jars.
- **GitHub Packages** can host snapshots if a team wants a Maven-repository dependency before a
  Central release.

Nothing is published by a normal `mvn install`. Publishing requires the `release` profile, a GPG
key and the `central` server in `~/.m2/settings.xml`.

## Troubleshooting and logs

The console is designed to be diagnosable from the AEM error log:

- Servlet failures are logged by `io.github.rohithv16.aem.jobmanager.api`.
- Job action failures are logged by `...service.JobControlServiceImpl`.
- Audit write failures are logged by `...audit.AuditServiceImpl`.
- OAG probes never log credentials; only vendor id, URL and outcome.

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

- [Architecture](docs/architecture.md) and [editable diagram](docs/diagrams/architecture.drawio)
- [Permissions and roles](docs/permissions.md)
- [Vendors and OAG](docs/vendors-oag.md)
- [HTTP API](docs/api.md)
- [Operations, build and logs](docs/operations.md)
- [Release and Maven Central](docs/release.md)

## License

Apache License 2.0. See [LICENSE](LICENSE).
