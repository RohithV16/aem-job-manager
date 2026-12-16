#!/usr/bin/env bash
# F8.7: list the quarantined tests for the build summary. Owner and expiry live in the javadoc
# above each @Tag("quarantine"). Exit code stays 0: listing is not a gate.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
count=0
echo "Quarantined tests:"
while IFS= read -r file; do
  [ -n "$file" ] || continue
  count=$((count + 1))
  echo "  - ${file#"$root"/}"
done <<EOF
$(grep -rl '@Tag("quarantine")' "$root/core/src/test/java" 2>/dev/null | sort || true)
EOF
echo "Total: $count"
