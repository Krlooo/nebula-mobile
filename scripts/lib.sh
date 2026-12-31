# shellcheck shell=bash
# Shared helpers. Source this file; do not run it.

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
APP_ID=io.github.krlooo.nebula
export ROOT APP_ID

die() {
  printf 'error: %s\n' "$*" >&2
  exit 1
}

build_tools() {
  : "${ANDROID_HOME:?ANDROID_HOME is not set}"
  printf '%s/build-tools/36.0.0' "$ANDROID_HOME"
}

# Prints the version in VERSION; same rule as app/build.gradle.kts.
read_version() {
  local v
  v=$(<"$ROOT/VERSION")
  v=${v#"${v%%[![:space:]]*}"} # trim the ends only
  v=${v%"${v##*[![:space:]]}"}
  [[ $v =~ ^(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$ ]] ||
    die "VERSION must be X.Y.Z with minor and patch below 1000"
  local code
  code=$(version_code "$v")
  ((code >= 1 && code <= 2100000000)) || die "VERSION $v gives an invalid versionCode $code"
  printf '%s' "$v"
}

version_code() {
  local major minor patch
  IFS=. read -r major minor patch <<<"$1"
  printf '%d' $((major * 1000000 + minor * 1000 + patch))
}
