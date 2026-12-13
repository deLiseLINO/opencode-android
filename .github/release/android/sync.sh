#!/usr/bin/env bash
set -euo pipefail

base=$(cat .github/android-upstream)
[[ $base =~ ^[0-9a-f]{40}$ ]]
git fetch --no-tags https://github.com/anomalyco/opencode-mobile.git refs/heads/dev
target=${1:-$(git rev-parse FETCH_HEAD)}
[[ $target =~ ^[0-9a-f]{40}$ ]]
git merge-base --is-ancestor "$base" "$target"
git merge-base --is-ancestor "$target" FETCH_HEAD

if git diff --quiet "$base" "$target" -- android; then
  exit 0
fi

git diff --binary --no-renames "$base" "$target" -- android | git apply --3way --index
echo "$target" > .github/android-upstream
git add .github/android-upstream
git diff --cached --check
