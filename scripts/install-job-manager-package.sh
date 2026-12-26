#!/bin/bash
#
# install-job-manager-package.sh
#
# Description: Download and install AEM Job Manager package from GitHub to local AEM instance.
#              Defaults to port 4502 (author) and removes previous versions.
#
# Usage:     ./scripts/install-job-manager-package.sh [options]
#
# Options:
#   -h, --help              Show this help message
#   -p, --port PORT         AEM port (default: 4502)
#   --host HOST             AEM host (default: localhost)
#   -v, --version VERSION   Specific version to install (e.g., 1.1.1 or v1.1.1)
#   -f, --force             Force reinstall even if already installed
#
# Environment overrides: AEM_HOST (default localhost), AEM_PORT (default 4502),
# AEM_USER (default admin), AEM_PASSWORD (default admin). --host/--port win over the env.
#
# Defaults to: GitHub download + localhost:4502 (AEM author)

set -euo pipefail

# Default configuration
AEM_HOST="${AEM_HOST:-localhost}"
AEM_PORT="${AEM_PORT:-4502}"
AEM_USER="${AEM_USER:-admin}"
AEM_PASSWORD="${AEM_PASSWORD:-admin}"
AEM_BASE="http://${AEM_HOST}:${AEM_PORT}"
PACKAGE_NAME="aem-job-manager.all"
PACKAGE_GROUP="io.github.rohithv16"
REPO_OWNER="RohithV16"
REPO_NAME="aem-job-manager"
RELEASES_URL="https://github.com/${REPO_OWNER}/${REPO_NAME}/releases"
PACKAGE_VERSION=""
FORCE_INSTALL="false"
RELEASE_VERSION=""
RELEASE_TAG=""
PACKAGE_ZIP=""
CSRF_TOKEN=""
CSRF_COOKIE_JAR=""
NETRC_FILE=""
# Stable and beta releases only: prevents path traversal and URL/argument injection.
RELEASE_VERSION_RE='^[0-9]+\.[0-9]+\.[0-9]+(-beta\.[0-9]+)?$'

# Download into an OS-appropriate temp directory (macOS/Linux TMPDIR, or Windows/MSYS TEMP/TMP via
# cygpath) and always remove it on exit, whether the install succeeds or fails.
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
DOWNLOAD_DIR="$(mktemp -d "${TEMP_ROOT}/aem-job-manager-install.XXXXXX")"
CLEANUP_DIR="${DOWNLOAD_DIR}"

cleanup() {
    if [[ -n "${CLEANUP_DIR}" && -d "${CLEANUP_DIR}" ]]; then
        rm -rf "${CLEANUP_DIR}"
    fi
}
trap cleanup EXIT

# Color output helpers
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
NC='\033[0m' # No Color

# Display help/usage
show_help() {
    echo -e "${BLUE}AEM Job Manager Package Installer${NC}"
    echo ""
    echo "Install AEM Job Manager package from GitHub to local AEM instance."
    echo ""
    echo "Usage: $0 [options]"
    echo ""
    echo "Options:"
    echo "  -h, --help              Show this help message"
    echo "  -p, --port PORT         AEM port (default: 4502; overrides AEM_PORT)"
    echo "  --host HOST             AEM host (default: localhost; overrides AEM_HOST)"
    echo "  -v, --version VERSION   Specific version to install (e.g., 1.1.1)"
    echo "  -f, --force             Force reinstall even if already installed"
    echo ""
    echo "Environment overrides:"
    echo "  AEM_HOST                AEM host (default: localhost)"
    echo "  AEM_PORT                AEM port (default: 4502)"
    echo "  AEM_USER                AEM user (default: admin)"
    echo "  AEM_PASSWORD            AEM password (default: admin; never printed)"
    echo ""
    echo "The target is plain HTTP: AEM_HOST is a host name (for example localhost), not a URL."
    echo ""
    echo "Defaults to: GitHub download + localhost:4502 (AEM author)"
    echo ""
    echo "Examples:"
    echo "  $0                                          # Install latest from GitHub to localhost:4502"
    echo "  $0 -p 4504                                  # Install to a custom author port"
    echo "  $0 -v 1.1.1                                 # Install specific version 1.1.1"
    echo ""
}

