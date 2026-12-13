#!/usr/bin/env bash
set -euo pipefail

verify_archive() {
  printf '%s  %s\n' "$SHA256" "$1" | sha256sum --check --strict --status
}

if [[ -f "$ARCHIVE" && ! -L "$ARCHIVE" ]] && verify_archive "$ARCHIVE"; then
  echo "Using cached JaCoCo $VERSION"
else
  tmp=$(mktemp "$RUNNER_TEMP/jacoco.XXXXXXXX")
  trap 'rm -f -- "$tmp"' EXIT
  # The initial request plus five retries for transient failures including HTTP 429.
  curl --disable --proto '=https' --proto-redir '=https' --fail --silent --show-error --location \
    --retry 5 --retry-delay 60 --retry-connrefused --connect-timeout 10 --max-time 60 \
    --output "$tmp" -- "https://github.com/jacoco/jacoco/releases/download/v$VERSION/jacoco-$VERSION.zip"
  verify_archive "$tmp" || { echo "::error::JaCoCo SHA-256 verification failed" >&2; exit 1; }
  mv -fT -- "$tmp" "$ARCHIVE"
fi

stage="$RUNNER_TEMP/jacoco-tools"
mkdir -p "$stage"
unzip -jo "$ARCHIVE" lib/jacocoagent.jar lib/jacococli.jar -d "$stage"
test -s "$stage/jacocoagent.jar"
test -s "$stage/jacococli.jar"
