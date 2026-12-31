#!/usr/bin/env bash
# Tests the release scripts with throwaway keys, tiny APKs and a fake gh. Nothing leaves the machine.
set -euo pipefail

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

tools=$(build_tools)
android_jar=$ANDROID_HOME/platforms/android-36/android.jar
scripts=$ROOT/scripts
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

# A throwaway repository, so VERSION, CHANGELOG and history are under test control.
repo=$tmp/repo
mkdir -p "$repo/scripts" "$tmp/bin"
cp "$scripts"/*.sh "$repo/scripts/"
echo 1.2.3 >"$repo/VERSION"
printf '# Changelog\n\n## [1.2.3] - 2026-01-02\n\n- Test entry.\n\n## [1.2.2] - 2025-01-01\n\n- Old entry.\n' >"$repo/CHANGELOG.md"
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.invalid
git -C "$repo" init -q -b main
git -C "$repo" add -A
git -C "$repo" -c commit.gpgsign=false commit -qm base
main_sha=$(git -C "$repo" rev-parse HEAD)
git -C "$repo" update-ref refs/remotes/origin/main "$main_sha"

cat >"$tmp/bin/gh" <<'FAKE'
#!/usr/bin/env bash
echo "$*" >>"$FAKE_GH/calls"
case "$1 $2" in
  "release view") [[ -e $FAKE_GH/exists ]] ;;
  "release create") exit 0 ;;
  "api --paginate") cat "$FAKE_GH/runs.json" ;;
  api\ *) cat "$FAKE_GH/tag-sha" ;;
  *) exit 99 ;;
esac
FAKE
chmod +x "$tmp/bin/gh"
export PATH="$tmp/bin:$PATH" FAKE_GH=$tmp/gh
mkdir "$FAKE_GH"

pass() { echo "ok   $1"; }
fail() {
  echo "FAIL $1"
  sed 's/^/     /' "$tmp/out"
  failures=$((failures + 1))
}
succeeds() { # name command...
  local name=$1
  shift
  if "$@" >"$tmp/out" 2>&1; then pass "$name"; else fail "$name"; fi
}
rejects() { # name expected-message command...
  local name=$1 message=$2
  shift 2
  if ! "$@" >"$tmp/out" 2>&1 && grep -qF -- "$message" "$tmp/out"; then pass "$name"; else fail "$name"; fi
}

# --- release-verify.sh ---
run() { # id conclusion [slug] [sha] [name]
  jq -n --argjson id "$1" --arg c "$2" --arg slug "${3:-github-actions}" --arg sha "${4:-$main_sha}" \
    --arg name "${5:-ci}" \
    '{id: $id, name: $name, head_sha: $sha, app: {slug: $slug}, conclusion: (if $c == "" then null else $c end)}'
}
checks() { jq -s '{check_runs: .}' >"$FAKE_GH/runs.json"; }
verify() { GITHUB_SHA=${SHA:-$main_sha} GITHUB_REPOSITORY=o/r "$repo/scripts/release-verify.sh" "$@"; }

run 1 success | checks
succeeds "verify: good tag" verify v1.2.3
succeeds "verify: dry run" verify --format-only
rejects "verify: tag != VERSION" "tag does not match" verify v1.2.4
: | checks
rejects "verify: ci absent" "latest ci check for this commit: absent" verify v1.2.3
run 1 failure | checks
rejects "verify: ci failure" "latest ci check for this commit: failure" verify v1.2.3
{ run 1 success; run 2 failure; } | checks
rejects "verify: older success, later failure" "latest ci check for this commit: failure" verify v1.2.3
{ run 1 success; run 2 ""; } | checks
rejects "verify: later run unfinished" "unfinished" verify v1.2.3
run 1 success other-app | checks
rejects "verify: check from another app" "absent" verify v1.2.3
run 1 success github-actions 0000000000000000000000000000000000000000 | checks
rejects "verify: check for another commit" "absent" verify v1.2.3
run 1 success github-actions "$main_sha" lint | checks
rejects "verify: check with another name" "absent" verify v1.2.3

git -C "$repo" checkout -q -b side
git -C "$repo" -c commit.gpgsign=false commit -qm side --allow-empty
side_sha=$(git -C "$repo" rev-parse HEAD)
run 1 success github-actions "$side_sha" | checks
SHA=$side_sha rejects "verify: commit not on main" "commit is not on main" verify v1.2.3
git -C "$repo" checkout -q main
run 1 success | checks

changelog=$(cat "$repo/CHANGELOG.md")
sed -i 's/^## \[1\.2\.3\].*/## [1.2.3] - Unreleased/' "$repo/CHANGELOG.md"
rejects "verify: unreleased section" "needs a release date" verify v1.2.3
succeeds "verify: dry run allows unreleased" verify --format-only
sed -i 's/^## \[1\.2\.3\].*/## [1.2.3] - 2026-02-30/' "$repo/CHANGELOG.md"
rejects "verify: impossible date" "needs a release date" verify v1.2.3
sed -i 's/^## \[1\.2\.3\]/## [9.9.9]/' "$repo/CHANGELOG.md"
rejects "verify: missing changelog section" "no section" verify v1.2.3
printf '%s\n' "$changelog" >"$repo/CHANGELOG.md"
echo 1.2 >"$repo/VERSION"
rejects "verify: malformed VERSION" "VERSION must be" verify v1.2
echo 1.2.3 >"$repo/VERSION"

