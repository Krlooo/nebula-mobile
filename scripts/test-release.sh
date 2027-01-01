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
  "release create") exit 0 ;;
  "api --paginate")
    if [[ $3 == 'repos/o/r/releases?per_page=100' && $4 == --jq ]]; then
      [[ ! -e $FAKE_GH/lookup-error ]] || exit 1
      jq -r "$5" "$FAKE_GH/releases.json"
      exit
    fi
    # Only the push runs of ci.yml on main for one commit are answered.
    [[ $3 =~ ^repos/o/r/actions/workflows/ci\.yml/runs\?head_sha=[0-9a-f]{40}\&event=push\&branch=main\&per_page=100$ ]] || exit 98
    cat "$FAKE_GH/runs.json"
    ;;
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
run() { # id conclusion [event] [branch] [sha] [path]; an empty conclusion means still running
  jq -n --argjson id "$1" --arg c "$2" --arg event "${3:-push}" --arg branch "${4:-main}" --arg sha "${5:-$main_sha}" \
    --arg path "${6:-.github/workflows/ci.yml}" \
    '{id: $id, event: $event, head_branch: $branch, head_sha: $sha, path: $path,
      status: (if $c == "" then "in_progress" else "completed" end),
      conclusion: (if $c == "" then null else $c end)}'
}
runs() { jq -s '{total_count: length, workflow_runs: .}' >"$FAKE_GH/runs.json"; }
verify() { GITHUB_SHA=${SHA:-$main_sha} GITHUB_REPOSITORY=o/r "$repo/scripts/release-verify.sh" "$@"; }

run 1 success | runs
succeeds "verify: push run succeeded" verify v1.2.3
succeeds "verify: dry run" verify --format-only
rejects "verify: tag != VERSION" "tag does not match" verify v1.2.4
refuses_run() { # name state
  rejects "verify: $1" "latest CI push run on main for this commit: $2" verify v1.2.3
}
: | runs
refuses_run "no runs" absent
run 1 success pull_request | runs
refuses_run "only a pull_request success" absent
run 1 success push side | runs
refuses_run "push run of another branch" absent
run 1 success push main 0000000000000000000000000000000000000000 | runs
refuses_run "run of another commit" absent
run 1 success push main "$main_sha" .github/workflows/other.yml | runs
refuses_run "run of another workflow" absent
run 1 failure | runs
refuses_run "push run failed" failure
{ run 1 success; run 2 failure; } | runs
refuses_run "older success, newer failure" failure
{ run 2 failure; run 1 success; } | runs
refuses_run "newest by id, not by order" failure
{ run 1 success; run 2 ""; } | runs
refuses_run "newer run unfinished" unfinished
run 1 success | jq '.status = "queued"' | runs
refuses_run "run not completed" unfinished
{ run 1 failure; run 2 success pull_request; } | runs
refuses_run "pull_request success after push failure" failure
# gh --paginate prints one object per page.
printf '{"total_count":0,"workflow_runs":[]}\n%.0s' 1 2 >"$FAKE_GH/runs.json"
rejects "verify: empty pages" "latest CI push run on main for this commit: absent" verify v1.2.3
: >"$FAKE_GH/runs.json"
rejects "verify: empty answer" "latest CI push run on main for this commit: absent" verify v1.2.3
for answer in '{"message":"Not Found"}' 'not json' '{"workflow_runs":[{}'; do
  echo "$answer" >"$FAKE_GH/runs.json"
  succeeds "verify: malformed answer $answer" bash -c '! "$@"' _ env GITHUB_SHA="$main_sha" GITHUB_REPOSITORY=o/r \
    "$repo/scripts/release-verify.sh" v1.2.3
done

git -C "$repo" checkout -q -b side
git -C "$repo" -c commit.gpgsign=false commit -qm side --allow-empty
side_sha=$(git -C "$repo" rev-parse HEAD)
run 1 success push main "$side_sha" | runs
SHA=$side_sha rejects "verify: commit not on main" "commit is not on main" verify v1.2.3
git -C "$repo" checkout -q main
run 1 success | runs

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

# --- lib.sh version rule, same as app/build.gradle.kts ---
version_of() { # VERSION content
  printf '%s\n' "$1" >"$repo/VERSION"
  # shellcheck disable=SC2016
  bash -c 'source "$1/lib.sh"; read_version' _ "$repo/scripts"
}
for v in 0.0.1 2100.0.0 '  1.2.3 '; do succeeds "version: accepts '$v'" version_of "$v"; done
for v in 0.0.0 2100.0.1 2101.0.0 9999.999.999 '1. 2.3' $'1.2.\n3'; do
  rejects "version: rejects '$v'" "VERSION" version_of "$v"
done
echo 1.2.3 >"$repo/VERSION"

