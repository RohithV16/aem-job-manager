#!/usr/bin/env bash
# Verify the built `all` package embeds all three deployables, copy the matching core JAR into
# all/target/, and write SHA256SUMS covering both artifacts.
#
# Usage:
#   scripts/verify-all-package.sh <version>
#
# Used by .github/workflows/release.yml and .github/workflows/beta.yml, and runnable locally after
# building the reactor (e.g. `mvn clean package`).
set -euo pipefail

if [ $# -ne 1 ] || [ -z "$1" ]; then
  echo "usage: $0 <version>" >&2
  exit 2
fi

VERSION="$1"
ZIP="all/target/aem-job-manager.all-${VERSION}.zip"
JAR="core/target/aem-job-manager.core-${VERSION}.jar"

err() {
  if [ "${GITHUB_ACTIONS:-false}" = "true" ]; then
    echo "::error::$*"
  else
    echo "error: $*" >&2
  fi
}

test -f "$ZIP" || { err "No all package at $ZIP"; exit 1; }

LIST_FILE="$(mktemp)"
trap 'rm -f "$LIST_FILE"' EXIT
unzip -l "$ZIP" > "$LIST_FILE"

# Paths as the package actually builds them: the bundle lands in
# apps/aem-job-manager/install, the two content packages in the
# *-packages/application/install container.
for expected in \
  'jcr_root/apps/aem-job-manager/install/' \
  'jcr_root/apps/aem-job-manager-packages/application/install/' \
  'META-INF/vault/filter.xml'; do
  grep -q "$expected" "$LIST_FILE" \
    || { err "The all package is missing $expected"; exit 1; }
done

# All three deployables must be EMBEDDED, not merely referenced: a package that names an
# artifact without carrying it installs on the build machine and nowhere else.
for embedded in 'aem-job-manager\.core-[0-9][^/]*\.jar' \
                'aem-job-manager\.ui\.apps-[0-9][^/]*\.zip' \
                'aem-job-manager\.ui\.config-[0-9][^/]*\.zip'; do
  grep -qE "$embedded" "$LIST_FILE" \
    || { err "Not embedded in the all package: $embedded"; exit 1; }
done

printf '%s\n' "--- contents ---"
sed -n '1,20p' "$LIST_FILE"

test -f "$JAR" || { err "No core jar at $JAR"; exit 1; }
cp "$JAR" "all/target/aem-job-manager.core-${VERSION}.jar"

if command -v sha256sum >/dev/null 2>&1; then
  SHA_CMD=(sha256sum)
else
  SHA_CMD=(shasum -a 256)
fi

(
  cd all/target
  "${SHA_CMD[@]}" "aem-job-manager.all-${VERSION}.zip" "aem-job-manager.core-${VERSION}.jar" > SHA256SUMS
  cat SHA256SUMS
)

echo "Verified release artifacts: $JAR and $ZIP"
