#!/usr/bin/env bash
# Validate MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD against the Sonatype Central Portal.
#
# One probe only: `/publisher/status` authenticates the token before looking up the id, so a bad
# pair answers 401 and a valid pair 404 for this made-up id. `/publisher/upload` is not a credential
# probe — it requires a multipart bundle body and answers 500 to a body-less POST.
#
# Usage:
#   MAVEN_CENTRAL_USERNAME=... MAVEN_CENTRAL_PASSWORD=... scripts/validate-central-credentials.sh
set -euo pipefail

err() {
  if [ "${GITHUB_ACTIONS:-false}" = "true" ]; then
    echo "::error::$*"
  else
    echo "error: $*" >&2
  fi
}

if [ -z "${MAVEN_CENTRAL_USERNAME:-}" ] || [ -z "${MAVEN_CENTRAL_PASSWORD:-}" ]; then
  err "Both MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD are required."
  exit 1
fi

AUTH="$(printf '%s:%s' "$MAVEN_CENTRAL_USERNAME" "$MAVEN_CENTRAL_PASSWORD" | base64 | tr -d '\n')"
HTTP_CODE="$(curl --silent --show-error \
  --request POST \
  --header "Authorization: Bearer ${AUTH}" \
  --output /dev/null \
  --write-out '%{http_code}' \
  'https://central.sonatype.com/api/v1/publisher/status?id=00000000-0000-0000-0000-000000000000')"
unset AUTH

case "$HTTP_CODE" in
  401)
    err "Maven Central rejected the repository token pair (401 Unauthorized). Generate a new pair together and replace both MAVEN_CENTRAL_* secrets."
    exit 1
    ;;
  403)
    err "Maven Central rejected the token with 403 Forbidden. Verify the account can publish under io.github.rohithv16."
    exit 1
    ;;
  200|400|404)
    echo "Maven Central credentials accepted (HTTP $HTTP_CODE on the credential diagnostic request)."
    ;;
  *)
    err "Maven Central credential diagnostic returned unexpected HTTP $HTTP_CODE."
    exit 1
    ;;
esac
