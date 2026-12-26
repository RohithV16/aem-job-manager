#!/bin/bash
#
# deploy-local.sh
#
# Description: Build the current working tree and deploy it to a local AEM SDK instance.
#              Removes existing AEM Job Manager package records, installed bundle jars,
#              embedded UI packages, OSGi configuration files and console content first so
#              same-version SNAPSHOT builds are always installed cleanly.
#
# Usage:     ./scripts/deploy-local.sh [options]
#
# Options:
#   -h, --help          Show this help message
#   -p, --port PORT     AEM port (default: 4502)
#   --host HOST         AEM host (default: localhost)
#   --skip-build        Reuse the existing all/target/aem-job-manager.all-<version>.zip
#   --with-tests        Run the Maven build without -DskipTests (default skips tests)
#   --offline           Pass -o (offline) to Maven
#
# Environment overrides: AEM_HOST (default localhost), AEM_PORT (default 4502),
# AEM_USER (default admin), AEM_PASSWORD (default admin). --host/--port win over the env.
#
# Defaults to: local working tree + localhost:4502 (AEM author, admin:admin)

set -euo pipefail

AEM_HOST="${AEM_HOST:-localhost}"
AEM_PORT="${AEM_PORT:-4502}"
AEM_USER="${AEM_USER:-admin}"
AEM_PASSWORD="${AEM_PASSWORD:-admin}"
AEM_BASE="http://${AEM_HOST}:${AEM_PORT}"
PACKAGE_NAME="aem-job-manager.all"
PACKAGE_GROUP="io.github.rohithv16"
BUNDLE_SYMBOLIC_NAME="io.github.rohithv16.aem-job-manager.core"
SKIP_BUILD="false"
WITH_TESTS="false"
OFFLINE="false"
CSRF_TOKEN=""
COOKIE_JAR=""
NETRC_FILE=""

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# OS temp directory for the CSRF cookie jar (macOS/Linux TMPDIR, Windows/MSYS via cygpath).
if command -v cygpath >/dev/null 2>&1; then
    TEMP_ROOT=""
    for candidate in "${TMPDIR:-}" "${TEMP:-}" "${TMP:-}"; do
        if [[ -n "$candidate" ]]; then
            TEMP_ROOT="$(cygpath -u "$candidate")"
            break
        fi
    done
else
    TEMP_ROOT="${TMPDIR:-${TEMP:-${TMP:-/tmp}}}"
fi
TEMP_ROOT="${TEMP_ROOT%/}"
if [[ -z "$TEMP_ROOT" || ! -d "$TEMP_ROOT" ]]; then
    TEMP_ROOT="/tmp"
fi
WORK_DIR="$(mktemp -d "${TEMP_ROOT}/aem-job-manager-deploy.XXXXXX")"
cleanup() {
    rm -rf "${WORK_DIR}"
}
trap cleanup EXIT

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
NC='\033[0m'

show_help() {
    echo -e "${BLUE}AEM Job Manager Local Deployer${NC}"
    echo ""
    echo "Build the local working tree and cleanly deploy it to local AEM."
    echo ""
    echo "Usage: $0 [options]"
    echo ""
    echo "Options:"
    echo "  -h, --help          Show this help message"
    echo "  -p, --port PORT     AEM port (default: 4502; overrides AEM_PORT)"
    echo "  --host HOST         AEM host (default: localhost; overrides AEM_HOST)"
    echo "  --skip-build        Reuse the existing all/target package zip"
    echo "  --with-tests        Run Maven with tests (default: -DskipTests)"
    echo "  --offline           Run Maven with -o (offline)"
    echo ""
    echo "Environment overrides:"
    echo "  AEM_HOST            AEM host (default: localhost)"
    echo "  AEM_PORT            AEM port (default: 4502)"
    echo "  AEM_USER            AEM user (default: admin)"
    echo "  AEM_PASSWORD        AEM password (default: admin; never printed)"
    echo ""
    echo "The target is plain HTTP: AEM_HOST is a host name (for example localhost), not a URL."
    echo ""
    echo "Removes existing Job Manager package records, /apps/aem-job-manager (bundle jar,",
    echo "console content, OSGi configs) and /apps/aem-job-manager-packages, then installs"
    echo "the freshly built local package and verifies the bundle is Active."
    echo ""
}

