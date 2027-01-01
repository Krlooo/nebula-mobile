#!/usr/bin/env bash
# Checks a release APK: exact permissions, one exported activity, not debuggable, no test fixtures.
set -euo pipefail

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ $# -eq 1 && -f $1 ]] || die "usage: check-apk.sh <release apk>"
apk=$1
tools=$(build_tools)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

"$tools/aapt2" dump xmltree --file AndroidManifest.xml "$apk" >"$tmp/manifest"

# One line per fact: "permission <name>", "exported <element>", "debuggable", "testOnly".
# A flag is off only as a literal false: a resource reference counts as on.
awk '
  $1 == "E:" { element = $2 }
  $1 == "A:" && element ~ /^uses-permission/ && $2 ~ /:name\(/ {
    split($0, q, "\""); print "permission " q[2]
  }
  $1 == "A:" && $2 ~ /:(exported|debuggable|testOnly)\(/ && $2 !~ /=(false|\(type 0x12\)0x0)$/ {
    if ($2 ~ /:exported\(/) print "exported " element
    else if ($2 ~ /:debuggable\(/) print "debuggable"
    else print "testOnly"
  }
' "$tmp/manifest" >"$tmp/facts"

printf '%s\n' \
  android.permission.ACCESS_NETWORK_STATE \
  android.permission.FOREGROUND_SERVICE \
  android.permission.FOREGROUND_SERVICE_DATA_SYNC \
  android.permission.INTERNET \
  android.permission.POST_NOTIFICATIONS \
  android.permission.WAKE_LOCK \
  "$APP_ID.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" | LC_ALL=C sort >"$tmp/expected"
sed -n 's/^permission //p' "$tmp/facts" | LC_ALL=C sort >"$tmp/actual"
diff "$tmp/expected" "$tmp/actual" >&2 || die "permissions differ (< expected, > found)"

[[ $(grep '^exported ' "$tmp/facts" || true) == "exported activity" ]] || {
  grep '^exported ' "$tmp/facts" >&2 || true
  die "exactly one component, an activity, must be exported"
}
! grep -qx debuggable "$tmp/facts" || die "APK is debuggable"
! grep -qx testOnly "$tmp/facts" || die "APK is test-only"

"$tools/dexdump" "$apk" >"$tmp/dex"
grep 'Class descriptor' "$tmp/dex" >"$tmp/classes" || die "no classes found in the APK"
! grep -iE "mockwebserver|L${APP_ID//.//}/[^']*fixture" "$tmp/classes" >&2 || die "test fixtures in the APK"
# Every type declared in the fixtures source set must be absent too, whatever its name.
if [[ -d $ROOT/app/src/fixtures ]]; then
  # A type at the start of a line or after { or ;, behind any annotations and modifiers.
  declaration='(^|[{;])[[:space:]]*((@[A-Za-z0-9_.:]+(\([^)]*\))?|[a-z]+)[[:space:]]+)*(class|object|interface)[[:space:]]+[A-Za-z0-9_]+'
  found=$(find "$ROOT/app/src/fixtures" -name '*.kt' -exec grep -ohE "$declaration" {} +) && [[ -n $found ]] ||
    die "no type found in app/src/fixtures, or it cannot be read"
  while IFS= read -r name; do
    name=${name##*[[:space:]]}
    # Nested types follow a $; only the app's own are matched, as libraries reuse names like Builder.
    ! grep -E "(/|L${APP_ID//.//}/[^']*\\\$)$name(;|\\\$)" "$tmp/classes" >&2 || die "fixture class $name in the APK"
  done <<<"$found"
fi
echo "check-apk: ok"
