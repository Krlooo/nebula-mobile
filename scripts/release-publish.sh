#!/usr/bin/env bash
# usage: release-publish.sh <directory with signed apk and SHA256SUMS> <expected apk sha256>
# Needs GITHUB_REF_NAME, GITHUB_SHA, GITHUB_REPOSITORY and GH_TOKEN.
set -euo pipefail

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ $# -eq 2 ]] || die "usage: release-publish.sh <directory> <sha256>"
: "${GITHUB_REF_NAME:?}" "${GITHUB_SHA:?}" "${GITHUB_REPOSITORY:?}"
dir=$(cd "$1" && pwd)
version=$(read_version)
tag=$GITHUB_REF_NAME
[[ $tag == "v$version" ]] || die "tag does not match VERSION ($version)"
name="nebula-mobile-$version.apk"

[[ $(cat "$dir/SHA256SUMS") == "$2  $name" ]] || die "SHA256SUMS differs from the signing job"
(cd "$dir" && sha256sum -c --quiet SHA256SUMS) || die "APK does not match SHA256SUMS"
[[ $(gh api "repos/$GITHUB_REPOSITORY/commits/$tag" --jq .sha) == "$GITHUB_SHA" ]] || die "tag moved"
# The list includes drafts; a failed lookup is not the same as "no release".
tags=$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases?per_page=100" --jq '.[].tag_name') || die "cannot list releases"
! grep -qxF -- "$tag" <<<"$tags" || die "release $tag already exists"

notes=$(mktemp)
trap 'rm -f "$notes"' EXIT
"$ROOT/scripts/release-notes.sh" "$version" >"$notes"
gh release create "$tag" "$dir/$name" "$dir/SHA256SUMS" --repo "$GITHUB_REPOSITORY" \
  --verify-tag --title "Nebula Mobile $version" --notes-file "$notes"
