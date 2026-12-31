#!/usr/bin/env bash
# Downloads the pinned actionlint and shellcheck (Linux x86_64) into a directory.
set -euo pipefail

[[ $# -eq 1 ]] || { echo "usage: $0 <directory>" >&2; exit 2; }
mkdir -p "$1"
dest=$(cd "$1" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

fetch() { # url sha256 file
  curl -fsSL --proto '=https' --retry 3 -o "$tmp/$3" "$1"
  echo "$2  $tmp/$3" | sha256sum -c --quiet -
}

fetch https://github.com/rhysd/actionlint/releases/download/v1.7.12/actionlint_1.7.12_linux_amd64.tar.gz \
  8aca8db96f1b94770f1b0d72b6dddcb1ebb8123cb3712530b08cc387b349a3d8 actionlint.tar.gz
fetch https://github.com/koalaman/shellcheck/releases/download/v0.12.0/shellcheck-v0.12.0.linux.x86_64.tar.xz \
  28827970d4166f58329182a0593f506ea54b40e34f18414ff43392baff9dc754 shellcheck.tar.xz

tar -xzf "$tmp/actionlint.tar.gz" -C "$dest" actionlint
tar -xJf "$tmp/shellcheck.tar.xz" -C "$dest" --strip-components=1 shellcheck-v0.12.0/shellcheck
