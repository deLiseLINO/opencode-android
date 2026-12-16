#!/usr/bin/env bash
set -euo pipefail

base=$(cat .github/android-upstream)
[[ $base =~ ^[0-9a-f]{40}$ ]]
repo=anomalyco/opencode-mobile
if [[ $# == 0 ]]; then
  tag=$(gh api --paginate "repos/$repo/releases?per_page=100" \
    --jq '.[] | select(.draft == false and .prerelease == false) | .tag_name' |
    grep -E '^android/v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1)
  ref=refs/tags/$tag
else
  ref=$1
  [[ $ref =~ ^[0-9a-f]{40}$ ]]
fi
git fetch --no-tags "https://github.com/$repo.git" "$ref"
target=$(git rev-parse 'FETCH_HEAD^{commit}')
if ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  git fetch --no-tags "https://github.com/$repo.git" "$base"
fi

# A previous build may already include changes beyond the last stable release.
if git merge-base --is-ancestor "$target" "$base"; then
  exit 0
fi
git merge-base --is-ancestor "$base" "$target"

git diff --binary --no-renames "$base" "$target" -- android | git apply --allow-empty --3way --index
echo "$target" > .github/android-upstream
git add .github/android-upstream
git diff --cached --check
