# AEM Job Manager

This is an AEM as a Cloud Service project using the Java stack.

It is built locally using Maven and can be tested against a local Quickstart

## Build
The project uses Maven as the build tool. The following commands are commonly used:

- full build: `mvn clean install`
- build and deploy to local AEM SDK: `mvn clean install -PautoInstallSinglePackage`
- build and deploy a single OSGi bundle: `mvn clean install -pl <module> -PautoInstallBundle`
- clean local deployment of the current working tree: `./scripts/deploy-local.sh`

## Local deploy script
Use `./scripts/deploy-local.sh` when deploying local changes to a local AEM SDK instance
(`http://localhost:4502`, `admin:admin` by default). Same-version `SNAPSHOT` builds are often skipped
by Sling's installer when the old node already exists, so this script first removes the existing
AEM Job Manager package records (`/etc/packages/io.github.rohithv16`), installed bundle jars,
console content, OSGi configuration files and embedded UI packages under
`/apps/aem-job-manager` and `/apps/aem-job-manager-packages`. It then builds the local `all`
package, uploads and installs it, and verifies the matching core bundle is `Active` and the
dashboard responds. Runtime data under `/var/aem-job-manager` and `/conf/aem-job-manager` is kept.

Options: `-p` / `--port PORT`, `--host HOST`, `--skip-build` (reuse the existing `all/target` package),
`--with-tests` (run Maven without `-DskipTests`), `--offline` (Maven `-o`), `-h` / `--help`.
Environment overrides: `AEM_HOST`, `AEM_PORT`, `AEM_USER`, `AEM_PASSWORD` (CLI options win over env).

Prefer this script over `mvn ... -PautoInstallSinglePackage` while iterating locally on the same
version; use the Maven `autoInstallSinglePackage` profile for the normal released-version flow.

## Workflow

When handling a feature, bug fix, or other code change:

1. Implement the change first and verify it (e.g., build and run existing tests).
2. Always Deploy to aem and check the code changes waether it is working or not either if it is an API or visual change, use the browser skills to check it.
2. Do **not** add or update test cases / documentation / changelog until the change is ready to raise a PR (or the user explicitly asks to update tests for the PR).

## Raising a PR
When the change is ready to raise a PR (or the user asks to raise a PR / invokes `/raise-pr`), follow
the project command in `.opencode/commands/raise-pr.md`:
- Update tests, `CHANGELOG.md`, docs/site pages, and diagrams as needed for the change.
- Verify with the full gates (Maven, frontend typecheck/coverage, relevant E2E/site checks), deploy
  to local AEM and verify UI/API behavior in the browser, then run `bash scripts/sonar-local.sh --no-start`
  with exit code `0` and no open Sonar issues.
- Run an independent subagent review and repeat fix → test → fresh review until no unresolved
  findings remain. Re-run final gates after the last fix before committing.
- Commit/push, open the PR using the repository template, and watch the PR CI/Sonar checks until
  they finish; do not report success while checks are pending or failing.

<!-- CODEGRAPH_START -->
## CodeGraph

In repositories indexed by CodeGraph (a `.codegraph/` directory exists at the repo root), reach for it BEFORE grep/find or reading files when you need to understand or locate code:

- **MCP tool** (when available): `codegraph_codegraph_explore` answers most code questions in one call — the relevant symbols' verbatim source plus the call paths between them, including dynamic-dispatch hops grep can't follow. Name a file or symbol in the query to read its current line-numbered source. If it's listed but deferred, load it by name via tool search.
- **Shell** (always works): `codegraph explore "<symbol names or question>"` prints the same output.

If there is no `.codegraph/` directory, skip CodeGraph entirely — indexing is the user's decision.

OpenCode puts the MCP server's key in front of each tool's name, so it lists this tool as `codegraph_codegraph_explore` where other agents list `codegraph_explore`; if the server is registered under another key, that key replaces the first `codegraph_`.
<!-- CODEGRAPH_END -->
