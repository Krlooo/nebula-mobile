#!/usr/bin/env bash
# Single entry point for local and CI checks.
# usage: check.sh lint-repo|app|release|all
# LINT_TOOLS_DIR may point to the output of install-lint-tools.sh to avoid a new download.
set -euo pipefail

# shellcheck source=scripts/lib.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

lint_tools_tmp=
trap '[[ -z $lint_tools_tmp ]] || rm -rf "$lint_tools_tmp"' EXIT

lint_repo() {
  local tools=${LINT_TOOLS_DIR:-} failed=0 hits f
  if [[ -z $tools ]]; then
    lint_tools_tmp=$(mktemp -d)
    tools=$lint_tools_tmp
    "$ROOT/scripts/install-lint-tools.sh" "$tools"
  fi
  tools=$(cd "$tools" && pwd)
  cd "$ROOT"

  "$tools/actionlint" -shellcheck "$tools/shellcheck" || failed=1
  "$tools/shellcheck" -x scripts/*.sh || failed=1

  # Tracked files, plus new files that are not ignored.
  # NUL-delimited, because git quotes unusual names in line output.
  while IFS= read -r -d '' f; do
    [[ -f $f ]] || continue
    if grep -qE -e '-----BEGIN [A-Z ]*PRIVATE KEY-----' -- "$f"; then
      echo "private key in $f" >&2
      failed=1
    fi
  done < <(git ls-files -z --cached --others --exclude-standard)
  wait $! || die "git ls-files failed"

  # .gitignore lists signing material, environment files and builds; a forced add must not pass.
  hits=$(git ls-files --cached --ignored --exclude-standard)
  if [[ -n $hits ]]; then
    printf 'tracked files that .gitignore excludes:\n%s\n' "$hits" >&2
    failed=1
  fi

  [[ -d app/src/main ]] || die "app/src/main is missing"
  if grep -rnE 'android\.util\.(Log|\*)|(^|[^[:alnum:]_])println[[:space:]]*\(|printStackTrace|System\.(out|err)' app/src/main; then
    echo "app/src/main must not log or print" >&2
    failed=1
  fi

  local action_dirs=(.github/workflows)
  [[ ! -d .github/actions ]] || action_dirs+=(.github/actions)
  if hits=$(grep -rnE 'uses:' "${action_dirs[@]}" |
    grep -vE 'uses:[[:space:]]+(\./[^[:space:]]+|[^@[:space:]]+@[0-9a-f]{40})([[:space:]]+#.*)?$'); then
    printf 'actions not pinned to a commit SHA:\n%s\n' "$hits" >&2
    failed=1
  fi
  if grep -rn 'pull_request_target' .github/workflows; then
    echo "pull_request_target is not allowed" >&2
    failed=1
  fi

  # The one required check must wait for every other job. Only the inline list form of needs is accepted.
  local jobs needs
  jobs=$(awk '/^[^ #]/ { inside = /^jobs:/; next }
    inside && /^  [^ #]/ { sub(/:.*/, ""); sub(/^  /, ""); if ($0 != "ci") print }' .github/workflows/ci.yml | sort)
  needs=$(sed -n '/^  ci:/,$ s/^    needs: \[\(.*\)\]$/\1/p' .github/workflows/ci.yml | tr -d ' ' | tr ',' '\n' | sort)
  if [[ -z $needs || $needs != "$jobs" ]]; then
    printf 'needs of the ci job must list every other job:\n%s\n' "$jobs" >&2
    failed=1
  fi

  echo "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8  gradle/wrapper/gradle-wrapper.jar" |
    sha256sum -c --quiet - || failed=1

  [[ $failed -eq 0 ]] || die "lint-repo failed"
  echo "lint-repo: ok"
}

app() {
  cd "$ROOT"
  ./gradlew --no-daemon :app:lintDebug :app:lintRelease :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
  "$ROOT/scripts/check-apk.sh" app/build/outputs/apk/release/app-release-unsigned.apk
}

release() {
  "$ROOT/scripts/test-release.sh"
}

case ${1:-} in
  lint-repo) lint_repo ;;
  app) app ;;
  release) release ;;
  all)
    lint_repo
    release
    app
    ;;
  *)
    echo "usage: $0 lint-repo|app|release|all" >&2
    exit 2
    ;;
esac
