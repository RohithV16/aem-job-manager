#!/usr/bin/env bash
# Rollback drill. Read-only against AEM: it records what is installed, which artifacts restore
# that state, and the exact checks that prove a restore worked. It does NOT uninstall anything.
#
#   scripts/rollback-drill.sh
#
# A drill record is written to docs/release-drills/<run-id>.md and the run id is printed. Append the
# id to docs/contributing/release.md (the runbook requires a recorded drill per quarter).
set -euo pipefail

for arg in "$@"; do
  case "$arg" in
    -h|--help)
      cat <<'EOF'
Usage: scripts/rollback-drill.sh [--help]

Read-only rollback drill against a local AEM SDK. Records the installed bundle version,
Maven project version, health status and SHA-256 of the local artifacts in
docs/release-drills/<run-id>.md, then prints the run id. Nothing is uninstalled or changed.

Environment:
  AJM_AEM_URL   AEM base URL (default: http://localhost:4502)
  AJM_AEM_AUTH  user:password (default: admin:admin); never written to the drill record
EOF
      exit 0
      ;;
    *) echo "unknown argument: $arg (try --help)" >&2; exit 2;;
  esac
done

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
AEM="${AJM_AEM_URL:-http://localhost:4502}"
AUTH="${AJM_AEM_AUTH:-admin:admin}"
AEM_HOST="$(printf '%s' "$AEM" | sed -E 's#^https?://##; s#[/:].*$##')"
if ! printf '%s' "$AEM_HOST" | grep -Eq '^[A-Za-z0-9._-]+$'; then
  echo "rollback-drill: invalid AEM host derived from AJM_AEM_URL: $AEM_HOST" >&2
  exit 1
fi
AEM_USER="${AUTH%%:*}"
AEM_PASSWORD="${AUTH#*:}"

# Keep credentials out of curl process arguments; removed on exit.
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/ajm-rollback-drill.XXXXXX")"
NETRC_FILE="${WORK_DIR}/aem-netrc"
trap 'rm -rf "$WORK_DIR"' EXIT
(umask 077; printf 'machine %s\nlogin %s\npassword %s\n' \
    "$AEM_HOST" "$AEM_USER" "$AEM_PASSWORD" > "$NETRC_FILE")
chmod 600 "$NETRC_FILE"

GET_JSON() {
  local url="$1" label="$2" body status
  body="$(curl -fsS -m 15 --netrc-file "$NETRC_FILE" -w '\n%{http_code}' "$url" 2>/dev/null)" \
    || die "GET $label failed: $url"
  status="${body##*$'\n'}"
  body="${body%$'\n'*}"
  if [ "$status" != "200" ]; then
    die "GET $label returned HTTP $status: $url"
  fi
  printf '%s' "$body"
}
die() { echo "rollback-drill: $*" >&2; exit 1; }

RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)-$(printf '%04d' $((RANDOM % 10000)))"
OUT_DIR="$ROOT/docs/release-drills"
mkdir -p "$OUT_DIR"

bundle_json="$(GET_JSON "$AEM/system/console/bundles.json" "bundles.json")"
bundle_version="$(printf '%s' "$bundle_json" | python3 -c 'import sys,json
try:
    d=json.load(sys.stdin)
except Exception as e:
    raise SystemExit(f"invalid bundles.json: {e}")
rows=[b for b in d.get("data",[]) if b.get("symbolicName")=="io.github.rohithv16.aem-job-manager.core"]
print(rows[0]["version"] if rows else "MISSING")')"
mv_version="$(mvn -o -B -ntp -q help:evaluate -Dexpression=project.version -DforceStdout)"
zip="$(find all/target -maxdepth 1 -name 'aem-job-manager.all-*.zip' -print -quit 2>/dev/null || true)"
jar="$(find core/target -maxdepth 1 -name 'aem-job-manager.core-*.jar' -print -quit 2>/dev/null || true)"
zip_sha="$( [ -n "$zip" ] && shasum -a 256 "$zip" | cut -d' ' -f1 || echo MISSING )"
jar_sha="$( [ -n "$jar" ] && shasum -a 256 "$jar" | cut -d' ' -f1 || echo MISSING )"
health="$(GET_JSON "$AEM/apps/aem-job-manager/content/dashboard/jcr:content/api/health.model.json" "health.model.json" \
  | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d.get("status"), "/", d.get("console",{}).get("status"))')"

cat > "$OUT_DIR/$RUN_ID.md" <<MD
# Rollback drill $RUN_ID

- **Date (UTC):** $(date -u +%Y-%m-%dT%H:%M:%SZ)
- **Instance:** \`$AEM\` (author, local SDK)
- **Installed bundle:** \`io.github.rohithv16.aem-job-manager.core\` **$bundle_version**
- **Maven project version:** \`$mv_version\`
- **Health at drill start:** $health

## Artifacts that restore this state

| Artifact | Version | SHA-256 |
| --- | --- | --- |
| \`aem-job-manager.all\` (install this) | $mv_version | \`$zip_sha\` |
| \`aem-job-manager.core\` (embedded) | $mv_version | \`$jar_sha\` |

Upload the \`all\` zip with the package manager (\`POST /crx/packmgr/service.jsp?cmd=upload\` then
\`cmd=install\`), or reinstall the matching Maven coordinate. The bundle is embedded in the package;
do not install it separately unless you are only rolling the bundle back.

## Restore procedure (rehearsed, read-only here)

1. Stop writes: leave \`readOnlyMode=true\` (the shipped default). No elevation is granted during a
   rollback.
2. Record the current state:
   \`curl -u "\$AJM_AEM_AUTH" "$AEM/system/console/bundles.json"\` and the package manager list.
3. Install the previous \`all\` zip from the release record above (same SHA-256).
4. Verify:
   - the bundle version in \`/system/console/bundles.json\` matches the version above;
   - \`GET .../api/health.model.json\` returns a status you understand (DEGRADED is acceptable while
     the sampler warms; **UP with an UNKNOWN console is not**);
   - \`GET .../api/meta.model.json\` returns the expected version and \`readOnlyMode=true\`.
5. If the previous release is not installable, the console is read-only and every write path is
   refused; the safe fallback is to leave the package uninstalled rather than force a partial one.

## Result

Drill recorded (read-only). No uninstall, no config change, no elevation.
MD

echo "$RUN_ID"
echo "record: $OUT_DIR/$RUN_ID.md"
