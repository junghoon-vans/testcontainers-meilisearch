#!/usr/bin/env bash
set -euo pipefail

release=${1:-}
main=${2:-}
if [[ ! "$release" =~ ^[0-9a-f]{40}$ || ! "$main" =~ ^[0-9a-f]{40}$ ]] ||
   ! git merge-base --is-ancestor "$release" "$main"; then
  echo 'main does not contain the release commit' >&2
  exit 1
fi

if git diff --quiet "$release" "$main" -- pom.xml; then
  echo release
  exit 0
fi

last=$(git log -1 --format=%H "$main" -- pom.xml)
parent=$(git rev-parse "$last^")
if [[ "$(git rev-list --parents -n 1 "$last")" != "$last $parent" ||
      "$(git show -s --format=%s "$last")" != 'Prepare next development iteration.' ||
      "$(git diff-tree --no-commit-id --name-only -r "$last")" != pom.xml ]] ||
   ! git merge-base --is-ancestor "$release" "$parent" ||
   ! git diff --quiet "$release" "$parent" -- pom.xml; then
  echo 'main POM changed outside the release workflow' >&2
  exit 1
fi

expected=$(mktemp)
trap 'rm -f "$expected"' EXIT
git show "$release:pom.xml" > "$expected"
node "$(dirname "$0")/release-finalization.mjs" rewrite "$expected" > /dev/null
if ! git show "$main:pom.xml" | cmp -s - "$expected"; then
  echo 'main POM does not match the planned next snapshot' >&2
  exit 1
fi
echo snapshot
