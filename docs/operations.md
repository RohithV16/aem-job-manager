# Operations

## Toolchain

| Component | Version |
| --- | --- |
| Java | 25 (`.cloudmanager/java-version` = `25`) |
| Maven | 3.9+ |
| AEM SDK | 2026.10+ (Java 21 runtime by default) |
| Node (frontend only) | 22.14+ |
| React | 19 |
| Vite | 6 |

`maven.compiler.release` is `21` by default: the build uses the Java 25 toolchain but emits Java 21
bytecode so the bundle installs on the AEM SDK and on environments that have not opted into the
Java 25 runtime. Use the `java25` profile to emit Java 25 bytecode when every target environment is
on Java 25:

```bash
mvn clean install -Pjava25
```

The `java21` profile is kept as an explicit alias for the default. The local AEM SDK on this
machine runs Java 21; a Java 25 bundle fails to resolve with `osgi.ee ... version=25`. That is why
the shipped artifact stays on Java 21 bytecode even when it is built with JDK 25.

Java 25 is supported by AEM Cloud Service builds and runtime as of the 2026.11 release. The runtime
opt-in is controlled by the `.cloudmanager/java-version` file in the pipeline branch; the SDK must
be release 28386 or later.

## Build

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@25
mvn clean install
```

What happens:

1. `ui.frontend` runs `npm ci` and `vite build`.
2. The built `js/app.js` and `css/app.css` are copied to
   `ui.apps/.../clientlibs/jobmanager-dashboard`.
3. `core` compiles the bundle with bnd metadata.
4. `ui.apps` and `ui.config` are packaged.
5. `all` embeds everything into `all/target/aem-job-manager.all-<version>.zip`.

The Maven build uses `frontend-maven-plugin`; it downloads its own Node. `npm ci` runs from the
lockfile, so the frontend is reproducible without a global Node install.

## Local deployment

```bash
# whole package
mvn clean install -PautoInstallSinglePackage

# only the bundle
mvn clean install -PautoInstallBundle

# only a content package
mvn clean install -pl ui.apps -PautoInstallPackage
```

The default target is `http://localhost:4502`, user `admin`. Override with `-Daem.host=...` and
`-Daem.port=...`. Never commit local credentials.

Manual upload:

```bash
curl -u admin:admin \
  -F file=@all/target/aem-job-manager.all-1.0.0-SNAPSHOT.zip \
  -F name=aem-job-manager.all.zip \
  -F force=true -F install=true \
  http://localhost:4502/crx/packmgr/service.jsp
```

## Post-install checks

```bash
# authenticated session required
curl -u admin:admin http://localhost:4502/bin/aem-job-manager/health
curl -u admin:admin http://localhost:4502/bin/aem-job-manager/meta

# page and client library
curl -o /dev/null -w '%{http_code}\n' -u admin:admin \
  http://localhost:4502/apps/aem-job-manager/content/dashboard.html
```

Expected:

- `/health` returns `status: UP`, a real `instanceId`, and `jobManagerAvailable: true`.
- `/meta` returns your role, topics and capabilities.
- The page returns `200` and includes `aem.jobmanager.dashboard` in the head.
- The Tools entry is at `/apps/cq/core/content/nav/tools/general/aem-job-manager`.

The package does **not** create user membership. Add test users to the groups before opening the
page as a non-admin.

## Logs

The author SDK writes to `crx-quickstart/logs/error.log`. The package logs under these loggers:

| Logger | What it tells you |
| --- | --- |
| `io.github.rohithv16.aem.jobmanager.api` | Servlet errors, request failures |
| `...service.JobQueryServiceImpl` | JobManager query failures |
| `...service.JobControlServiceImpl` | Stop/retry/remove/requeue failures |
| `...audit.AuditServiceImpl` | Audit store and service-resolver failures |
| `...service.MetricsServiceImpl` | Metric snapshot failures |
| `...service.VendorRegistry` | OAG health failures (no secrets) |

Useful commands:

```bash
LOG=crx-quickstart/logs/error.log

grep -i "aem.jobmanager" "$LOG" | tail -50
grep -i "Unable to write audit\|Unable to obtain the audit" "$LOG"
grep -i "JSC_PARSE_ERROR\|GCCScriptProcessor" "$LOG"
grep -i "Audit retention" "$LOG"
```

### Known log messages

**`Unable to write audit event VIEW` with `No readable ancestor for /var/aem-job-manager/...`**