# Validate a version string before it is ever interpolated into a URL or filesystem path.
# Accepts X.Y.Z or vX.Y.Z with an optional -beta.N suffix; prints the canonical X.Y.Z version.
validate_release_version() {
    local candidate="$1"
    candidate="${candidate#v}"
    if [[ ! "$candidate" =~ $RELEASE_VERSION_RE ]]; then
        echo -e "${RED}✗ Invalid version '$1': expected X.Y.Z or vX.Y.Z (optional -beta.N)${NC}" >&2
        return 1
    fi
    printf '%s' "$candidate"
}

# Write a 0600 netrc file so credentials never appear in `curl` process arguments (`ps`).
ensure_netrc() {
    if [[ -n "$NETRC_FILE" && -f "$NETRC_FILE" ]]; then
        return 0
    fi
    if [[ ! "$AEM_HOST" =~ ^[A-Za-z0-9._-]+$ ]]; then
        echo -e "${RED}✗ Invalid AEM host '$AEM_HOST' (expected a host name, not a URL)${NC}" >&2
        return 1
    fi
    NETRC_FILE="${DOWNLOAD_DIR}/aem-netrc"
    (umask 077; printf 'machine %s\nlogin %s\npassword %s\n' \
        "$AEM_HOST" "$AEM_USER" "$AEM_PASSWORD" > "$NETRC_FILE")
    chmod 600 "$NETRC_FILE"
}

# Parse command line arguments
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
            -v|--version)
                if [[ -n "${2:-}" ]]; then
                    PACKAGE_VERSION="$(validate_release_version "$2")" || exit 1
                    shift 2
                else
                    echo -e "${RED}Error: --version requires an argument${NC}" >&2
                    exit 1
                fi
                ;;
            -f|--force)
                FORCE_INSTALL="true"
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

