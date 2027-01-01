#!/usr/bin/env bash
# Prints the CHANGELOG.md section of a version. usage: release-notes.sh X.Y.Z
set -euo pipefail

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ $# -eq 1 ]] || die "usage: release-notes.sh <version>"
notes=$(awk -v head="## [$1]" '
  index($0, "## [") == 1 { inside = index($0, head) == 1; next }
  /^\[[^]]+\]: / { next }
  inside
' "$ROOT/CHANGELOG.md")
[[ $notes =~ [^[:space:]] ]] || die "CHANGELOG.md has no section with text for $1"
printf '%s\n' "$notes"