parse_args() {
    while [[ $# -gt 0 ]]; do
        case "$1" in
            -h|--help)
                show_help
                exit 0
                ;;
            -p|--port)
                if [[ -n "${2:-}" ]]; then
                    AEM_PORT="$2"
                    AEM_BASE="http://${AEM_HOST}:${AEM_PORT}"
                    shift 2
                else
                    echo -e "${RED}Error: --port requires an argument${NC}" >&2
                    exit 1
                fi
                ;;
            --host)
                if [[ -n "${2:-}" ]]; then
                    AEM_HOST="$2"
                    AEM_BASE="http://${AEM_HOST}:${AEM_PORT}"
                    shift 2
                else
                    echo -e "${RED}Error: --host requires an argument${NC}" >&2
                    exit 1
                fi
                ;;
            --skip-build)
                SKIP_BUILD="true"
                shift
                ;;
            --with-tests)
                WITH_TESTS="true"
                shift
                ;;
            --offline)
                OFFLINE="true"
                shift
                ;;
            *)
                echo -e "${RED}Error: Unknown option: $1${NC}" >&2
                show_help
                exit 1
                ;;
        esac
    done
}

require_tools() {
    for command_name in curl python3; do
        if ! command -v "$command_name" >/dev/null 2>&1; then
            echo -e "${RED}Error: ${command_name} is required${NC}" >&2
            exit 1
        fi
    done
    if [[ "${SKIP_BUILD}" != "true" ]] && ! command -v mvn >/dev/null 2>&1; then
        echo -e "${RED}Error: mvn is required unless --skip-build is used${NC}" >&2
        exit 1
    fi
}

# Write a 0600 netrc file so credentials never appear in `curl` process arguments (`ps`).
ensure_netrc() {
    if [[ -n "$NETRC_FILE" && -f "$NETRC_FILE" ]]; then
        return 0
    fi
    if [[ ! "$AEM_HOST" =~ ^[A-Za-z0-9._-]+$ ]]; then
        echo -e "${RED}Error: invalid AEM host '$AEM_HOST' (expected a host name, not a URL)${NC}" >&2
        return 1
    fi
    NETRC_FILE="${WORK_DIR}/aem-netrc"
    (umask 077; printf 'machine %s\nlogin %s\npassword %s\n' \
        "$AEM_HOST" "$AEM_USER" "$AEM_PASSWORD" > "$NETRC_FILE")
    chmod 600 "$NETRC_FILE"
}

check_aem_reachable() {
    if curl -fsS --max-time 15 --netrc-file "${NETRC_FILE}" \
        "${AEM_BASE}/system/status.json" > /dev/null 2>&1; then
        echo -e "${GREEN}AEM instance is reachable at ${AEM_BASE}${NC}"
        return 0
    fi
    echo -e "${RED}AEM instance NOT reachable at ${AEM_BASE}${NC}"
    echo -e "${YELLOW}Please ensure AEM is running${NC}"
    return 1
}

project_version() {
    python3 - "${PROJECT_DIR}/pom.xml" <<'PY'
import sys
import xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
ns = {"m": "http://maven.apache.org/POM/4.0.0"}
version = root.find("m:version", ns)
if version is None:
    version = root.find("version")
if version is None or not (version.text or "").strip():
    raise SystemExit("Could not read the project version from pom.xml")
print(version.text.strip())
PY
}

build_package() {
    local maven_args=()
    if [[ "${WITH_TESTS}" != "true" ]]; then
        maven_args+=("-DskipTests")
    fi
    if [[ "${OFFLINE}" == "true" ]]; then
        maven_args+=("-o")
    fi
    echo -e "${BLUE}Building local package with Maven (clean install ${maven_args[*]:-with tests})...${NC}"
    (cd "${PROJECT_DIR}" && mvn clean install "${maven_args[@]}")
}

get_csrf_token() {
    if [[ -n "${CSRF_TOKEN}" ]]; then
        return 0
    fi
    local json
    COOKIE_JAR="${WORK_DIR}/aem-cookies.txt"
    json="$(curl -fsS --max-time 20 --netrc-file "${NETRC_FILE}" \
        -c "${COOKIE_JAR}" "${AEM_BASE}/libs/granite/csrf/token.json" 2>/dev/null || true)"
    if [[ -z "$json" ]]; then
        echo -e "${YELLOW}Note: could not obtain a CSRF token${NC}"
        return 1
    fi
    CSRF_TOKEN="$(printf '%s' "$json" | python3 -c '
import json, sys
try:
    print(json.load(sys.stdin).get("token", ""))
except Exception:
    print("")
')"
    if [[ -z "${CSRF_TOKEN}" ]]; then
        echo -e "${YELLOW}Note: empty CSRF token${NC}"
        return 1
    fi
    return 0
}