# Resolve the requested version and GitHub release tag.
# Releases are tagged vX.Y.Z while the asset is aem-job-manager.all-X.Y.Z.zip.
resolve_release() {
    local requested="${1:-latest}"

    if [[ -z "$requested" || "$requested" == "latest" ]]; then
        local effective tag
        if ! effective="$(curl -fsSL --max-time 30 -o /dev/null -w '%{url_effective}' "${RELEASES_URL}/latest")"; then
            echo -e "${RED}✗ Could not resolve the latest GitHub release${NC}" >&2
            return 1
        fi
        tag="${effective##*/}"
        if [[ ! "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-beta\.[0-9]+)?$ ]]; then
            echo -e "${RED}✗ GitHub did not redirect to a valid release tag (${effective})${NC}" >&2
            return 1
        fi
        RELEASE_VERSION="$(validate_release_version "$tag")" || return 1
        RELEASE_TAG="$tag"
    else
        RELEASE_VERSION="$(validate_release_version "$requested")" || return 1
        RELEASE_TAG="v${RELEASE_VERSION}"
    fi

    if [[ -z "$RELEASE_VERSION" ]]; then
        echo -e "${RED}✗ Could not determine a release version${NC}" >&2
        return 1
    fi
}

# Pick sha256sum (Linux) or shasum -a 256 (macOS); fail when neither is available.
sha256_command() {
    if command -v sha256sum >/dev/null 2>&1; then
        printf 'sha256sum'
    elif command -v shasum >/dev/null 2>&1; then
        printf 'shasum -a 256'
else
        echo -e "${RED}✗ Neither sha256sum nor shasum is available to verify the release checksums${NC}" >&2
            return 1
        fi
}

# Download the release assets and verify them against SHA256SUMS from the same tag, fail closed.
download_package() {
    local version="$1"
    local tag="$2"
    local download_url
    local package_zip
    local core_jar
    local sums_file="${DOWNLOAD_DIR}/SHA256SUMS"
    local expected_file="${DOWNLOAD_DIR}/SHA256SUMS.verify"
    local zip_name="${PACKAGE_NAME}-${version}.zip"
    local jar_name="aem-job-manager.core-${version}.jar"
    local sha_cmd
    sha_cmd="$(sha256_command)" || return 1

    download_url="${RELEASES_URL}/download/${tag}/${zip_name}"
    package_zip="${DOWNLOAD_DIR}/${zip_name}"
    core_jar="${DOWNLOAD_DIR}/${jar_name}"

    echo -e "${BLUE}Downloading package from GitHub: ${download_url}${NC}"

    if ! curl -fL --max-time 180 --progress-bar "${download_url}" -o "$package_zip"; then
        rm -f "$package_zip"
        echo -e "${RED}✗ Failed to download from GitHub${NC}"
        echo -e "${YELLOW}Please check:${NC}"
        echo "  1. GitHub repository exists: https://github.com/${REPO_OWNER}/${REPO_NAME}"
        echo "  2. Release version available: ${tag}"
        echo "  3. Network connectivity to GitHub"
        return 1
    fi
    echo -e "${GREEN}✓ Downloaded successfully: ${zip_name}${NC}"

    echo -e "${BLUE}Downloading checksums from the same release tag: SHA256SUMS${NC}"
    if ! curl -fsSL --max-time 60 "${RELEASES_URL}/download/${tag}/SHA256SUMS" -o "$sums_file"; then
        echo -e "${RED}✗ Could not download SHA256SUMS for ${tag}; refusing to install unverified artifacts${NC}" >&2
        return 1
    fi

    echo -e "${BLUE}Downloading core bundle: ${jar_name}${NC}"
    if ! curl -fsSL --max-time 120 "${RELEASES_URL}/download/${tag}/${jar_name}" -o "$core_jar"; then
        echo -e "${RED}✗ Could not download ${jar_name} for ${tag}; refusing to install unverified artifacts${NC}" >&2
        return 1
    fi

# Keep only the exact lines for the two downloaded assets; a missing line fails closed.
    if ! python3 - "$sums_file" "$expected_file" "$zip_name" "$jar_name" <<'PY'
import re, sys
sums_path, out_path, zip_name, jar_name = sys.argv[1:]
lines = open(sums_path, encoding="utf-8").read().splitlines()
wanted = {zip_name, jar_name}
found = set()
for line in lines:
    match = re.match(r"^([0-9a-fA-F]{64})\s+\*?(\S+)\s*$", line)
    if match and match.group(2) in wanted:
        found.add(match.group(2))
if found != wanted:
    missing = sorted(wanted - found)
    sys.stderr.write("SHA256SUMS is missing checksums for: " + ", ".join(missing) + "\n")
    sys.exit(1)
with open(out_path, "w", encoding="utf-8") as out:
    for line in lines:
        match = re.match(r"^([0-9a-fA-F]{64})\s+\*?(\S+)\s*$", line)
        if match and match.group(2) in wanted:
            out.write(f"{match.group(1)}  {match.group(2)}\n")
PY
    then
        echo -e "${RED}✗ SHA256SUMS verification failed for ${tag}; refusing to install${NC}" >&2
        return 1
    fi

    if ! (cd "$DOWNLOAD_DIR" && $sha_cmd -c "$expected_file"); then
        echo -e "${RED}✗ Checksum mismatch for the downloaded release assets; refusing to install${NC}" >&2
        return 1
    fi
    echo -e "${GREEN}✓ SHA-256 checksums verified for ${zip_name} and ${jar_name}${NC}"
    PACKAGE_ZIP="$package_zip"
}

# Check if AEM is reachable
check_aem_reachable() {
    if curl -fsS --max-time 15 --netrc-file "${NETRC_FILE}" \
        "${AEM_BASE}/system/status.json" > /dev/null 2>&1; then
        echo -e "${GREEN}AEM instance is reachable at ${AEM_BASE}${NC}"
        return 0
    else
        echo -e "${RED}AEM instance NOT reachable at ${AEM_BASE}${NC}"
        echo -e "${YELLOW}Please ensure AEM is running${NC}"
        return 1
    fi
}

# Print tab-separated "version<TAB>installed(1|0)<TAB>path" for this package from Package Manager.
package_entries() {
    local json
    json="$(curl -fsS --max-time 20 --netrc-file "${NETRC_FILE}" \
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
name = os.environ["PKG_NAME"]
group = os.environ["PKG_GROUP"]
for pkg in data.get("results", []):
    if pkg.get("name") == name and pkg.get("group") == group:
        print("{}\t{}\t{}".format(
            pkg.get("version", ""),
            "1" if pkg.get("installed") else "0",
            pkg.get("path", "")))
'
}

package_path_for_version() {
    local version="$1"
    package_entries | awk -F '\t' -v v="$version" '$1 == v {print $3; exit}'
}

is_version_installed() {
    local version="$1"
    package_entries | awk -F '\t' -v v="$version" \
        '$1 == v && $2 == "1" { found = 1 } END { exit found ? 0 : 1 }'
}

# Delete a package by its repository path via the Package Manager JSON API.
delete_package() {
    local package_path="$1"

    echo -e "${YELLOW}Deleting package: ${package_path##*/}${NC}"

    local result
    result="$(curl -sS --max-time 30 --netrc-file "${NETRC_FILE}" -X POST \
        "${AEM_BASE}/crx/packmgr/service/.json${package_path}?cmd=delete" 2>&1 || true)"

    if printf '%s' "$result" | grep -qE '"success"[[:space:]]*:[[:space:]]*true'; then
        echo -e "${GREEN}✓ Successfully deleted${NC}"
        return 0
    else
        echo -e "${YELLOW}Note: Package may not exist or already deleted${NC}"
        return 1
    fi
}

# List files directly under a repository folder, one filename per line.
list_child_files() {
    local folder="$1"
    local suffix="$2"
    local json
    json="$(curl -fsS --max-time 20 --netrc-file "${NETRC_FILE}" \
        "${AEM_BASE}${folder}.1.json" 2>/dev/null || true)"
    if [[ -z "$json" ]]; then
        return 0
    fi
    printf '%s' "$json" | SUFFIX="$suffix" python3 -c '
import json, os, sys
try:
    data = json.load(sys.stdin)
except Exception:
    sys.exit(0)
suffix = os.environ["SUFFIX"]
for name, value in data.items():
    if isinstance(value, dict) and name.endswith(suffix) \
            and value.get("jcr:primaryType") == "nt:file":
        print(name)
'
}

get_csrf_token() {
    if [[ -n "${CSRF_TOKEN}" ]]; then
        return 0
    fi
    local json
    CSRF_COOKIE_JAR="${DOWNLOAD_DIR}/aem-cookies.txt"
    json="$(curl -fsS --max-time 20 --netrc-file "${NETRC_FILE}" \
        -c "${CSRF_COOKIE_JAR}" "${AEM_BASE}/libs/granite/csrf/token.json" 2>/dev/null || true)"
    if [[ -z "$json" ]]; then
        echo -e "${RED}✗ Could not obtain a CSRF token for repository cleanup${NC}" >&2
        return 1
    fi
    CSRF_TOKEN="$(printf '%s' "$json" | python3 -c '
import json, sys
try:
    print(json.load(sys.stdin).get("token", ""))
except Exception:
    print("")
' 2>/dev/null || true)"
    if [[ -z "${CSRF_TOKEN}" ]]; then
        echo -e "${RED}✗ Empty CSRF token; repository cleanup cannot proceed${NC}" >&2
        return 1
    fi
    return 0
}

# Delete one repository node (used to remove superseded installed jars/embedded packages).
delete_jcr_node() {
    local node_path="$1"
    if ! get_csrf_token; then
        return 1
    fi
    local http_code
    http_code="$(curl -sS --max-time 30 -o /dev/null -w '%{http_code}' \
        --netrc-file "${NETRC_FILE}" -b "${CSRF_COOKIE_JAR}" \
        -H "CSRF-Token: ${CSRF_TOKEN}" -X POST \
        --data-urlencode ":operation=delete" \
        "${AEM_BASE}${node_path}" 2>/dev/null || true)"
    if [[ "$http_code" =~ ^(200|204)$ ]]; then
        echo -e "${GREEN}✓ Deleted ${node_path##*/}${NC}"
        return 0
    fi
    echo -e "${YELLOW}Note: could not delete ${node_path} (HTTP ${http_code:-unknown})${NC}"
    return 1
}

# Remove installed core bundle jars and embedded UI package zips left by old versions.
# Deleting the jar node under /apps/.../install makes Sling's installer uninstall that bundle.
cleanup_installed_artifacts() {
    local target_version="$1"
    local filename
    local skipped=()
    local cleanup_failed="false"

    echo -e "${BLUE}Cleaning up installed artifacts from previous versions...${NC}"

    # Fail closed when CSRF token retrieval fails: silently skipping stale jars/zips leaves
    # duplicate bundles installed. List every path that could not be deleted.
    if ! get_csrf_token; then
        while IFS= read -r filename; do
            [[ -n "$filename" ]] || continue
            if [[ "$filename" == "aem-job-manager.core-${target_version}.jar" \
                    && "${FORCE_INSTALL}" != "true" ]]; then
                continue
            fi
            skipped+=("/apps/aem-job-manager/install/${filename}")
        done < <(list_child_files "/apps/aem-job-manager/install" ".jar")
        while IFS= read -r filename; do
            [[ -n "$filename" ]] || continue
            if [[ "$filename" == *"-${target_version}.zip" \
                    && "${FORCE_INSTALL}" != "true" ]]; then
                continue
            fi
            skipped+=("/apps/aem-job-manager-packages/application/install/${filename}")
        done < <(list_child_files "/apps/aem-job-manager-packages/application/install" ".zip")
        echo -e "${RED}✗ Repository cleanup aborted: no CSRF token; ${#skipped[@]} stale artifact(s) remain:${NC}" >&2
        printf '  - %s\n' "${skipped[@]}" >&2
        return 1
    fi

    while IFS= read -r filename; do
        [[ -n "$filename" ]] || continue
        if [[ "$filename" == "aem-job-manager.core-${target_version}.jar" \
                && "${FORCE_INSTALL}" != "true" ]]; then
            echo -e "${YELLOW}Keeping installed core bundle: $filename${NC}"
            continue
        fi
        echo -e "${YELLOW}Removing installed core bundle: $filename${NC}"
        if ! delete_jcr_node "/apps/aem-job-manager/install/${filename}"; then
            skipped+=("/apps/aem-job-manager/install/${filename}")
            cleanup_failed="true"
        fi
    done < <(list_child_files "/apps/aem-job-manager/install" ".jar")

    while IFS= read -r filename; do
        [[ -n "$filename" ]] || continue
        if [[ "$filename" == *"-${target_version}.zip" \
                && "${FORCE_INSTALL}" != "true" ]]; then
            echo -e "${YELLOW}Keeping installed UI package: $filename${NC}"
            continue
        fi
        echo -e "${YELLOW}Removing installed UI package: $filename${NC}"
        if ! delete_jcr_node "/apps/aem-job-manager-packages/application/install/${filename}"; then
            skipped+=("/apps/aem-job-manager-packages/application/install/${filename}")
            cleanup_failed="true"
        fi
    done < <(list_child_files "/apps/aem-job-manager-packages/application/install" ".zip")

    if [[ "$cleanup_failed" == "true" ]]; then
        echo -e "${RED}✗ ${#skipped[@]} stale artifact(s) could not be removed:${NC}" >&2
        printf '  - %s\n' "${skipped[@]}" >&2
            return 1
        fi
}

# Install the package to AEM
install_package() {
    local package_zip="$1"
    local version="$2"

    echo -e "${BLUE}Uploading package: ${package_zip##*/}${NC}"

    # Clear an existing package record with the same version so the upload is not rejected.
    local existing_path
    existing_path="$(package_path_for_version "$version")"
    if [[ -n "$existing_path" ]]; then
        delete_package "$existing_path" || true
    fi

    local upload_result
    upload_result="$(curl -sS --max-time 120 --netrc-file "${NETRC_FILE}" \
        -F "package=@${package_zip}" \
        "${AEM_BASE}/crx/packmgr/service/.json/?cmd=upload" 2>&1 || true)"

    if ! printf '%s' "$upload_result" | grep -qE '"success"[[:space:]]*:[[:space:]]*true'; then
        echo -e "${RED}✗ Package upload failed${NC}"
        echo "Upload result: ${upload_result:0:500}"
        return 1
    fi

    echo -e "${GREEN}✓ Package uploaded successfully${NC}"

    local package_path
    package_path="$(package_path_for_version "$version")"
    if [[ -z "$package_path" ]]; then
        package_path="/etc/packages/${PACKAGE_GROUP}/${PACKAGE_NAME}-${version}.zip"
    fi

    echo -e "${BLUE}Installing package: ${PACKAGE_NAME}-${version}${NC}"
    local install_result
    install_result="$(curl -sS --max-time 180 --netrc-file "${NETRC_FILE}" -X POST \
        "${AEM_BASE}/crx/packmgr/service/.json${package_path}?cmd=install" 2>&1 || true)"

    if printf '%s' "$install_result" | grep -qE '"success"[[:space:]]*:[[:space:]]*true'; then
        if is_version_installed "$version"; then
            echo -e "${GREEN}✓ Package installed successfully${NC}"
            return 0
        fi
        echo -e "${RED}✗ Package install reported success but ${PACKAGE_NAME}-${version} is not installed${NC}"
        return 1
    else
        echo -e "${RED}✗ Package install failed${NC}"
        echo "Install result: ${install_result:0:500}"
        return 1
    fi
}

# Remove only the target version's installed artifacts before a forced same-version reinstall.
cleanup_target_artifacts() {
    local target_version="$1"
    local filename
    while IFS= read -r filename; do
        [[ -n "$filename" ]] || continue
        if [[ "$filename" == "aem-job-manager.core-${target_version}.jar" ]]; then
            echo -e "${YELLOW}Removing existing core bundle: $filename${NC}"
            delete_jcr_node "/apps/aem-job-manager/install/${filename}" || return 1
        fi
    done < <(list_child_files "/apps/aem-job-manager/install" ".jar")
    while IFS= read -r filename; do
        [[ -n "$filename" ]] || continue
        if [[ "$filename" == *"-${target_version}.zip" ]]; then
            echo -e "${YELLOW}Removing existing UI package: $filename${NC}"
            delete_jcr_node "/apps/aem-job-manager-packages/application/install/${filename}" || return 1
        fi
    done < <(list_child_files "/apps/aem-job-manager-packages/application/install" ".zip")
}

# Prepare a forced reinstall of an already-installed target version.
prepare_force_target() {
    local target_version="$1"
    local existing_path
    existing_path="$(package_path_for_version "$target_version")"
    if [[ -n "$existing_path" ]]; then
        delete_package "$existing_path" || true
    fi
    cleanup_target_artifacts "$target_version"
}

# Delete previous/old versions of the package and their installed artifacts.
delete_previous_versions() {
    local target_version="$1"
    local version installed package_path

    echo -e "${BLUE}Checking for previous versions to remove...${NC}"

    local found="false"
    while IFS=$'\t' read -r version installed package_path; do
        [[ -n "$version" && -n "$package_path" ]] || continue
        found="true"

        # Keep the target version unless a forced reinstall was requested.
        if [[ "$version" == "$target_version" ]]; then
            if [[ "$FORCE_INSTALL" == "true" ]]; then
                echo -e "${YELLOW}Force requested; removing target version: $version${NC}"
            else
                echo -e "${YELLOW}Keeping target version: $version${NC}"
                continue
            fi
        fi

        echo -e "${YELLOW}Removing old version: $version${NC}"
        delete_package "$package_path" || true
    done < <(package_entries)

    if [[ "$found" == "false" ]]; then
        echo -e "${YELLOW}No previous package records found${NC}"
    fi
}

# Remove old package records and the installed jars/embedded UI packages they left behind.
remove_previous_versions() {
    local target_version="$1"
    delete_previous_versions "$target_version"
    cleanup_installed_artifacts "$target_version"
}

# Main execution
main() {
    parse_args "$@"
    ensure_netrc || exit 1

    echo -e "${BLUE}========================================${NC}"
    echo -e "${BLUE}AEM Job Manager Package Installer${NC}"
    echo -e "${BLUE}========================================${NC}"
    echo -e "AEM Instance: ${GREEN}${AEM_BASE}${NC}"
    echo -e "Package: ${GREEN}${PACKAGE_NAME}${NC}"
    if [[ -n "${PACKAGE_VERSION}" ]]; then
        echo -e "Version: ${GREEN}${PACKAGE_VERSION}${NC}"
    else
        echo -e "Version: ${YELLOW}Latest from GitHub${NC}"
    fi
    echo -e "Source: ${GREEN}GitHub Releases${NC}"
    echo ""
    echo -e "${BLUE}Download source: ${RELEASES_URL}${NC}"
    echo ""

    # Step 1: Check if AEM is reachable
    if ! check_aem_reachable; then
        echo -e "${RED}AEM instance must be running to continue${NC}"
        exit 1
    fi

    # Step 2: Resolve the release tag and version
    resolve_release "${PACKAGE_VERSION:-latest}" || exit 1
    echo -e "Resolved release: ${GREEN}${RELEASE_TAG}${NC} (package version ${RELEASE_VERSION})"
    echo ""

    if is_version_installed "${RELEASE_VERSION}" && [[ "${FORCE_INSTALL}" != "true" ]]; then
        echo -e "${BLUE}Step 1: Removing previous versions...${NC}"
        remove_previous_versions "${RELEASE_VERSION}" || { echo -e "${RED}✗ Cleanup failed; stale artifacts were reported above${NC}" >&2; exit 1; }
        echo ""
        echo -e "${GREEN}✓ ${PACKAGE_NAME}-${RELEASE_VERSION} is already installed; use --force to reinstall.${NC}"
        echo ""
        echo -e "Verify installation at: ${GREEN}${AEM_BASE}/crx/packmgr/index.jsp${NC}"
        return 0
    fi

    # Step 3: Download package from GitHub
    echo -e "${BLUE}Step 1: Downloading package from GitHub...${NC}"
    if ! download_package "${RELEASE_VERSION}" "${RELEASE_TAG}"; then
        echo -e "${RED}✗ Cannot proceed without package download${NC}"
        exit 1
    fi
    echo ""

    if [[ "${FORCE_INSTALL}" == "true" ]]; then
        echo -e "${BLUE}Step 2: Preparing forced reinstall...${NC}"
        prepare_force_target "${RELEASE_VERSION}"
        echo ""
    fi

    # Step 4: Install the new package before touching any older version. A failed upload/install
    # leaves the previously installed release in place.
    echo -e "${BLUE}Step 2: Installing new package...${NC}"
    if ! install_package "${PACKAGE_ZIP}" "${RELEASE_VERSION}"; then
        echo -e "${RED}✗ Installation failed; previous versions were left in place${NC}"
        exit 1
    fi
    echo ""

    # Step 5: Only after the new version is installed, remove superseded records and artifacts.
    echo -e "${BLUE}Step 3: Removing previous versions...${NC}"
    FORCE_INSTALL="false"
    remove_previous_versions "${RELEASE_VERSION}" || { echo -e "${RED}✗ New version is installed but cleanup failed; stale artifacts were reported above${NC}" >&2; exit 1; }
    echo ""

    # Step 6: Verify and summarize
    echo ""
    echo -e "${BLUE}========================================${NC}"
    echo -e "${GREEN}✓ Installation complete!${NC}"
    echo ""
    echo -e "Package: ${GREEN}${PACKAGE_NAME}-${RELEASE_VERSION}${NC}"
    echo -e "AEM Instance: ${GREEN}${AEM_BASE}${NC}"
    echo ""
    echo -e "Verify installation at: ${GREEN}${AEM_BASE}/crx/packmgr/index.jsp${NC}"
    echo -e "Open the console at: ${GREEN}${AEM_BASE}/apps/aem-job-manager/content/dashboard.html${NC}"
    echo ""
    echo -e "${BLUE}========================================${NC}"
}

# Run main when executed or piped through bash; stay sourceable for tests.
if [[ -z "${BASH_SOURCE[0]:-}" || "${BASH_SOURCE[0]}" == "$0" ]]; then
    main "$@"
fi
