#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 1 || $# -gt 2 || ! $1 =~ ^2\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
  echo 'Usage: check-central-release.sh VERSION [EXPECTED_SHA]' >&2
  exit 1
fi
version=$1
expected=${2:-}
if [[ -n $expected && ! $expected =~ ^[0-9a-f]{40}$ ]]; then
  echo 'Expected SHA must be a full lowercase commit SHA' >&2
  exit 1
fi
jar=$(mktemp "${TMPDIR:-/tmp}/central-release.XXXXXXXX")
manifest=$(mktemp "${TMPDIR:-/tmp}/central-manifest.XXXXXXXX")
trap 'rm -f "$jar" "$manifest"' EXIT
url="https://repo.maven.apache.org/maven2/io/vanslog/testcontainers-meilisearch/$version/testcontainers-meilisearch-$version.jar"
if ! status=$(curl --silent --show-error --location --proto '=https' --proto-redir '=https' \
  --connect-timeout 5 --max-time 30 --retry 2 --retry-max-time 35 \
  --output "$jar" --write-out '%{http_code}' "$url"); then
  echo 'Central artifact request failed' >&2
  exit 1
fi
case "$status" in
  404) echo 'deploy=true'; exit 0 ;;
  200) ;;
  *) echo "Unexpected Central HTTP status: $status" >&2; exit 1 ;;
esac
if [[ -z $expected ]]; then
  echo 'Artifact already exists; expected release SHA is required' >&2
  exit 1
fi
if ! unzip -p "$jar" META-INF/MANIFEST.MF > "$manifest"; then
  echo 'Cannot read Central artifact manifest' >&2
  exit 1
fi
# Manifest continuation lines begin with a single space. Only the main section
# is authoritative; named entry sections must not provide the release SHA.
if ! awk -v expected="$expected" '
  function check() {
    if (name == "Release-Commit") { count++; if (value != expected) bad = 1 }
  }
  { sub(/\r$/, "") }
  /^$/ { check(); done = 1; exit }
  /^ / { value = value substr($0, 2); next }
  { check(); pos = index($0, ": "); name = pos ? substr($0, 1, pos - 1) : ""; value = pos ? substr($0, pos + 2) : "" }
  END { if (!done) check(); if (count != 1 || bad) exit 1 }
' "$manifest"; then
  echo 'Central artifact Release-Commit does not match expected SHA' >&2
  exit 1
fi
echo 'deploy=false'