# --- release-sign.sh ---
apk() { # output package versionName versionCode debuggable
  cat >"$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$2">
  <application android:hasCode="false" android:debuggable="$5"/>
</manifest>
XML
  "$tools/aapt2" link -o "$1" -I "$android_jar" --manifest "$tmp/AndroidManifest.xml" \
    --min-sdk-version 29 --target-sdk-version 36 --version-name "$3" --version-code "$4"
}
keystore() { # file dname
  STORE_PASS=$password keytool -genkeypair -keystore "$1" -storetype PKCS12 -storepass:env STORE_PASS \
    -alias release -keyalg RSA -keysize 2048 -validity 2 -dname "$2" 2>/dev/null
}
fingerprint() {
  STORE_PASS=$password keytool -exportcert -keystore "$1" -storepass:env STORE_PASS -alias release 2>/dev/null |
    sha256sum | cut -d' ' -f1
}
password=throwaway-$RANDOM$RANDOM$RANDOM
keystore "$tmp/good.p12" "CN=Nebula test"
keystore "$tmp/other.p12" "CN=Other test"
keystore "$tmp/debug.p12" "CN=Android Debug,O=Android,C=US"
good_cert=$(fingerprint "$tmp/good.p12")

apk "$tmp/good.apk" "$APP_ID" 1.2.3 1002003 false
apk "$tmp/version.apk" "$APP_ID" 1.2.4 1002004 false
apk "$tmp/code.apk" "$APP_ID" 1.2.3 7 false
apk "$tmp/package.apk" io.example.other 1.2.3 1002003 false
apk "$tmp/debuggable.apk" "$APP_ID" 1.2.3 1002003 true

sign() { # apk keystore certificate [digest]
  rm -rf "$tmp/signed"
  RELEASE_KEYSTORE_BASE64=$(base64 -w0 "$2") RELEASE_KEYSTORE_PASSWORD=$password RELEASE_KEY_PASSWORD=$password \
    RELEASE_KEY_ALIAS=release RELEASE_CERT_SHA256=$3 \
    "$repo/scripts/release-sign.sh" "$1" "${4:-$(sha256sum "$1" | cut -d' ' -f1)}" "$tmp/signed"
}
refuses() { # name message sign-args...
  rejects "$@"
  [[ ! -e $tmp/signed ]] || fail "$1: left output behind"
}

succeeds "sign: good path" sign "$tmp/good.apk" "$tmp/good.p12" "$good_cert"
if grep -qF "$password" "$tmp/out"; then fail "sign: password in output"; fi
succeeds "sign: checksum file matches" bash -c "cd '$tmp/signed' && sha256sum -c SHA256SUMS"
cp -R "$tmp/signed" "$tmp/published"
colons=$(sed 's/../&:/g; s/:$//' <<<"${good_cert^^}")
succeeds "sign: fingerprint with colons" sign "$tmp/good.apk" "$tmp/good.p12" "$colons"
refuses "sign: wrong certificate" "does not match RELEASE_CERT_SHA256" sign "$tmp/good.apk" "$tmp/other.p12" "$good_cert"
refuses "sign: debug certificate" "debug certificate" \
  sign "$tmp/good.apk" "$tmp/debug.p12" "$(fingerprint "$tmp/debug.p12")"
refuses "sign: wrong version name" "package or version differs" sign "$tmp/version.apk" "$tmp/good.p12" "$good_cert"
refuses "sign: wrong version code" "package or version differs" sign "$tmp/code.apk" "$tmp/good.p12" "$good_cert"
refuses "sign: wrong package" "package or version differs" sign "$tmp/package.apk" "$tmp/good.p12" "$good_cert"
refuses "sign: debuggable APK" "APK is debuggable" sign "$tmp/debuggable.apk" "$tmp/good.p12" "$good_cert"
refuses "sign: digest mismatch" "does not match its SHA-256" \
  sign "$tmp/good.apk" "$tmp/good.p12" "$good_cert" "$(printf '0%.0s' {1..64})"

