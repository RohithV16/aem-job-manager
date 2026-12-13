#!/usr/bin/env bash
# Local SonarQube analysis, wired so the numbers are reproducible.
#
# Why a script: SonarQube treats this repository as a MULTI-MODULE project (it finds the Maven
# modules). Coverage report paths set in sonar-project.properties are resolved relative to each
# module's own directory, so `core/target/site/jacoco/jacoco.xml` becomes `core/core/target/...`
# and the report is silently skipped — the dashboard then reports a much lower percentage with no
# error. Passing absolute paths on the command line is what makes the import work.
#
# Usage:  SONAR_TOKEN=<token> scripts/sonar.sh [sonar-scanner args...]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
HOST="${SONAR_HOST_URL:-http://localhost:9000}"

if [[ -z "${SONAR_TOKEN:-}" ]]; then
  echo "SONAR_TOKEN is not set — export the project analysis token first." >&2
  exit 1
fi

if ! curl -sf -m 5 "$HOST/api/system/status" | grep -q '"status":"UP"'; then
  echo "SonarQube is not answering at $HOST — start it, then re-run." >&2
  exit 1
fi

# Coverage must exist before scanning: JaCoCo comes from `mvn verify`, lcov from vitest.
[[ -f "$ROOT/core/target/site/jacoco/jacoco.xml" ]] || {
  echo "No JaCoCo report. Run: mvn -o -B -ntp -pl core verify" >&2
  exit 1
}
[[ -f "$ROOT/ui.frontend/coverage/lcov.info" ]] || {
  echo "No lcov report. Run: (cd ui.frontend && npx vitest run --coverage)" >&2
  exit 1
}

cd "$ROOT"
# -Dsonar.scm.disabled: this clone can be a partial clone (promisor), and jgit then fails with
# MissingObjectException while computing blame. Blame only feeds new-code attribution on the
# dashboard; the analysis itself does not need it.
sonar-scanner \
  -Dsonar.host.url="$HOST" \
  -Dsonar.scm.disabled=true \
  -Dsonar.coverage.jacoco.xmlReportPaths="$ROOT/core/target/site/jacoco/jacoco.xml" \
  -Dsonar.javascript.lcov.reportPaths="$ROOT/ui.frontend/coverage/lcov.info" \
  "$@"