delete_jcr_node() {
    local node_path="$1"
    if ! get_csrf_token; then
        return 1
    fi
    local http_code
    http_code="$(curl -sS --max-time 60 -o /dev/null -w '%{http_code}' \
        --netrc-file "${NETRC_FILE}" -b "${COOKIE_JAR}" \
        -H "CSRF-Token: ${CSRF_TOKEN}" -X POST \
        --data-urlencode ":operation=delete" \
        "${AEM_BASE}${node_path}" 2>/dev/null || true)"
    case "${http_code}" in
        200|204)
            echo -e "${GREEN}  deleted ${node_path}${NC}"
            return 0
            ;;
        404)
            echo -e "${YELLOW}  absent  ${node_path}${NC}"
            return 0
            ;;
        *)
            echo -e "${YELLOW}  could not delete ${node_path} (HTTP ${http_code:-unknown})${NC}"
            return 1
            ;;
    esac
}

package_paths() {
    local json
    json="$(curl -fsS --max-time 30 --netrc-file "${NETRC_FILE}" \
        "${AEM_BASE}/crx/packmgr/list.jsp" 2>/dev/null || true)"
    if [[ -z "$json" ]]; then
        return 0
    fi
    printf '%s' "$json" | PKG_NAME="${PACKAGE_NAME}" PKG_GROUP="${PACKAGE_GROUP}" python3 -c '
import json, os, sys
try:
    data = json.load(sys.stdin)
except Exception:
    sys.exit(0)
for pkg in data.get("results", []):
    name = pkg.get("name", "")
    group = pkg.get("group", "")
    if group == os.environ["PKG_GROUP"] and (
            name == os.environ["PKG_NAME"] or name.startswith("aem-job-manager.")):
        print(pkg.get("path", ""))
'
}

delete_previous_packages() {
    local package_path
    while IFS= read -r package_path; do
        [[ -n "$package_path" ]] || continue
        echo -e "${YELLOW}Deleting package record: ${package_path##*/}${NC}"
        local result
        result="$(curl -sS --max-time 60 --netrc-file "${NETRC_FILE}" -X POST \
            "${AEM_BASE}/crx/packmgr/service/.json${package_path}?cmd=delete" 2>&1 || true)"
        if printf '%s' "$result" | grep -qE '"success"[[:space:]]*:[[:space:]]*true'; then
            echo -e "${GREEN}  deleted${NC}"
        else
            echo -e "${YELLOW}  note: ${result:0:200}${NC}"
        fi
    done < <(package_paths)
    # Clear package-manager snapshot/history nodes for this project group as well.
    delete_jcr_node "/etc/packages/${PACKAGE_GROUP}" || true
}

bundle_entries() {
    curl -fsS --max-time 30 --netrc-file "${NETRC_FILE}" \
        "${AEM_BASE}/system/console/bundles.json" 2>/dev/null || true
}

bundle_count() {
    local json
    json="$(bundle_entries)"
    [[ -n "$json" ]] || { echo "0"; return 0; }
    printf '%s' "$json" | SYMBOLIC_NAME="${BUNDLE_SYMBOLIC_NAME}" python3 -c '
import json, os, sys
try:
    data = json.load(sys.stdin)
except Exception:
    print(0); sys.exit(0)
name = os.environ["SYMBOLIC_NAME"]
print(sum(1 for b in data.get("data", []) if b.get("symbolicName") == name))
'
}

wait_for_no_bundle() {
    local deadline=$((SECONDS + 60))
    while (( SECONDS < deadline )); do
        if [[ "$(bundle_count)" == "0" ]]; then
            echo -e "${GREEN}Existing Job Manager bundle(s) removed${NC}"
            return 0
        fi
        sleep 2
    done
    echo -e "${RED}Error: an old Job Manager bundle is still registered after 60 s${NC}" >&2
    return 1
}

wait_for_active_bundle() {
    local expected="$1"
    local deadline=$((SECONDS + 60))
    local expected_osgi="${expected//-/.}"
    while (( SECONDS < deadline )); do
        local json
        json="$(bundle_entries)"
        if [[ -n "$json" ]] && printf '%s' "$json" | \
            EXPECTED="${expected_osgi}" SYMBOLIC_NAME="${BUNDLE_SYMBOLIC_NAME}" python3 -c '
import json, os, sys
try:
    data = json.load(sys.stdin)
except Exception:
    sys.exit(1)
expected = os.environ["EXPECTED"]
name = os.environ["SYMBOLIC_NAME"]
sys.exit(0 if any(b.get("symbolicName") == name and b.get("version") == expected
                   and b.get("state") == "Active" for b in data.get("data", [])) else 1)
'; then
            echo -e "${GREEN}Bundle ${BUNDLE_SYMBOLIC_NAME} ${expected_osgi} is Active${NC}"
            return 0
        fi
        sleep 2
    done
    echo -e "${RED}Bundle ${BUNDLE_SYMBOLIC_NAME} ${expected_osgi} did not become Active within 60 s${NC}"
    return 1
}

