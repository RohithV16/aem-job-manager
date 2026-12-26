---
description: Run the full PR readiness workflow covering tests, docs, local deploy/browser check, local Sonar, subagent review, final gates, push, opening the PR, and watching CI/Sonar checks.
---

Run the PR readiness workflow for the current changes in this repository, step by step. Do not skip a step and do not report a step as passing without command output or browser evidence. If the command was invoked with extra instructions below, treat them as PR title/scope constraints.

Use this checklist in your response and update it as you go:

1. **Preflight and scope**
   - Read `AGENTS.md` and `CONTRIBUTING.md`.
   - Inspect the full working tree against the base branch:
     - `git status --short`
     - `git diff --stat main`
     - `git diff --name-status main`
     - `git branch --show-current`
     - `git log --oneline -5`
   - Confirm there are actual changes to ship. If the tree is empty, stop and say so.
   - Check `gh auth status` and `git remote -v`. If GitHub CLI auth is missing, report it clearly; still finish local preparation if useful, but do not claim a PR was created.
   - Check for secrets, credentials, `.env`, temporary files, `playwright-report/`, `test-results/`, `coverage/`, `target/`, or other accidental artifacts. Never stage or commit secrets.
   - If currently on `main`/detached HEAD, create a descriptive feature/fix branch before committing (follow existing branch naming if any).

2. **Tests updated and verified**
   - Read the diff and map every behavior change or bug fix to tests at the right layer:
     - Java unit / servlet / AEM Mock tests under `core/src/test/java`
     - Vitest tests under `ui.frontend/src/test`
     - Hermetic Playwright tests under `ui.frontend/e2e/mock` for UI/layout/keyboard/accessibility changes
     - DTO contract fixture `core/src/test/resources/contract/dto-contract.json` when a model shape changes
   - Apply repository rules from `CONTRIBUTING.md`:
     - Every behavior change needs a test that would fail without it.
     - Do not skip tests, lower coverage floors, add Sonar exclusions/ignores, or suppress warnings just to pass.
     - Update generated client assets through the build, never by hand.
   - Add/update missing tests now (this command is the PR-readiness point where tests and docs should be updated).
   - Run targeted tests first, then the full gates:
     - `mvn -B -ntp clean verify`
     - If frontend `npm audit` cannot reach the registry in this environment, use `mvn -B -ntp clean install -Dnpm.audit.skip=true` and explicitly disclose the audit skip; do not hide it.
     - `cd ui.frontend && npm run typecheck && npm run test:coverage`
     - For UI/e2e-touching changes: `cd ui.frontend && npm run e2e:mock`
     - For script changes: `bash -n scripts/*.sh`, `python3 -m py_compile scripts/*.py`, `node --check site/scripts/*.mjs`, `bash scripts/test-install-job-manager-package.sh`, `python3 scripts/test_next_version.py` as applicable.
   - Fix all failures and rerun affected checks before continuing.

3. **Docs and changelog updated**
   - Determine required updates from the diff and `CONTRIBUTING.md`:
     - Add/update `CHANGELOG.md` under `## Unreleased` for behavior, fixes, endpoints, config keys, or compatibility changes.
     - Update relevant `docs/` pages for API, security/access control, configuration, operations, architecture, or frontend behavior. Update diagrams when the architecture/shape changes (and regenerate/export with `docs/diagrams/build_diagrams.py` / `drawio`).
     - Update `site/` docs/routes only through the prescribed sync/build flow; never hand-edit generated copies when a generator exists.
     - Keep code comments aligned with new terminology/behavior and preserve domain wording.
   - If docs changed, verify the site:
     - `SITE_BASE=/aem-job-manager/ SITE_URL=https://rohithv16.github.io node site/scripts/sync-docs.mjs`
     - `cd site && SITE_BASE=/aem-job-manager/ SITE_URL=https://rohithv16.github.io npm run build`
     - `SITE_BASE=/aem-job-manager/ node site/scripts/check-site-quality.mjs`
     - `SITE_BASE=/aem-job-manager/ node site/scripts/check-links.mjs`
   - Report any documentation gap you could not resolve.

4. **Deploy and verify locally**
   - Deploy the package to the local AEM SDK:
     - `./scripts/deploy-local.sh`
   - Verify the deployed console/API using the browser tools at `http://localhost:4502/apps/aem-job-manager/content/dashboard.html`:
     - Reload with cache bypass, check the changed flow visually/functionally, check DevTools console for app errors and failed network requests.
     - Verify relevant APIs/UI states, navigation, labels, and edge/empty/error states where applicable.
     - Clean up any test records, views, elevation grants, or browser state you created.
   - If local AEM is unavailable, say exactly what was not run. Do not claim browser verification without evidence.
   - Run relevant smoke/API checks if the change is backend-only.

