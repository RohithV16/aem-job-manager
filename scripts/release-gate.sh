#!/usr/bin/env bash
# The three-stage release gate. Each stage is a separate command and a separate exit code;
# `--stage all` stops at the first failure. Nothing here publishes anywhere by default: the publish
# Stage writes an unsigned manifest and stops unless AJM_PUBLISH=1 (a human/CI decision),
# in which case it also runs `mvn -B -ntp -Prelease deploy` to upload the artifacts.
#
#   scripts/release-gate.sh                    # same as --stage all
#   scripts/release-gate.sh --stage build     # offline verify: compile, tests, coverage ratchet, analyzer
#   scripts/release-gate.sh --stage verify    # SPA typecheck, Vitest coverage, quarantine list, DTO contract
#   Scripts/release-gate.sh --stage publish   # version check,  manifest, optional deploy
#   scripts/release-gate.sh --stage all
#
# Outputs land in target/release-gate/<stage>.log and target/release-gate/status.json.
# Single-stage runs append to stages.jsonl; only --stage all resets it.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
# Derive JAVA_HOME/Node from PATH (portable across macOS and Linux). Override with JAVA_HOME or
# NODE_HOME when a specific installation is wanted; no hardcoded Homebrew paths.
if [ -z "${JAVA_HOME:-}" ]; then
  if command -v /usr/libexec/java_home >/dev/null 2>&1; then
    JAVA_HOME="$(/usr/libexec/java_home 2>/dev/null || true)"
  fi
  if [ -z "${JAVA_HOME:-}" ] && command -v javac >/dev/null 2>&1; then
    JAVAC_REAL="$(python3 -c 'import os,sys; print(os.path.realpath(sys.argv[1]))' "$(command -v javac)")"
    JAVA_HOME="$(cd "$(dirname "$JAVAC_REAL")/.." && pwd)"
  fi
  [ -n "${JAVA_HOME:-}" ] && export JAVA_HOME
fi
if [ -n "${NODE_HOME:-}" ]; then
  export PATH="$NODE_HOME/bin:$PATH"
fi

sha256_cmd() {
  if command -v sha256sum >/dev/null 2>&1; then printf 'sha256sum';
  else printf 'shasum -a 256'; fi
}

STAGE="all"
while [ $# -gt 0 ]; do
  case "$1" in
    --stage) STAGE="${2:?--stage needs a value}"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2;;
  esac
done
case "$STAGE" in
  build|verify|publish|all) ;;
  *) echo "unknown stage '$STAGE' (build|verify|publish|all)" >&2; exit 2;;
esac

OUT="$ROOT/target/release-gate"
mkdir -p "$OUT"
STATUS="$OUT/status.json"
if [ "$STAGE" = "all" ]; then
  : > "$OUT/stages.jsonl"
else
  touch "$OUT/stages.jsonl"
fi

log() { printf '[%s] %s\n' "$(date -u +%H:%M:%SZ)" "$*"; }

# Write status.json even when a stage fails (set -e would otherwise exit before the summary).
write_status() {
  local code=$?
  trap - EXIT
  python3 - "$OUT/stages.jsonl" "$STATUS" <<'PY' || true
import json, sys
rows = []
try:
    with open(sys.argv[1]) as handle:
        rows = [json.loads(line) for line in handle if line.strip()]
except OSError:
    rows = []
json.dump({"stages": rows, "ok": bool(rows) and all(r.get("status") == "PASS" for r in rows)},
          open(sys.argv[2], "w"), indent=2)
PY
  log "status written to $STATUS"
  exit "$code"
}
trap write_status EXIT

run_stage() {
  local name="$1"; shift
  local logfile="$OUT/$name.log"
  log "stage $name: $*"
  local sha
  sha="$(git rev-parse HEAD 2>/dev/null || echo unknown)"
  if "$@" >"$logfile" 2>&1; then
    printf '{"stage":"%s","status":"PASS","log":"%s","sha":"%s","at":"%s"}\n' \
      "$name" "$logfile" "$sha" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" >> "$OUT/stages.jsonl"
    log "stage $name: PASS"
    return 0
  fi
  printf '{"stage":"%s","status":"FAIL","log":"%s","sha":"%s","at":"%s"}\n' \
    "$name" "$logfile" "$sha" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" >> "$OUT/stages.jsonl"
  log "stage $name: FAIL (see $logfile)"
  return 1
}

