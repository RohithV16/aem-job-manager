#!/usr/bin/env bash
#
# Local SonarQube, end to end: start the server if it is down, produce the reports the scan needs,
# run the analysis, wait for processing, print the verdict. Exit 1 when the scan reports anything.
#
#   scripts/sonar-local.sh                 # start if needed, verify + test, scan, report
#   scripts/sonar-local.sh --no-tests      # scan existing reports instead of rebuilding them
#   scripts/sonar-local.sh --no-start      # require an already running server
#   scripts/sonar-local.sh --stop          # stop the server afterwards
#
# Configuration, all optional:
#   SONAR_HOME       SonarQube distribution (default: first */sonar/sonarqube-* under ~/Documents/AEM)
#   SONAR_TOKEN      analysis token (default: first line of ~/.sonar-token)
#   SONAR_HOST_URL   default http://localhost:9000
#   MAVEN_OFFLINE    default 1; set 0 for the first run on a cold ~/.m2
#
# Why this exists: the three prerequisites that made the documented command fail were never in one
# place — no lcov reporter meant the frontend report did not exist, a partial clone broke the
# scanner's git blame, and the coverage HTML was analysed as web pages.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
HOST_URL="${SONAR_HOST_URL:-http://localhost:9000}"
PROJECT_KEY="LOCAL"
MAVEN_OFFLINE="${MAVEN_OFFLINE:-1}"

START=1
TESTS=1
STOP=0

for argument in "$@"; do
  case "$argument" in
    --no-start) START=0 ;;
    --no-tests) TESTS=0 ;;
    --stop)     STOP=1 ;;
    -h|--help)  sed -n '2,22p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown option: $argument (try --help)" >&2; exit 2;;
  esac
done

die() { echo "sonar-local: $*" >&2; exit 1; }
say() { echo; echo "== $*"; }

# ── toolchain ─────────────────────────────────────────────────────────────────────────────────────
# The reactor's enforcer needs JDK 21; the wrapper below finds Homebrew's install when PATH has none.
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@21 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21
  export PATH="$JAVA_HOME/bin:$PATH"
fi

