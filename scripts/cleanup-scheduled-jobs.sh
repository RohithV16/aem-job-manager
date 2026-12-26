#!/usr/bin/env bash
# Uninstall helper: list or remove only the AEM Job Manager repo-owned Sling scheduled
# jobs persisted under /var/eventing/scheduled-jobs:
#   io/github/rohithv16/aem/jobmanager/audit-retention
#   io/github/rohithv16/aem/jobmanager/success-digest
#
# Default mode is read-only: it prints matching scheduled-job nodes and exits without
# deleting anything. Removal requires --delete and an explicit y/N confirmation (or
# --delete --yes for non-interactive runs). Do not run this during a rolling restart;
# the schedulers deliberately keep their schedules across deactivation.
set -euo pipefail

AEM_HOST="${AEM_HOST:-localhost}"
AEM_PORT="${AEM_PORT:-4502}"
AEM_USER="${AEM_USER:-admin}"
AEM_PASSWORD="${AEM_PASSWORD:-admin}"
DELETE=0
ASSUME_YES=0
CSRF_TOKEN=""
COOKIE_JAR=""
NETRC_FILE=""
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/ajm-cleanup-schedules.XXXXXX")"
trap 'rm -rf "$WORK_DIR"' EXIT

usage() {
    cat <<'EOF'
Usage: ./scripts/cleanup-scheduled-jobs.sh [options]

Lists (default, dry-run) the repo-owned AEM Job Manager schedules under
/var/eventing/scheduled-jobs:
  io/github/rohithv16/aem/jobmanager/audit-retention
  io/github/rohithv16/aem/jobmanager/success-digest

Options:
  --delete            Remove the listed scheduled-job nodes (asks for confirmation)
  --yes               Skip the interactive confirmation with --delete (automation)
  -p, --port PORT     AEM port (default: 4502; overrides AEM_PORT)
  --host HOST         AEM host (default: localhost; overrides AEM_HOST)
  -h, --help          Show this help message

Environment overrides:
  AEM_HOST            AEM host (default: localhost)
  AEM_PORT            AEM port (default: 4502)
  AEM_USER            AEM user (default: admin)
  AEM_PASSWORD        AEM password (default: admin; never printed)

The target is plain HTTP: AEM_HOST is a host name (for example localhost), not a
URL. For an HTTPS instance use the package installer or curl directly.

Intended for uninstall cleanup after the package is removed. Never run during a
rolling restart: both schedulers intentionally leave their persistent schedules in
place across deactivation.
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        -h|--help)
            usage
            exit 0
            ;;
        --delete)
            DELETE=1
            shift
            ;;
        --yes)
            ASSUME_YES=1
            shift
            ;;
        --host)
            if [[ $# -ge 2 && -n "$2" ]]; then
                AEM_HOST="$2"
                shift 2
            else
                echo "Error: --host requires an argument" >&2
                exit 2
            fi
            ;;
        -p|--port)
            if [[ $# -ge 2 && -n "$2" ]]; then
                AEM_PORT="$2"
                shift 2
            else
                echo "Error: --port requires an argument" >&2
                exit 2
            fi
            ;;
        *)
            echo "Error: unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

AEM_BASE="http://${AEM_HOST}:${AEM_PORT}"
SCHEDULED_JOBS_PATH="/var/eventing/scheduled-jobs"

if [[ ! "$AEM_HOST" =~ ^[A-Za-z0-9._-]+$ ]]; then
    echo "Error: invalid AEM host '$AEM_HOST' (expected a host name, not a URL)" >&2
    exit 2
fi
NETRC_FILE="${WORK_DIR}/aem-netrc"
(umask 077; printf 'machine %s\nlogin %s\npassword %s\n' \
    "$AEM_HOST" "$AEM_USER" "$AEM_PASSWORD" > "$NETRC_FILE")
chmod 600 "$NETRC_FILE"

get_csrf_token() {
    if [[ -n "$CSRF_TOKEN" ]]; then
        return 0
    fi
    COOKIE_JAR="${WORK_DIR}/aem-cookies.txt"
    local json
    json="$(curl -fsS -m 20 --netrc-file "$NETRC_FILE" -c "$COOKIE_JAR" \
        "${AEM_BASE}/libs/granite/csrf/token.json" 2>/dev/null || true)"
    CSRF_TOKEN="$(printf '%s' "$json" | python3 -c '
import json, sys
try:
    print(json.load(sys.stdin).get("token", ""))
except Exception:
    print("")
' 2>/dev/null || true)"
    if [[ -z "$CSRF_TOKEN" ]]; then
        echo "Error: could not obtain a CSRF token; refusing to delete scheduled jobs" >&2
        return 1
    fi
}

fetch_schedules() {
    local response
    response="$(curl -sS -m 20 --netrc-file "$NETRC_FILE" \
        -w '\n%{http_code}' "${AEM_BASE}${SCHEDULED_JOBS_PATH}.infinity.json")" || return 1
    FETCH_STATUS="${response##*$'\n'}"
    printf -v "$1" '%s' "${response%$'\n'*}"
}

FETCH_STATUS=""
if ! fetch_schedules targets; then
    echo "Error: unable to reach ${AEM_BASE}" >&2
    exit 1
fi
case "$FETCH_STATUS" in
    200) ;;
    404)
        echo "No ${SCHEDULED_JOBS_PATH} subtree on ${AEM_BASE}; nothing to clean up."
        exit 0
        ;;
    *)
        echo "Error: unable to read ${SCHEDULED_JOBS_PATH}.infinity.json from ${AEM_BASE} (HTTP ${FETCH_STATUS})" >&2
        exit 1
        ;;