stage_build() {
  # `verify` is what CI and the release workflow run: it adds the aemanalyser project-analyse goal
  # (and the frontend test bindings) on top of the JaCoCo ratchet bound to package.
  # Explicit `|| return 1` because run_stage calls this function in an `if` condition, where bash
  # disables `set -e` for the whole function body.
  mvn -o -B -ntp clean verify || return 1
  # aemanalyser (project-analyse) runs inside `verify` and writes its summary to build.log.
  # Widen the strict check to the outdated-SDK warning emitted against newer AEM runtimes
  # (aem.sdk.api is intentionally pinned to the 2026.3 compile floor). Set
  # AJM_ALLOW_OUTDATED_SDK=1 only with an explicit, documented decision to build against that floor.
  if grep -E 'Finished analyzing.*[1-9][0-9]* warnings|Project is configured with outdated SDK version' \
      "$OUT/build.log" >/dev/null 2>&1; then
    if grep -q 'Project is configured with outdated SDK version' "$OUT/build.log" \
        && [ "${AJM_ALLOW_OUTDATED_SDK:-0}" = "1" ]; then
      echo "aemanalyser outdated-SDK warning accepted via AJM_ALLOW_OUTDATED_SDK=1" >&2
    else
      echo "aemanalyser reported warnings or an outdated SDK version; strict gate fails" >&2
    return 1
    fi
  fi
}

stage_verify() {
  python3 scripts/test_next_version.py || return 1
  ( cd ui.frontend && npm run typecheck && npm run test:coverage ) || return 1
  ./scripts/quarantine-list.sh || return 1
  # The DTO contract test runs in the Maven test phase; re-assert the checked-in fixture is present.
  test -f core/src/test/resources/contract/dto-contract.json || return 1
}

# publishing requires a clean tree and a recent build+verify receipt for this HEAD.
require_publish_preconditions() {
  if [ -n "$(git status --porcelain)" ]; then
    echo "refusing to publish with a dirty git tree" >&2
    return 1
  fi
  local head
  head="$(git rev-parse HEAD)"
  python3 - "$OUT/stages.jsonl" "$head" "$OUT" <<'PY' || return 1
import datetime, json, os, sys
rows_path, head, out_dir = sys.argv[1:]
rows = []
with open(rows_path) as handle:
    for line in handle:
        if line.strip():
            rows.append(json.loads(line))
now = datetime.datetime.now(datetime.timezone.utc)
for stage in ("build", "verify"):
    matches = [r for r in rows if r.get("stage") == stage and r.get("status") == "PASS"
               and r.get("sha") == head]
    if not matches:
        sys.exit(f"missing PASS receipt for stage {stage} at HEAD {head}")
    latest = datetime.datetime.fromisoformat(matches[-1]["at"].replace("Z", "+00:00"))
    if now - latest > datetime.timedelta(hours=24):
        sys.exit(f"stage {stage} receipt is older than 24 hours; re-run --stage all")
    log_path = matches[-1]["log"]
    if not os.path.isfile(log_path) or not os.path.getsize(log_path):
        sys.exit(f"stage {stage} log missing or empty: {log_path}")
PY
}

stage_publish() {
  local version
  version="$(mvn -o -B -ntp -q help:evaluate -Dexpression=project.version -DforceStdout)" || return 1
  case "$version" in
    *-SNAPSHOT)
      if [ "${AJM_PUBLISH:-0}" = "1" ]; then
        echo "refusing to publish a SNAPSHOT ($version)" >&2
        return 1
      fi
      log "SNAPSHOT ($version): manifest only, no publication"
      ;;
  esac
  local gate_dir="$OUT/publish"
  mkdir -p "$gate_dir" || return 1
  local zip jar sha_cmd
  sha_cmd="$(sha256_cmd)"
  zip="$(find all/target -maxdepth 1 -name 'aem-job-manager.all-*.zip' -print -quit)" || return 1
  jar="$(find core/target -maxdepth 1 -name 'aem-job-manager.core-*.jar' -print -quit)" || return 1
  ( cd "$ROOT" && $sha_cmd "$zip" "$jar" > "$gate_dir/SHA256SUMS" ) || return 1
  cat > "$gate_dir/release-manifest.json" <<JSON || return 1
{
  "version": "$version",
  "generatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "artifacts": [
    {"path": "$zip", "sha256": "$($sha_cmd "$zip" | cut -d' ' -f1)"},
    {"path": "$jar", "sha256": "$($sha_cmd "$jar" | cut -d' ' -f1)"}
  ],
  "gates": ["build", "verify", "publish"]
}
JSON
  if [ "${AJM_PUBLISH:-0}" = "1" ]; then
    require_publish_preconditions || return 1
    # With AJM_PUBLISH=1 this stage performs the upload: `mvn -Prelease deploy` signs and stages on
    # Maven Central (and publishes the reactor artifacts). Without it, only the manifest is written.
    ( cd "$ROOT" && mvn -B -ntp -Prelease deploy ) || return 1
  fi
}

case "$STAGE" in
  build)   run_stage build stage_build ;;
  verify)  run_stage verify stage_verify ;;
  publish) run_stage publish stage_publish ;;
  all)
    run_stage build stage_build
    run_stage verify stage_verify
    run_stage publish stage_publish
    ;;
esac