SONAR_HOME="${SONAR_HOME:-}"
if [ -z "$SONAR_HOME" ]; then
  for candidate in "$HOME"/Documents/AEM/*/sonar/sonarqube-*; do
    [ -d "$candidate" ] && SONAR_HOME="$candidate"
  done
fi
[ -n "$SONAR_HOME" ] && [ -d "$SONAR_HOME" ] \
  || die "no SonarQube distribution found — set SONAR_HOME (e.g. ~/Documents/AEM/merkle/sonar/sonarqube-*)"

TOKEN="${SONAR_TOKEN:-}"
if [ -z "$TOKEN" ] && [ -f "$HOME/.sonar-token" ]; then
  TOKEN="$(head -n 1 "$HOME/.sonar-token" | tr -d '[:space:]')"
fi
[ -n "$TOKEN" ] || die "no token — export SONAR_TOKEN or put it on line 1 of ~/.sonar-token"
# Keep the token out of `sonar-scanner -Dsonar.token` process arguments.
export SONAR_TOKEN="$TOKEN"

# Query the SonarQube API from Python: the token stays in the environment, and this avoids
# downloader-to-interpreter pipes that Scorecard's Pinned-Dependencies check treats as unpinned.
sonar_api() {
  python3 - "$HOST_URL$1" <<'PY'
import base64
import os
import sys
import urllib.request

token = base64.b64encode((os.environ["SONAR_TOKEN"] + ":").encode()).decode()
request = urllib.request.Request(sys.argv[1], headers={"Authorization": "Basic " + token})
with urllib.request.urlopen(request, timeout=10) as response:
    sys.stdout.write(response.read().decode())
PY
}

# ── server ───────────────────────────────────────────────────────────────────────────────────────
is_up() { sonar_api '/api/system/status' 2>/dev/null | grep -q '"status":"UP"'; }

if is_up; then
  say "SonarQube already up at $HOST_URL"
elif [ "$START" -eq 1 ]; then
  say "Starting SonarQube from $SONAR_HOME"
  "$SONAR_HOME/bin/macosx-universal-64/sonar.sh" start >/dev/null
  for _ in $(seq 1 60); do
    is_up && break
    sleep 5
  done
  if ! is_up; then
    tail -n 40 "$SONAR_HOME/logs/web.log" 2>/dev/null || true
    die "SonarQube did not come up in 5 minutes (see $SONAR_HOME/logs/web.log)"
  fi
  say "SonarQube up"
else
  die "SonarQube is not up at $HOST_URL and --no-start was given"
fi

# ── reports the scan consumes ────────────────────────────────────────────────────────────────────
if [ "$TESTS" -eq 1 ]; then
  say "Java: mvn verify (tests + JaCoCo report)"
  OFFLINE=""
  [ "$MAVEN_OFFLINE" = "1" ] && OFFLINE="-o"
  ( cd "$ROOT" && mvn -B -ntp $OFFLINE -pl core clean verify >/dev/null ) \
    || die "mvn verify failed — the scan would report a stale or missing JaCoCo report"

  say "Frontend: vitest --coverage (lcov)"
  ( cd "$ROOT/ui.frontend" && PATH="$PWD/node:$PATH" npx vitest run --coverage >/dev/null ) \
    || die "vitest failed — the scan would report a stale or missing lcov report"
fi

[ -f "$ROOT/core/target/site/jacoco/jacoco.xml" ] || die "core/target/site/jacoco/jacoco.xml missing (run without --no-tests)"
[ -f "$ROOT/ui.frontend/coverage/lcov.info" ]      || die "ui.frontend/coverage/lcov.info missing (run without --no-tests)"

# ── analysis ────────────────────────────────────────────────────────────────────────────────────
say "Scanning"
cd "$ROOT"
SCAN_LOG="$(mktemp "${TMPDIR:-/tmp}/ajm-sonar-scan.XXXXXX")"
set +e
sonar-scanner \
  -Dsonar.projectKey="$PROJECT_KEY" \
  -Dsonar.host.url="$HOST_URL" \
  -Dsonar.scm.disabled=true \
  -Dsonar.coverage.jacoco.xmlReportPaths="$ROOT/core/target/site/jacoco/jacoco.xml" \
  -Dsonar.javascript.lcov.reportPaths="$ROOT/ui.frontend/coverage/lcov.info" \
  2>&1 | tee "$SCAN_LOG" | grep -E "ANALYSIS SUCCESSFUL|EXECUTION (SUCCESS|FAILURE)|ERROR"
SCANNER_STATUS="${PIPESTATUS[0]}"
set -e
if [ "$SCANNER_STATUS" -ne 0 ]; then
  tail -n 40 "$SCAN_LOG" >&2
  rm -f "$SCAN_LOG"
  die "sonar-scanner failed (exit $SCANNER_STATUS)"
fi
TASK_ID="$(grep -oE 'api/ce/task\?id=[A-Za-z0-9_-]+' "$SCAN_LOG" | tail -n 1 | sed 's/.*=//' || true)"
rm -f "$SCAN_LOG"

# ── wait for the compute engine, then report ────────────────────────────────────────────────────
say "Waiting for the analysis to be processed"
if [ -n "$TASK_ID" ]; then
  task_status=""
  for _ in $(seq 1 80); do
    task_json="$(sonar_api "/api/ce/task?id=$TASK_ID" 2>/dev/null || true)"
    task_status="$(printf '%s' "$task_json" | python3 -c \
      'import json,sys; print(json.load(sys.stdin).get("task",{}).get("status",""))' \
      2>/dev/null || true)"
    case "$task_status" in
      SUCCESS) break ;;
      FAILED|CANCELED) die "Sonar analysis $TASK_ID finished with status $task_status" ;;
    esac
    sleep 3
  done
  [ "$task_status" = "SUCCESS" ] || die "Sonar analysis $TASK_ID did not finish in time"
else
  die "sonar-scanner did not report a compute-engine task id; refusing to report stale metrics"
fi

read_metric() {
  sonar_api "/api/measures/component?component=$PROJECT_KEY&metricKeys=$1" 2>/dev/null \
    | python3 -c "import json,sys; m=json.load(sys.stdin)['component'].get('measures',[]); print(m[0]['value'] if m else '?')" \
      2>/dev/null || echo "?"
}

ISSUES="$(sonar_api "/api/issues/search?componentKeys=$PROJECT_KEY&resolved=false&ps=1" 2>/dev/null \
  | python3 -c "import json,sys; print(json.load(sys.stdin)['total'])" 2>/dev/null || echo "?")"

say "Result"
printf '  issues              %s\n' "$ISSUES"
printf '  duplicated lines    %s (%s%%)\n' \
  "$(read_metric duplicated_lines)" "$(read_metric duplicated_lines_density)"
printf '  ncloc               %s\n' "$(read_metric ncloc)"
printf '  dashboard           %s/dashboard?id=%s\n' "$HOST_URL" "$PROJECT_KEY"

if [ "$STOP" -eq 1 ]; then
  say "Stopping SonarQube"
  "$SONAR_HOME/bin/macosx-universal-64/sonar.sh" stop >/dev/null || true
fi

case "$ISSUES" in
  0) echo; echo "OK — no open issues."; exit 0 ;;
  '?') echo; echo "Could not read the issue count; open the dashboard." >&2; exit 1 ;;
  *) echo; echo "$ISSUES open issue(s):" >&2
     sonar_api "/api/issues/search?componentKeys=$PROJECT_KEY&resolved=false&ps=50" 2>/dev/null \
       | python3 -c "
import json, sys
for i in json.load(sys.stdin)['issues']:
    print(f\"  {i['severity']:8} {i['rule']:16} {i['component'].split(':')[-1]}:{i['textRange']['startLine']}\")
    print(f\"           {i['message'][:120]}\")
" || true
     exit 1 ;;
esac