esac

targets="$(printf '%s' "$targets" | python3 -c '
import json, sys
data = json.load(sys.stdin)
target_topics = {
    "io/github/rohithv16/aem/jobmanager/audit-retention",
    "io/github/rohithv16/aem/jobmanager/success-digest",
}
import re
for name, node in sorted(data.items()):
    if not isinstance(node, dict):
        continue
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", name):
        raise SystemExit(f"unsafe scheduled-job node name from remote instance: {name!r}")
    topic = node.get("event.job.topic")
    topics = topic if isinstance(topic, list) else [topic]
    if not any(item in target_topics for item in topics):
        continue
    schedule = node.get("slingevent:scheduleInfo")
    if not isinstance(schedule, list):
        schedule = []
    rendered = " ".join(str(part) for part in schedule).replace("\t", " ").replace("\r", " ").replace("\n", " ")
    first_topic = topics[0] if topics else ""
    print(f"{name}\t{first_topic}\t{rendered}")
')"

echo "Repo-owned scheduled jobs under ${SCHEDULED_JOBS_PATH} on ${AEM_BASE}:"
count=0
while IFS=$'\t' read -r name topic schedule; do
    if [[ -z "$name" ]]; then
        continue
    fi
    count=$((count + 1))
    echo "  - ${name}  topic=${topic}  schedule=${schedule:-<none>}"
done <<< "$targets"

if [[ $count -eq 0 ]]; then
    echo "No repo-owned scheduled jobs found; nothing to clean up."
    exit 0
fi

if [[ $DELETE -eq 0 ]]; then
    echo "Dry run only: nothing removed. Re-run with --delete to remove these ${count} node(s)."
    exit 0
fi

if [[ $ASSUME_YES -eq 0 ]]; then
    if [[ ! -t 0 ]]; then
        echo "Refusing to remove without confirmation; pass --yes for non-interactive cleanup." >&2
        exit 1
    fi
    read -r -p "Remove these ${count} scheduled job node(s)? [y/N] " answer
    case "$answer" in
        y|Y|yes|YES)
            ;;
        *)
            echo "Aborted; nothing removed."
            exit 0
            ;;
    esac
fi

get_csrf_token || exit 1
failed=0
while IFS=$'\t' read -r name topic schedule; do
    if [[ -z "$name" ]]; then
        continue
    fi
    if [[ ! "$name" =~ ^[A-Za-z0-9_.-]+$ ]]; then
        echo "Error: refusing to interpolate unsafe node name: $name" >&2
        exit 1
    fi
    echo "Removing ${SCHEDULED_JOBS_PATH}/${name} (${topic})"
    http_code="$(curl -sS -m 20 --netrc-file "$NETRC_FILE" -b "$COOKIE_JAR" \
        -H "CSRF-Token: ${CSRF_TOKEN}" -X POST \
            --data-urlencode ':operation=delete' \
        -o /dev/null -w '%{http_code}' \
        "${AEM_BASE}${SCHEDULED_JOBS_PATH}/${name}" 2>/dev/null || true)"
    case "$http_code" in
        200|204|404) ;;
        *) echo "Error: failed to remove ${name} (HTTP ${http_code:-unknown})" >&2
           failed=$((failed + 1)) ;;
    esac
done <<< "$targets"

if [[ $failed -ne 0 ]]; then
    echo "Error: ${failed} scheduled job node(s) could not be removed." >&2
    exit 1
fi

remaining=""
FETCH_STATUS=""
if ! fetch_schedules remaining; then
    echo "Error: unable to verify cleanup at ${AEM_BASE}" >&2
    exit 1
fi
if [[ "$FETCH_STATUS" == "404" ]]; then
    remaining="{}"
elif [[ "$FETCH_STATUS" != "200" ]]; then
    echo "Error: unable to verify cleanup at ${AEM_BASE} (HTTP ${FETCH_STATUS})" >&2
    exit 1
fi
remaining="$(printf '%s' "$remaining" | python3 -c '
import json, sys
data = json.load(sys.stdin)
target_topics = {
    "io/github/rohithv16/aem/jobmanager/audit-retention",
    "io/github/rohithv16/aem/jobmanager/success-digest",
}
for name, node in sorted(data.items()):
    if not isinstance(node, dict):
        continue
    topic = node.get("event.job.topic")
    topics = topic if isinstance(topic, list) else [topic]
    if any(item in target_topics for item in topics):
        first_topic = topics[0] if topics else ""
        print(f"{name}\t{first_topic}")
')"

if [[ -n "$remaining" ]]; then
    echo "Error: repo-owned scheduled jobs still present after cleanup:" >&2
    printf '%s\n' "$remaining" >&2
    exit 1
fi

echo "Removed ${count} repo-owned scheduled job node(s); cleanup verified."