5. **Local Sonar check**
   - Run the full local Sonar gate:
     - `bash scripts/sonar-local.sh --no-start`
     - If SonarQube is not running, run `bash scripts/sonar-local.sh` (or set `SONAR_HOME` if needed) instead of skipping.
   - This must run Java tests, frontend typecheck/coverage, upload the analysis, wait for the compute-engine task, report the current results, and exit `0` with **0 open issues**.
   - Do not use `--no-tests` as the final PR check. If Sonar reports findings, fix the real cause; do not add suppressions/exclusions/lowered gates to hide them.
   - Record the Scanner/analysis output and issue count for the PR evidence.

6. **Independent subagent review loop**
   - Use the `subagent` tool with the `general` subagent to perform a read-only review of the complete diff against `main` (include untracked new files in the scope you describe).
   - Tell the subagent explicitly: **do not modify files**; review only and return findings ordered by severity covering:
     - correctness and regressions
     - security/secret handling and fail-closed behavior
     - missing or weak tests
     - documentation/changelog gaps
     - unintended generated/generated-adjacent edits
     - Sonar/lint/accessibility risks
   - Give it the task summary, changed-file list, previous review findings/resolutions, and the checks already run.
   - Wait for its review. If it returns **any actionable finding**:
     1. Fix every valid issue (or document why a finding is rejected),
     2. add or update tests for the fix,
     3. rerun the affected checks,
     4. **start a fresh subagent review again** on the updated diff, telling the new reviewer what changed since the previous review,
     5. repeat this review → fix → test → re-review loop until a fresh review returns **no unresolved actionable findings**.
   - Never proceed to final verification or commit while any review finding is unresolved. Record the number of review rounds and the final clean result for the PR description.

7. **Final local verification (after a clean review round)**
   - Only start this step after the latest fresh subagent review is clean.
   - Run `git diff --check`.
   - Rerun the complete required gates after the final edit, not before the review:
     - full Maven gate (and frontend typecheck/test:coverage)
     - e2e mock if UI/e2e-touching
     - site build/checks if docs changed
     - `bash scripts/sonar-local.sh --no-start` -> exit `0`, 0 open issues
     - local deploy + browser verification if app/UI/API changed
   - Inspect `git status --short` and `git diff --cached` / `git diff main`; stage only intended files. Do not include temporary artifacts or unrelated user work.

8. **Commit, push, and open the PR**
   - Follow commit style in `CONTRIBUTING.md`: conventional prefix (`feat`, `fix`, `refactor`, `test`, `ci`, `docs`, `chore`), optional scope, lowercase sentence. Keep coherent changes together; split clearly unrelated changes if needed.
   - Commit intended files, then push the branch (`git push -u origin HEAD`; use `--force-with-lease` only if updating an existing PR branch and confirm it is safe).
   - Read `.github/pull_request_template.md` and fill in every required section with:
     - what changed and why
     - affected behavior/API/UI
     - exact test/gate commands and results (Java tests, frontend coverage, site checks, local Sonar ncloc/issue count)
     - subagent review summary and resolutions
     - browser verification details and any screenshots/evidence
     - docs/changelog updates
     - what was not verified (if anything)
   - Create the PR against `main` with `gh pr create` (use a body file generated from the template if helpful, then remove the temp file from the repo; ensure it is not committed). If a PR already exists for the branch, update it with `gh pr edit` instead.
   - Report the PR URL.

9. **Final PR and CI/Sonar checks**
   - Watch the PR checks to completion:
     - `gh pr checks --watch`
     - or `gh pr checks <pr-number>`
   - Inspect `gh pr view --json statusCheckRollup` for every check's name, conclusion, and URL.
   - Required checks include the PR quality gate/SonarCloud analysis and the hermetic E2E workflow (`e2e-mock`) plus any required checks configured on the repo. If a check fails:
     - inspect the failing job logs (`gh run view --log-failed <run-id>`),
     - fix the cause locally,
     - rerun the relevant local checks (including local Sonar if code changed),
     - commit/push the fix, and watch checks again.
   - Do not report success while checks are pending or failing. Do not merge the PR unless explicitly asked.

10. **Final report**
    - Provide a concise step-by-step report with:
      - branch and PR URL
      - files changed and behavior summary
      - exact gate results (Maven test count, frontend test/coverage, E2E/site results if run)
      - local Sonar result (exit code, issues, ncloc where relevant)
      - subagent review findings and how each was resolved
      - browser verification performed and any limitations
      - final live CI/Sonar check table with conclusions and URLs
