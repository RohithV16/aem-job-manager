#!/usr/bin/env bash
# F8.8: the three-stage release gate. Each stage is a separate command and a separate exit code;
# `--stage all` stops at the first failure. Nothing here publishes anywhere by default: the publish
# stage writes a signed manifest and stops unless AJM_PUBLISH=1 (a human/CI decision).
#
#   scripts/release-gate.sh --stage build     # compile + tests + coverage ratchet + analyser
#   scripts/release-gate.sh --stage verify    # SPA typecheck, Vitest coverage, quarantine list, DTO contract
#   scripts/release-gate.sh --stage publish   # tag/version check, SHA-256 manifest, optional install
#   scripts/release-gate.sh --stage all
#
# Outputs land in target/release-gate/<stage>.log and target/release-gate/status.json.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@25}"
export PATH="${PATH:-/usr/bin:/bin:/usr/sbin:/sbin}"
case ":$PATH:" in *":/opt/homebrew/opt/node@24/bin:"*) ;; *) export PATH="/opt/homebrew/opt/node@24/bin:$PATH" ;; esac

STAGE="all"
while [ $# -gt 0 ]; do
  case "$1" in
    --stage) STAGE="${2:?--stage needs a value}"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

OUT="$ROOT/target/release-gate"
mkdir -p "$OUT"
STATUS="$OUT/status.json"
: > "$OUT/stages.jsonl"

log() { printf '[%s] %s\n' "$(date -u +%H:%M:%SZ)" "$*"; }

run_stage() {
  local name="$1"; shift
  local logfile="$OUT/$name.log"
  log "stage $name: $*"
  if "$@" >"$logfile" 2>&1; then
    printf '{"stage":"%s","status":"PASS","log":"%s"}\n' "$name" "$logfile" >> "$OUT/stages.jsonl"
    log "stage $name: PASS"
    return 0
  fi
  printf '{"stage":"%s","status":"FAIL","log":"%s"}\n' "$name" "$logfile" >> "$OUT/stages.jsonl"
  log "stage $name: FAIL (see $logfile)"
  return 1
}

stage_build() {
  # package (not verify) is what Cloud Manager runs; the JaCoCo ratchet is bound to package.
  mvn -o -B -ntp clean package
  # The analyser is part of the `all` package build (project-analyse). Require zero warnings/errors
  # in its section: a warning is a release-gate failure even if Maven exits 0.
  if grep -E 'Finished analyzing.*[1-9][0-9]* warnings' "$OUT/build.log" >/dev/null 2>&1; then
    echo "aemanalyser reported warnings; strict gate fails" >&2
    return 1
  fi
}

stage_verify() {
  ( cd ui.frontend && npm run typecheck && npm run test:coverage )
  ./ci/quarantine-list.sh
  # The DTO contract test runs in the Maven test phase; re-assert the checked-in fixture is present.
  test -f contract/dto-contract.json
}

stage_publish() {
  local version
  version="$(mvn -o -B -ntp -q help:evaluate -Dexpression=project.version -DforceStdout)"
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
  mkdir -p "$gate_dir"
  local zip jar
  zip="$(find all/target -maxdepth 1 -name 'aem-job-manager.all-*.zip' -print -quit)"
  jar="$(find core/target -maxdepth 1 -name 'aem-job-manager.core-*.jar' -print -quit)"
  ( cd "$ROOT" && shasum -a 256 "$zip" "$jar" > "$gate_dir/SHA256SUMS" )
  cat > "$gate_dir/release-manifest.json" <<JSON
{
  "version": "$version",
  "generatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "artifacts": [
    {"path": "$zip", "sha256": "$(shasum -a 256 "$zip" | cut -d' ' -f1)"},
    {"path": "$jar", "sha256": "$(shasum -a 256 "$jar" | cut -d' ' -f1)"}
  ],
  "gates": ["build", "verify", "publish"]
}
JSON
  if [ "${AJM_PUBLISH:-0}" = "1" ]; then
    # The actual upload is deliberately outside this script: Central needs the release profile and
    # GPG, and AEM needs the package-manager URL. This is the one-line hook a CI job calls.
    ( cd "$ROOT" && mvn -B -ntp -Prelease deploy )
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
  *) echo "unknown stage '$STAGE' (build|verify|publish|all)" >&2; exit 2 ;;
esac

python3 - "$OUT/stages.jsonl" "$STATUS" <<'PY'
import json, sys
rows = [json.loads(line) for line in open(sys.argv[1]) if line.strip()]
json.dump({"stages": rows, "ok": all(r["status"] == "PASS" for r in rows)}, open(sys.argv[2], "w"), indent=2)
PY
log "status written to $STATUS"
