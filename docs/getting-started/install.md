# Install and first-run setup

How to install the package on an AEM as a Cloud Service (or SDK) author instance, point it at your
groups and topic scope, and verify that it can see jobs. The README is the product overview; this
page is the deployment path.

```mermaid
flowchart LR
    A[Build or download<br/>all zip] --> B[Install via<br/>Package Manager / Cloud Manager]
    B --> C[Configure groups +<br/>topic prefixes in OSGi]
    C --> D{Readiness doctor<br/>on About}
    D -- FAIL --> C
    D -- PASS --> E[Dispatcher fragment<br/>copied + included first]
    E --> F[Console loads<br/>Tools → Jobs]
```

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

1. Build the package locally (`mvn clean install`) or download
   `aem-job-manager.all-<version>.zip` from GitHub Releases.
2. In AEM, open **Tools → Deployment → Packages** and upload/install the zip.
3. Open **Tools → Jobs** (`/apps/aem-job-manager/content/dashboard.html`).

`ui.config` creates the four service users and the `/var/aem-job-manager` stores. It creates **no
groups**: the role groups are yours, named in configuration (see *First-run setup*).

### Cloud Manager / Maven

The `all` module is the deployable artifact. It embeds the core bundle and the `ui.apps` and
`ui.config` packages. Add it to a pipeline as the single content package, or unpack it into an
existing `all` module with `content-package-maven-plugin` and the `aem-job-manager.all` dependency
(type `zip`).

For a project that wants the Java API only, depend on
`io.github.rohithv16:aem-job-manager.core:<version>`; it is an OSGi bundle with no compile-time
dependencies on the frontend. See [library-consumers.md](../reference/library-consumers.md).

## First-run setup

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
   **Vendor topic patterns** in the same configuration; leave them empty to run without a vendor
   (see [operations.md — Vendor mapping](../operations/operations.md#vendor-mapping)).
4. **Read-only mode is on by default**, so a fresh install cannot act on jobs. Enable writes either
   by turning read-only off deliberately, or — preferably — through an administrator's break-glass
   elevation, which is bounded, attributable and audited. Turn read-only back on for change freezes
   (see [access-control.md](../security/access-control.md)).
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

## Dispatcher fragment

The console's API is ordinary `.model.json` under the page, and the stock AEMaaCS filter set allows
that shape (`/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }`). A
dispatcher that is not told otherwise will serve job data through the CDN.

The filter fragment lives in [../dispatcher/](../dispatcher/). It is **not part of the `all` content
package** and cannot be installed from Package Manager: dispatcher configuration is pipeline code on
AEMaaCS. Copy the fragment into the dispatcher configuration and `$include` it **before**
`default_filters.any` and `filters.any`, because rules are evaluated in order and the first match
wins. See [../dispatcher/README.md](../dispatcher/README.md) for the exact order and the verification
command.

## If the table is empty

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
resources. There are 16 of them: `meta`, `health`, `stats`, `metrics`, `diagnostics`, `queue`,
`list`, `detail`, `explain`, `audit`, `attestation`, `action`, `elevation`, `quarantine`,
`scheduled`, `views` (listed with verbs in [api.md](../reference/api.md)). Reinstalling only the
core bundle leaves the UI without those resources.

## Troubleshooting and logs

The console is designed to be diagnosable from the AEM error log:

- Servlet failures are logged by `io.github.rohithv16.aem.jobmanager.api`.
- Job action failures are logged by `...service.JobControlServiceImpl`.
- Audit write failures are logged by `...audit.AuditServiceImpl`.

For the local SDK, the log is at `crx-quickstart/logs/error.log`. The checks that matter are:

```bash
tail -f crx-quickstart/logs/error.log | grep -i aem.jobmanager
grep -i "Unable to write audit\|Unable to obtain the audit" crx-quickstart/logs/error.log
grep -i "JSC_PARSE_ERROR\|GCCScriptProcessor" crx-quickstart/logs/error.log
```

A `JSC_PARSE_ERROR` for `jobmanager-dashboard/js/app.js` means the AEM GCC minifier cannot parse
the modern bundle. The client library sets `jsProcessor="[min:none]"`; keep that setting when
upgrading the frontend toolchain.

See [operations.md](../operations/operations.md) for the full build, deployment and observability
guide.