clean_existing_install() {
    # Fail closed if CSRF cannot be obtained: otherwise /apps/... deletions are silently skipped.
    if ! get_csrf_token; then
        echo -e "${RED}Error: cannot obtain CSRF token; refusing to clean the instance${NC}" >&2
        return 1
    fi
    echo -e "${BLUE}Removing existing Job Manager package records...${NC}"
    delete_previous_packages

    echo -e "${BLUE}Removing installed bundle, configuration files and console content...${NC}"
    delete_jcr_node "/apps/aem-job-manager" || return 1
    delete_jcr_node "/apps/aem-job-manager-packages" || return 1

    wait_for_no_bundle
}

# Snapshot the installed package zips and node trees into WORK_DIR before mutating the instance,
# so a failed clean/install can attempt a best-effort restore.
snapshot_existing_install() {
    local snapshot="${WORK_DIR}/snapshot"
    mkdir -p "${snapshot}" "${snapshot}/local-zips"
    local node_path
    for node_path in "/etc/packages/${PACKAGE_GROUP}" "/apps/aem-job-manager" "/apps/aem-job-manager-packages"; do
        curl -fsS --max-time 30 --netrc-file "${NETRC_FILE}" \
            "${AEM_BASE}${node_path}.infinity.json" \
            -o "${snapshot}/${node_path##*/}.json" 2>/dev/null || true
    done
    local pkg_path
    while IFS= read -r pkg_path; do
        [[ -n "$pkg_path" ]] || continue
        curl -fsS --max-time 60 --netrc-file "${NETRC_FILE}" \
            "${AEM_BASE}${pkg_path}" -o "${snapshot}/${pkg_path##*/}" 2>/dev/null || true
    done < <(package_paths)
    cp -p "${PROJECT_DIR}"/all/target/aem-job-manager.all-*.zip "${snapshot}/local-zips/" 2>/dev/null || true
    echo -e "${BLUE}Snapshotted existing install state to ${snapshot}${NC}"
}

# Best-effort restore of a previously installed package zip after a failed deploy.
restore_snapshot_on_failure() {
    local snapshot="${WORK_DIR}/snapshot"
    local zip zip_name restored_version restored="false"
    for zip in "${snapshot}"/*.zip; do
        [[ -f "$zip" ]] || continue
        zip_name="${zip##*/}"
        restored_version="${zip_name#aem-job-manager.all-}"
        restored_version="${restored_version%.zip}"
        echo -e "${YELLOW}Attempting best-effort restore from ${zip_name}${NC}"
        if install_local_package "$zip" "${restored_version}"; then
            restored="true"
        else
            echo -e "${YELLOW}Warning: could not restore ${zip##*/}; snapshot kept until script exits${NC}" >&2
        fi
    done
    if [[ "$restored" == "true" ]]; then
        echo -e "${YELLOW}Best-effort restore attempted; verify the instance state manually${NC}"
    else
        echo -e "${RED}No snapshot package could be restored; the instance may need manual recovery${NC}" >&2
    fi
}

install_local_package() {
    local package_zip="$1"
    local version="$2"

    echo -e "${BLUE}Uploading local package: ${package_zip##*/}${NC}"
    local upload_result
    upload_result="$(curl -sS --max-time 180 --netrc-file "${NETRC_FILE}" \
        -F "package=@${package_zip}" \
        "${AEM_BASE}/crx/packmgr/service/.json/?cmd=upload" 2>&1 || true)"
    if ! printf '%s' "$upload_result" | grep -qE '"success"[[:space:]]*:[[:space:]]*true'; then
        echo -e "${RED}Package upload failed${NC}"
        echo "Upload result: ${upload_result:0:500}"
        return 1
    fi
    echo -e "${GREEN}Package uploaded${NC}"

    local package_path=""
    local candidate="${AEM_BASE}/crx/packmgr/service/.json/etc/packages/${PACKAGE_GROUP}/${PACKAGE_NAME}-${version}.zip"
    echo -e "${BLUE}Installing package ${PACKAGE_NAME}-${version}...${NC}"
    local install_result
    install_result="$(curl -sS --max-time 300 --netrc-file "${NETRC_FILE}" -X POST \
        "${candidate}?cmd=install" 2>&1 || true)"
    if ! printf '%s' "$install_result" | grep -qE '"success"[[:space:]]*:[[:space:]]*true'; then
        echo -e "${RED}Package install failed${NC}"
        echo "Install result: ${install_result:0:500}"
        return 1
    fi
    package_path="${candidate}"
    echo -e "${GREEN}Package installed from ${package_path##*/}${NC}"
}

