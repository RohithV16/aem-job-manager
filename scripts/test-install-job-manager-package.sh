#!/usr/bin/env bash
# Negative tests for scripts/install-job-manager-package.sh version and release-tag validation.
# Run:./scripts/test-install-job-manager-package.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SCRIPT="$ROOT/scripts/install-job-manager-package.sh"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/ajm-installer-test.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

failures=0
fail() { echo "FAIL: $*" >&2; failures=$((failures + 1)); }
pass() { echo "ok: $*"; }

# 1. Direct unit checks of the validator used before any path/URL interpolation.
(
# shellcheck disable=SC1090
    source "$SCRIPT" >/dev/null 2>&1
    for bad in \
        '../../tmp/pwn' \
        '1.1.1/../../tmp/pwn' \
        '1.1.1?foo=bar' \
        '1.1.1;id' \
        '1.1.1&whoami' \
        '1.1.1$(id)' \
        'https://example.com/aem-job-manager.all-1.1.1.zip' \
        'v' '1.1' '1.1.1.1' '1.1.1-SNAPSHOT' '1.1.1-beta' 'v1.1.1-beta.' \
        '1.1.1-beta.x' '../1.1.1'; do
        if validate_release_version "$bad" >/dev/null 2>&1; then
            echo "UNEXPECTED ACCEPT: $bad" >&2
            exit 1
        fi
    done
    for pair in \
        '1.1.1:1.1.1' \
        'v1.1.1:1.1.1' \
        '1.1.4-beta.2:1.1.4-beta.2' \
        'v1.1.4-beta.2:1.1.4-beta.2'; do
        input="${pair%%:*}"
        expected="${pair##*:}"
        actual="$(validate_release_version "$input")"
        if [[ "$actual" != "$expected" ]]; then
            echo "UNEXPECTED RESULT for $input: $actual (expected $expected)" >&2
            exit 1
        fi
    done
) && pass "validate_release_version accepts only X.Y.Z / vX.Y.Z (-beta.N)" || fail "validator unit checks"

# 2. CLI rejection happens in parse_args, before any network call or derived path.
for bad in '../../tmp/pwn' '1.1.1?redirect=https://evil' 'v1.1.1;curl evil'; do
    if out="$(bash "$SCRIPT" -v "$bad" 2>&1)"; then
        fail "CLI accepted invalid -v '$bad'"
    elif [[ "$out" != *"Invalid version"* ]]; then
        fail "CLI did not report 'Invalid version' for '$bad': $out"
    else
        pass "CLI rejected -v '$bad' before network/path use"
    fi
done

# 3. Mocked /releases/latest redirect: resolved tag must be validated too.
mkdir -p "$TMP/bin"
cat > "$TMP/bin/curl" <<'MOCK'
#!/usr/bin/env bash
for arg in "$@"; do
  if [[ "$arg" == *"/releases/latest" ]]; then
    printf '%s' "${MOCK_EFFECTIVE_URL:-https://github.com/RohithV16/aem-job-manager/releases/tag/v1.1.3}"
    exit 0
  fi
done
echo "unexpected curl call: $*" >&2
exit 1
MOCK
chmod +x "$TMP/bin/curl"

for bad_url in \
    'https://github.com/RohithV16/aem-job-manager/releases/latest' \
    'https://github.com/RohithV16/aem-job-manager/releases/tag/../../tmp/pwn' \
    'https://github.com/RohithV16/aem-job-manager/releases/tag/main'; do
    if out="$(PATH="$TMP/bin:$PATH" MOCK_EFFECTIVE_URL="$bad_url" bash -c '
        source "$1" >/dev/null 2>&1
        resolve_release latest
    ' _ "$SCRIPT" 2>&1)"; then
        fail "resolve_release accepted bad redirect '$bad_url'"
    else
        pass "resolve_release rejected bad redirect '$bad_url'"
    fi
done

if out="$(PATH="$TMP/bin:$PATH" MOCK_EFFECTIVE_URL='https://github.com/RohithV16/aem-job-manager/releases/tag/v1.1.4-beta.2' bash -c '
    source "$1" >/dev/null 2>&1
    resolve_release latest
    printf "%s %s" "$RELEASE_TAG" "$RELEASE_VERSION"
' _ "$SCRIPT" 2>&1)"; then
    [[ "$out" == 'v1.1.4-beta.2 1.1.4-beta.2' ]] \
        && pass "resolve_release accepted valid beta tag" \
        || fail "resolve_release canonicalization failed: $out"
else
    fail "resolve_release rejected valid beta tag: $out"
fi

# 4. Mocked download: SHA256SUMS must be fetched from the same tag and verified fail-closed.
mkdir -p "$TMP/download"
cat > "$TMP/bin/curl" <<'MOCK'
#!/usr/bin/env bash
out=""
url=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2 ;;
    -*) shift ;;
    *) url="$1"; shift;;
  esac
done
[ -n "$out" ] || exit 1
case "$url" in
  *SHA256SUMS)
    if [ "${MOCK_BAD_SUM:-0}" = "1" ]; then
      printf '%064d  aem-job-manager.all-1.1.1.zip\n' 0 > "$out"
      printf '%064d  aem-job-manager.core-1.1.1.jar\n' 0 >> "$out"
    else
      shasum -a 256 "$MOCK_ZIP" "$MOCK_JAR" | sed -E 's# .*/# #' > "$out"
    fi
    ;;
  *aem-job-manager.all-1.1.1.zip) cp "$MOCK_ZIP" "$out";;
  *aem-job-manager.core-1.1.1.jar) cp "$MOCK_JAR" "$out";;
  *) echo "unexpected curl URL: $url" >&2; exit 1;;
esac
MOCK
chmod +x "$TMP/bin/curl"
printf 'ZIPDATA' > "$TMP/download/aem-job-manager.all-1.1.1.zip"
printf 'JARDATA' > "$TMP/download/aem-job-manager.core-1.1.1.jar"
export MOCK_ZIP="$TMP/download/aem-job-manager.all-1.1.1.zip"
export MOCK_JAR="$TMP/download/aem-job-manager.core-1.1.1.jar"

if out="$(TMPDIR="$TMP/download" PATH="$TMP/bin:$PATH" bash -c '
    source "$1" >/dev/null 2>&1
    download_package 1.1.1 v1.1.1 >/dev/null 2>&1
' _ "$SCRIPT" 2>&1)"; then
    pass "download_package verified valid SHA256SUMS for zip and core jar"
else
    fail "download_package rejected valid SHA256SUMS: $out"
fi

if TMPDIR="$TMP/download" PATH="$TMP/bin:$PATH" MOCK_BAD_SUM=1 bash -c '
    source "$1" >/dev/null 2>&1
    download_package 1.1.1 v1.1.1 >/dev/null 2>&1
' _ "$SCRIPT"; then
    fail "download_package accepted a corrupted SHA256SUMS"
else
    pass "download_package failed closed on checksum mismatch"
fi

if [[ "$failures" -ne 0 ]]; then
    echo "$failures test(s) failed" >&2
    exit 1
fi
echo "All installer validation tests passed."
