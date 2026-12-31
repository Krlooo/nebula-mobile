#!/usr/bin/env bash
# usage: release-sign.sh <unsigned apk> <expected sha256> <output directory>
# Writes nebula-mobile-X.Y.Z.apk and SHA256SUMS only if every check passes.
# Environment: RELEASE_KEYSTORE_BASE64 (PKCS12), RELEASE_KEYSTORE_PASSWORD, RELEASE_KEY_PASSWORD,
# RELEASE_KEY_ALIAS, RELEASE_CERT_SHA256.
set -euo pipefail
set +x
umask 077

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

[[ $# -eq 3 ]] || die "usage: release-sign.sh <unsigned apk> <sha256> <output directory>"
unsigned=$1 digest=$2 out=$3

for name in RELEASE_KEYSTORE_BASE64 RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD RELEASE_KEY_ALIAS RELEASE_CERT_SHA256; do
  [[ -n ${!name:-} ]] || die "$name is not set"
done
# No child process inherits the secrets; only apksigner sign gets the passwords.
export -n RELEASE_KEYSTORE_BASE64 RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD
expected=$(tr -d ': \n' <<<"$RELEASE_CERT_SHA256" | tr 'A-F' 'a-f')
[[ $expected =~ ^[0-9a-f]{64}$ ]] || die "RELEASE_CERT_SHA256 is not a SHA-256 fingerprint"

[[ -f $unsigned && $(sha256sum <"$unsigned") == "$digest  -" ]] || die "unsigned APK does not match its SHA-256"
version=$(read_version)
tools=$(build_tools)

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

printf '%s' "$RELEASE_KEYSTORE_BASE64" | base64 -d >"$tmp/key.p12" || die "keystore is not valid base64"
unset RELEASE_KEYSTORE_BASE64

"$tools/zipalign" -P 16 -f 4 "$unsigned" "$tmp/aligned.apk"
RELEASE_KEYSTORE_PASSWORD=$RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD=$RELEASE_KEY_PASSWORD \
  "$tools/apksigner" sign --ks "$tmp/key.p12" --ks-type PKCS12 --ks-key-alias "$RELEASE_KEY_ALIAS" \
  --ks-pass env:RELEASE_KEYSTORE_PASSWORD --key-pass env:RELEASE_KEY_PASSWORD \
  --alignment-preserved true --v4-signing-enabled false \
  --out "$tmp/signed.apk" "$tmp/aligned.apk"

certs=$("$tools/apksigner" verify --print-certs "$tmp/signed.apk")
! grep -qE 'certificate DN:.*CN=Android Debug' <<<"$certs" || die "debug certificate"
actual=$(sed -n 's/.*certificate SHA-256 digest: //p' <<<"$certs" | sort -u)
[[ $actual == "$expected" ]] || die "signing certificate does not match RELEASE_CERT_SHA256"

badging=$("$tools/aapt2" dump badging "$tmp/signed.apk")
wanted="package: name='$APP_ID' versionCode='$(version_code "$version")' versionName='$version'"
[[ $(head -n1 <<<"$badging") == "$wanted"* ]] || die "APK package or version differs; wanted $wanted"
! grep -q '^application-debuggable' <<<"$badging" || die "APK is debuggable"
! grep -q '^testOnly=' <<<"$badging" || die "APK is test-only"

mkdir -p "$out"
name="nebula-mobile-$version.apk"
cp "$tmp/signed.apk" "$out/$name"
(cd "$out" && sha256sum "$name" >SHA256SUMS)
chmod 644 "$out/$name" "$out/SHA256SUMS"
echo "signed $name"