verify_installed_package() {
    local version="$1"
    local deadline=$((SECONDS + 60))
    while (( SECONDS < deadline )); do
        local json
        json="$(curl -fsS --max-time 30 --netrc-file "${NETRC_FILE}" \
            "${AEM_BASE}/crx/packmgr/list.jsp" 2>/dev/null || true)"
        if [[ -n "$json" ]] && printf '%s' "$json" | \
            PKG_NAME="${PACKAGE_NAME}" PKG_GROUP="${PACKAGE_GROUP}" PKG_VERSION="${version}" python3 -c '
import json, os, sys
try:
    data = json.load(sys.stdin)
except Exception:
    sys.exit(1)
for pkg in data.get("results", []):
    if (pkg.get("name") == os.environ["PKG_NAME"]
            and pkg.get("group") == os.environ["PKG_GROUP"]
            and pkg.get("version") == os.environ["PKG_VERSION"]
            and pkg.get("installed")):
        sys.exit(0)
sys.exit(1)
'; then
            echo -e "${GREEN}Package ${PACKAGE_NAME}-${version} is installed${NC}"
            return 0
        fi
        sleep 2
    done
    echo -e "${RED}Package ${PACKAGE_NAME}-${version} is not installed${NC}"
    return 1
}

verify_console() {
    local http_code
    http_code="$(curl -sS --max-time 30 -o /dev/null -w '%{http_code}' \
        --netrc-file "${NETRC_FILE}" \
        "${AEM_BASE}/apps/aem-job-manager/content/dashboard.html" 2>/dev/null || true)"
    if [[ "${http_code}" == "200" ]]; then
        echo -e "${GREEN}Console reachable: ${AEM_BASE}/apps/aem-job-manager/content/dashboard.html${NC}"
        return 0
    fi
    echo -e "${RED}Error: console returned HTTP ${http_code:-unknown}${NC}" >&2
    return 1
}

main() {
    parse_args "$@"
    require_tools

    local version
    version="$(project_version)"

    echo -e "${BLUE}========================================${NC}"
    echo -e "${BLUE}AEM Job Manager Local Deployer${NC}"
    echo -e "${BLUE}========================================${NC}"
    echo -e "Local version: ${GREEN}${version}${NC}"
    echo -e "AEM Instance:  ${GREEN}${AEM_BASE}${NC}"
    echo -e "Package:       ${GREEN}${PACKAGE_NAME}${NC}"
    echo ""

    ensure_netrc || exit 1
    check_aem_reachable || exit 1
    echo ""

# Take the snapshot before the Maven build (which overwrites all/target) and before cleanup.
    snapshot_existing_install
    echo ""

    local package_zip="${PROJECT_DIR}/all/target/${PACKAGE_NAME}-${version}.zip"
    if [[ "${SKIP_BUILD}" != "true" ]]; then
        build_package
    else
        echo -e "${YELLOW}--skip-build set; reusing existing target package${NC}"
    fi
    if [[ ! -f "${package_zip}" ]]; then
        echo -e "${RED}Local package not found: ${package_zip}${NC}" >&2
        echo "Run without --skip-build to build it first." >&2
        exit 1
    fi
    echo -e "${GREEN}Local package ready: ${package_zip}${NC}"
    echo ""

    if ! clean_existing_install; then
        echo -e "${RED}Clean step failed; attempting best-effort restore${NC}" >&2
        restore_snapshot_on_failure
        exit 1
    fi
    echo ""

    if ! install_local_package "${package_zip}" "${version}" \
        || ! verify_installed_package "${version}" \
        || ! wait_for_active_bundle "${version}" \
        || ! verify_console; then
        echo -e "${RED}Deploy verification failed; attempting best-effort restore${NC}" >&2
        restore_snapshot_on_failure
        exit 1
    fi

    echo ""
    echo -e "${BLUE}========================================${NC}"
    echo -e "${GREEN}Local deployment complete${NC}"
    echo -e "Version: ${GREEN}${version}${NC}"
    echo -e "Open:    ${GREEN}${AEM_BASE}/apps/aem-job-manager/content/dashboard.html${NC}"
    echo -e "${BLUE}========================================${NC}"
}

main "$@"
