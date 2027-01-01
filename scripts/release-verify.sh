#!/usr/bin/env bash
# usage: release-verify.sh --format-only    VERSION and CHANGELOG section (dry run)
#        release-verify.sh vX.Y.Z           also tag, release date, main ancestry and CI push run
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

# The check run named ci can come from a pull_request run, which tests a merge ref and may use a changed
# workflow. Only the CI workflow run of the push to main counts.
runs=$(gh api --paginate "repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs?head_sha=$GITHUB_SHA&event=push&branch=main&per_page=100")
# Only the newest run counts: an older success does not excuse a later failure.
latest=$(jq -rs --arg sha "$GITHUB_SHA" '
  [.[].workflow_runs[]
    | select(.head_sha == $sha and .event == "push" and .head_branch == "main" and .path == ".github/workflows/ci.yml")]
  | max_by(.id) | if . == null then "absent" elif .status != "completed" then "unfinished" else .conclusion // "unfinished" end
' <<<"$runs")
[[ $latest == success ]] || die "latest CI push run on main for this commit: $latest"
echo "release $version verified"