# --- release-sign.sh ---
apk() { # output package versionName versionCode debuggable [testOnly]
  cat >"$tmp/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$2">
  <application android:hasCode="false" android:debuggable="$5" android:testOnly="${6:-false}"/>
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
apk "$tmp/test-only.apk" "$APP_ID" 1.2.3 1002003 false true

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
refuses "sign: test-only APK" "APK is test-only" sign "$tmp/test-only.apk" "$tmp/good.p12" "$good_cert"
refuses "sign: digest mismatch" "does not match its SHA-256" \
  sign "$tmp/good.apk" "$tmp/good.p12" "$good_cert" "$(printf '0%.0s' {1..64})"

# Only apksigner sign may see the passwords.
spy=$tmp/sdk/build-tools/36.0.0
mkdir -p "$spy"
for tool in zipalign apksigner aapt2; do
  cat >"$spy/$tool" <<SPY
#!/usr/bin/env bash
echo "$tool \${1:-} \$(env | grep -cE '^RELEASE_(KEYSTORE_BASE64|KEYSTORE_PASSWORD|KEY_PASSWORD)=')" >>"$tmp/seen"
exec "$tools/$tool" "\$@"
SPY
  chmod +x "$spy/$tool"
done
ANDROID_HOME=$tmp/sdk succeeds "sign: with recording tools" sign "$tmp/good.apk" "$tmp/good.p12" "$good_cert"
succeeds "sign: apksigner sign gets the passwords" grep -qx 'apksigner sign 2' "$tmp/seen"
succeeds "sign: no other tool gets secrets" bash -c '! grep -v "^apksigner sign " "$1" | grep -v " 0$"' _ "$tmp/seen"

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
echo '[]' >"$FAKE_GH/releases.json"
succeeds "publish: good path" publish "$tmp/published" "$digest"
succeeds "publish: creates the release" grep -q '^release create v1.2.3 ' "$FAKE_GH/calls"
touch "$FAKE_GH/lookup-error"
refuses_publish "publish: lookup error" "cannot list releases" publish "$tmp/published" "$digest"
rm "$FAKE_GH/lookup-error"
echo '{"message":"Bad credentials"}' >"$FAKE_GH/releases.json"
refuses_publish "publish: malformed release list" "cannot list releases" publish "$tmp/published" "$digest"
echo '[{"tag_name":"v1.2.3","draft":false}]' >"$FAKE_GH/releases.json"
refuses_publish "publish: existing release" "already exists" publish "$tmp/published" "$digest"
# Two pages; the draft is on the second.
printf '[{"tag_name":"v1.2.2","draft":false}]\n[{"tag_name":"v1.2.3","draft":true}]\n' >"$FAKE_GH/releases.json"
refuses_publish "publish: existing draft" "already exists" publish "$tmp/published" "$digest"
echo '[{"tag_name":"v1.2.30","draft":false}]' >"$FAKE_GH/releases.json"
succeeds "publish: a longer tag is not the same release" publish "$tmp/published" "$digest"
echo '[]' >"$FAKE_GH/releases.json"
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
  "$tools/aapt2" link -o "$out" -I "$android_jar" --manifest "$tmp/AndroidManifest.xml" --min-sdk-version 29 \
    ${RES:+"$RES"}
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

APP_ATTRS='android:testOnly="true"' release_apk "$tmp/test-build.apk" "" "$main_class"
rejects "apk: test-only" "APK is test-only" "$scripts/check-apk.sh" "$tmp/test-build.apk"
mkdir -p "$tmp/res/values"
echo '<resources><bool name="t">true</bool></resources>' >"$tmp/res/values/bools.xml"
"$tools/aapt2" compile -o "$tmp/res.zip" "$tmp/res/values/bools.xml"
RES=$tmp/res.zip release_apk "$tmp/ref-service.apk" '<service android:name=".S" android:exported="@bool/t"/>' "$main_class"
rejects "apk: exported by resource reference" "must be exported" "$scripts/check-apk.sh" "$tmp/ref-service.apk"
RES=$tmp/res.zip APP_ATTRS='android:debuggable="@bool/t"' release_apk "$tmp/ref-debug.apk" "" "$main_class"
rejects "apk: debuggable by resource reference" "APK is debuggable" "$scripts/check-apk.sh" "$tmp/ref-debug.apk"
RES=$tmp/res.zip APP_ATTRS='android:testOnly="@bool/t"' release_apk "$tmp/ref-test.apk" "" "$main_class"
rejects "apk: test-only by resource reference" "APK is test-only" "$scripts/check-apk.sh" "$tmp/ref-test.apk"
release_apk "$tmp/private.apk" '<service android:name=".S" android:exported="false"/>' "$main_class"
succeeds "apk: unexported service" "$scripts/check-apk.sh" "$tmp/private.apk"

# The fixture type check, against a throwaway fixtures source set and names the generic pattern misses.
pkg=$tmp/java/nebula
mkdir -p "$pkg"
printf 'package %s; public class Loopback {}\n' "$APP_ID" >"$pkg/Loopback.java"
printf 'package %s; public class Holder { public static class Inner {} }\n' "$APP_ID" >"$pkg/Holder.java"
javac --release 17 -d "$tmp/classes" "$pkg/Loopback.java" "$pkg/Holder.java"
built=$tmp/classes/${APP_ID//.//}
release_apk "$tmp/named.apk" "" "$main_class" "$built/Loopback.class"
release_apk "$tmp/nested.apk" "" "$main_class" --classpath "$tmp/classes" "$built/Holder\$Inner.class"
fixtures=$repo/app/src/fixtures
mkdir -p "$fixtures"
declares() { printf '%b\n' "$1" >"$fixtures/F.kt"; }
checks() { "$repo/scripts/check-apk.sh" "$1"; }
for declaration in 'class Loopback' 'internal data class Loopback(val a: Int)' '    private object Loopback' \
  '@Suppress("unused") class Loopback' '@JvmInline value class Loopback(val a: Int)' 'sealed class S { object Loopback }'; do
  declares "$declaration"
  rejects "apk fixtures: finds '$declaration'" "fixture class Loopback" checks "$tmp/named.apk"
done
declares 'object Outer {\n    class Inner\n}'
rejects "apk fixtures: nested class" "fixture class Inner" checks "$tmp/nested.apk"
declares 'class Absent'
succeeds "apk fixtures: absent type" checks "$tmp/named.apk"
declares 'fun nothing() = Unit'
rejects "apk fixtures: no type found" "no type found" checks "$tmp/ok.apk"
rm "$fixtures/F.kt"
rejects "apk fixtures: empty directory" "no type found" checks "$tmp/ok.apk"
declares 'class Absent'
ln -s missing "$fixtures/Broken.kt"
rejects "apk fixtures: unreadable source" "no type found" checks "$tmp/ok.apk"
rm -r "$fixtures"

# --- check.sh lint-repo, with stub linters ---
mkdir -p "$tmp/lint-tools" "$repo/app/src/main" "$repo/.github/workflows" "$repo/gradle/wrapper"
for tool in actionlint shellcheck; do
  printf '#!/bin/sh\nexit 0\n' >"$tmp/lint-tools/$tool"
  chmod +x "$tmp/lint-tools/$tool"
done
cp "$ROOT/gradle/wrapper/gradle-wrapper.jar" "$repo/gradle/wrapper/"
ci=$repo/.github/workflows/ci.yml
cp "$ROOT/.github/workflows/ci.yml" "$ci"
lint() { LINT_TOOLS_DIR=$tmp/lint-tools "$repo/scripts/check.sh" lint-repo; }
succeeds "lint: clean repository" lint
sed -i 's/^    needs: \[lint, /    needs: [/' "$ci"
rejects "lint: job missing from ci needs" "needs of the ci job" lint
cp "$ROOT/.github/workflows/ci.yml" "$ci"
printf '\n  extra:\n    runs-on: ubuntu-24.04\n' >>"$ci"
rejects "lint: new job not in ci needs" "needs of the ci job" lint
sed -i '/^    needs: /d' "$ci"
rejects "lint: ci without needs" "needs of the ci job" lint
cp "$ROOT/.github/workflows/ci.yml" "$ci"
echo 'import android.util.*' >"$repo/app/src/main/A.kt"
rejects "lint: android.util wildcard import" "must not log or print" lint
rm "$repo/app/src/main/A.kt"
mkdir -p "$repo/.github/actions/a"
echo '    - uses: actions/checkout@v7' >"$repo/.github/actions/a/action.yml"
rejects "lint: unpinned action in .github/actions" "not pinned" lint
rm -r "$repo/.github/actions"

# Split so that this file does not trip the scan itself.
key_line=$(printf -- '-----BEGIN %s KEY-----' PRIVATE)
for f in key.txt 'clé.txt' 'a"b.txt' 'a\b.txt'; do
  echo "$key_line" >"$repo/$f"
  rejects "lint: private key in $f" "private key in $f" lint
  rm "$repo/$f"
done
echo '*.jks' >"$repo/.gitignore"
echo x >"$repo/store.jks"
git -C "$repo" add -f store.jks
rejects "lint: tracked but ignored file" "tracked files that .gitignore excludes" lint
git -C "$repo" rm -qf store.jks
rm "$repo/.gitignore"
echo 'on: pull_request_target' >"$repo/.github/workflows/other.yml"
rejects "lint: pull_request_target" "pull_request_target is not allowed" lint
rm "$repo/.github/workflows/other.yml"
echo x >>"$repo/gradle/wrapper/gradle-wrapper.jar"
rejects "lint: wrapper checksum" "gradle-wrapper.jar: FAILED" lint
cp "$ROOT/gradle/wrapper/gradle-wrapper.jar" "$repo/gradle/wrapper/"
succeeds "lint: clean again" lint

# The aggregate job's shell, taken from ci.yml.
gate=$(sed -n '/^  ci:$/,$p' "$ROOT/.github/workflows/ci.yml" | sed -n '/^        run: |$/,$p' | tail -n +2)
gate() { RESULTS=$1 bash -e -c "$gate"; }
succeeds "ci gate: all success" gate 'success success'
for results in '' 'success skipped' 'cancelled' 'failure success'; do
  # shellcheck disable=SC2016
  succeeds "ci gate: fails on '$results'" bash -c '! RESULTS=$1 bash -e -c "$2"' _ "$results" "$gate"
done

[[ $failures -eq 0 ]] || die "$failures release test(s) failed"
echo "release tests: ok"