rm -rf "$tmp/signed"
for secret in RELEASE_KEYSTORE_BASE64 RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD RELEASE_KEY_ALIAS RELEASE_CERT_SHA256; do
  refuses "sign: missing $secret" "$secret is not set" env \
    RELEASE_KEYSTORE_BASE64=x RELEASE_KEYSTORE_PASSWORD=x RELEASE_KEY_PASSWORD=x RELEASE_KEY_ALIAS=x \
    RELEASE_CERT_SHA256=x "$secret=" "$repo/scripts/release-sign.sh" "$tmp/good.apk" x "$tmp/signed"
done

# --- release-publish.sh ---
digest=$(cut -d' ' -f1 "$tmp/published/SHA256SUMS")
publish() { # directory digest
  : >"$FAKE_GH/calls"
  GITHUB_REF_NAME=v1.2.3 GITHUB_SHA=$main_sha GITHUB_REPOSITORY=o/r "$repo/scripts/release-publish.sh" "$@"
}
refuses_publish() { # name message args...
  rejects "$@"
  if grep -q '^release create' "$FAKE_GH/calls"; then fail "$1: created a release"; fi
}
echo "$main_sha" >"$FAKE_GH/tag-sha"
succeeds "publish: good path" publish "$tmp/published" "$digest"
succeeds "publish: creates the release" grep -q '^release create v1.2.3 ' "$FAKE_GH/calls"
touch "$FAKE_GH/exists"
refuses_publish "publish: existing release" "already exists" publish "$tmp/published" "$digest"
rm "$FAKE_GH/exists"
echo "$side_sha" >"$FAKE_GH/tag-sha"
refuses_publish "publish: moved tag" "tag moved" publish "$tmp/published" "$digest"
echo "$main_sha" >"$FAKE_GH/tag-sha"
refuses_publish "publish: other digest" "differs from the signing job" publish "$tmp/published" 0000
echo tampered >>"$tmp/published/nebula-mobile-1.2.3.apk"
refuses_publish "publish: tampered APK" "does not match SHA256SUMS" publish "$tmp/published" "$digest"

# --- check-apk.sh ---
mkdir -p "$tmp/java/mockwebserver3" "$tmp/java/app"
echo 'package app; public class Main {}' >"$tmp/java/app/Main.java"
echo 'package mockwebserver3; public class MockWebServer {}' >"$tmp/java/mockwebserver3/MockWebServer.java"
javac --release 17 -d "$tmp/classes" "$tmp/java/app/Main.java" "$tmp/java/mockwebserver3/MockWebServer.java"
release_apk() { # output extra-manifest-xml class-files...
  local out=$1 extra=$2 p
  shift 2
  {
    echo "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$APP_ID\">"
    for p in ACCESS_NETWORK_STATE FOREGROUND_SERVICE FOREGROUND_SERVICE_DATA_SYNC INTERNET POST_NOTIFICATIONS WAKE_LOCK; do
      echo "<uses-permission android:name=\"android.permission.$p\"/>"
    done
    echo "<uses-permission android:name=\"$APP_ID.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION\"/>"
    echo "<application ${APP_ATTRS:-}><activity android:name=\".Main\" android:exported=\"true\"/>$extra</application></manifest>"
  } >"$tmp/AndroidManifest.xml"
  "$tools/aapt2" link -o "$out" -I "$android_jar" --manifest "$tmp/AndroidManifest.xml" --min-sdk-version 29
  rm -rf "$tmp/dex"
  mkdir "$tmp/dex"
  "$tools/d8" --min-api 29 --output "$tmp/dex" "$@"
  jar uf "$out" -C "$tmp/dex" classes.dex
}
main_class=$tmp/classes/app/Main.class
release_apk "$tmp/ok.apk" "" "$main_class"
release_apk "$tmp/fixture.apk" "" "$main_class" "$tmp/classes/mockwebserver3/MockWebServer.class"
release_apk "$tmp/service.apk" '<service android:name=".S" android:exported="true"/>' "$main_class"
release_apk "$tmp/permission.apk" \
  '</application><uses-permission android:name="android.permission.CAMERA"/><application>' "$main_class"
succeeds "apk: good release" "$scripts/check-apk.sh" "$tmp/ok.apk"
APP_ATTRS='android:debuggable="true"' release_apk "$tmp/debug-build.apk" "" "$main_class"
rejects "apk: debuggable" "APK is debuggable" "$scripts/check-apk.sh" "$tmp/debug-build.apk"
rejects "apk: fixture class" "test fixtures" "$scripts/check-apk.sh" "$tmp/fixture.apk"
rejects "apk: second exported component" "must be exported" "$scripts/check-apk.sh" "$tmp/service.apk"
rejects "apk: extra permission" "permissions differ" "$scripts/check-apk.sh" "$tmp/permission.apk"

[[ $failures -eq 0 ]] || die "$failures release test(s) failed"
echo "release tests: ok"