The service user cannot read the parent path. The audit writer walks up to the nearest existing
readable ancestor, so this should not occur after the repoinit ACLs are applied. Re-run the
`ui.config` package or check that `/var/aem-job-manager` exists and is readable by
`aem-job-manager-service`.

**`Unable to create node at /var/aem-job-manager/audit/<year>`**

The service user lacks `jcr:nodeTypeManagement`. The repoinit script grants it; reinstall
`ui.config` if the ACL was created before that grant was added.

**`JSC_PARSE_ERROR` / `GCCScriptProcessor ... 1 error(s)`**

AEM's GCC minifier cannot parse the modern React bundle. The client library sets
`jsProcessor="[min:none]"`. Do not remove it unless you also add a compatible transpile step.

**`Operating on out-of-the-box jobs` / `FORBIDDEN`**

Expected when `allowOotbOperations=false`. Either configure your application topic prefixes, or
explicitly enable OOTB operations.

**Bundle stays in `Installed` state after a package install**

The Sling installer can skip an unchanged bundle version. Restart the bundle from the Felix console
or install the bundle directly (`mvn -pl core org.apache.sling:sling-maven-plugin:install`). In a
real release the version changes, so this is a local-SDK iteration issue, not a production path.

**The job list is empty and no detail opens**

The list endpoint only returns `ACTIVE` and `QUEUED` jobs plus whatever history the Sling
`JobManager` retains. Finished jobs are not a history database. Check the same query directly:

```bash
curl -u admin:admin \
  'http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json?scope=all&limit=10'
```

If `pagination.available` is `0`, there are no jobs on that instance; the console has nothing to
open. If the list returns a job but the drawer fails, request its detail exporter directly:

```bash
curl -u admin:admin \
  'http://localhost:4502/apps/aem-job-manager/content/dashboard/jcr:content/api/detail.model.json?id=<job-id>'
```

A `400 Invalid recursion selector value 'model'` means the Sling Models exporter is not registered
in the bundle; check that the bundle has a `Sling-Model-Classes` manifest header and that the
`aem-job-manager/components/api/list` and `/detail` resources are installed. A `404` with
`NOT_FOUND` means the job is no longer in the JobManager.

**`Job Manager` does not appear under Tools**

The nav entry is installed with two filters: `update_properties` on
`/apps/cq/core/content/nav/tools/general` and a child filter for
`/apps/cq/core/content/nav/tools/general/aem-job-manager`. The `update_properties` mode is what
keeps the existing General entries (Workflow, Tagging, Templates and so on) intact. Do not replace
it with a plain filter root or the overlay will hide the platform entries.

**`The audit trail requires the administrator role`**

Expected for viewers and operators. Add the user to `aem-job-manager-admins`.

## Performance

- `maxQueryLimit` bounds the number of jobs fetched per topic query.
- `queryCacheSeconds` (default 3) collapses auto-refresh bursts.
- `statsCacheSeconds` (default 5) does the same for metrics.
- The UI virtualizes the table, so a 500-row page does not create 500 DOM nodes.
- The table auto-refreshes every 5 seconds only while active/queued jobs exist; otherwise 20
  seconds; it pauses when the tab is hidden.
- Audit reads are capped at 5000 records and 90 days per query.

For a busy author, start with `defaultLimit=100`, `maxLimit=500`, `queryCacheSeconds=5`. Increase
only after checking heap and response time.

## Freeze procedure

1. Set **Read-only mode** to `true` in the OSGi config.
2. Confirm `/meta` returns `"readOnlyMode": true` and all write capabilities are `false`.
3. Support can still inspect jobs, vendors and (as admin) the audit trail.
4. Revert after the freeze; no restart is required.

## Cloud Manager

- Add `aem-job-manager.all` as the deployable package in the `all` module, or upload the release zip
  through the pipeline's package step.
- Keep `.cloudmanager/java-version` at `25` on the pipeline branch.
- Put OAG credential names in the Cloud Manager environment variables for the author environment.
- The `ui.config` package is author-only (`config.author`); publish does not need the console.
- The service user and groups are created by repoinit on install. Grant membership through your
  own config/repoinit, not through this package.

## Uninstall

Removing the package removes the bundle, the dashboard page and the OSGi configs. It does **not**
remove `/var/aem-job-manager` or the created groups/service user (they are repository state). Remove
them manually if required:

```text
/var/aem-job-manager
/home/groups/.../aem-job-manager-viewers
/home/groups/.../aem-job-manager-operators
/home/groups/.../aem-job-manager-admins
/home/users/system/aem-job-manager
```

Audit records are evidence; archive them before deleting the store.
