#!/usr/bin/env bash
# usage: release-verify.sh --format-only    VERSION and CHANGELOG section (dry run)
#        release-verify.sh vX.Y.Z           also tag, release date, main ancestry and CI result
# The second form needs GITHUB_SHA, GITHUB_REPOSITORY, GH_TOKEN and a full clone.
set -euo pipefail

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ $# -eq 1 ]] || die "usage: release-verify.sh --format-only|<tag>"
version=$(read_version)
"$ROOT/scripts/release-notes.sh" "$version" >/dev/null
if [[ $1 == --format-only ]]; then
  echo "format ok for $version"
  exit 0
fi

[[ $1 == "v$version" ]] || die "tag does not match VERSION ($version)"

date=$(awk -v head="## [$version] - " 'index($0, head) == 1 { print substr($0, length(head) + 1); exit }' "$ROOT/CHANGELOG.md")
[[ $date =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ && $(date -u -d "$date" +%F 2>/dev/null) == "$date" ]] ||
  die "CHANGELOG.md section $version needs a release date (YYYY-MM-DD), found '$date'"

: "${GITHUB_SHA:?}" "${GITHUB_REPOSITORY:?}"
cd "$ROOT"
[[ $(git rev-parse HEAD) == "$GITHUB_SHA" ]] || die "checkout is not the tagged commit"
git merge-base --is-ancestor "$GITHUB_SHA" origin/main || die "commit is not on main"

runs=$(gh api --paginate "repos/$GITHUB_REPOSITORY/commits/$GITHUB_SHA/check-runs?check_name=ci&filter=all&per_page=100")
# Only the newest run counts: an older success does not excuse a later failure.
latest=$(jq -rs --arg sha "$GITHUB_SHA" '
  [.[].check_runs[] | select(.app.slug == "github-actions" and .name == "ci" and .head_sha == $sha)]
  | max_by(.id) | if . == null then "absent" else .conclusion // "unfinished" end
' <<<"$runs")
[[ $latest == success ]] || die "latest ci check for this commit: $latest"
echo "release $version verified"
