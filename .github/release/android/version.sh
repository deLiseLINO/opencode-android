#!/usr/bin/env bash
set -euo pipefail

upstream=$(cat .github/android-upstream)
[[ $upstream =~ ^[0-9a-f]{40}$ ]]

# Imported Android changes are squash commits, so the upstream revision may not be in HEAD's history.
git fetch --no-tags https://github.com/anomalyco/opencode-mobile.git \
  'refs/heads/dev:refs/upstream/dev' 'refs/tags/android/v*:refs/upstream/android/v*'
git merge-base --is-ancestor "$upstream" refs/upstream/dev
tags=$(git for-each-ref --merged="$upstream" --sort=version:refname \
  --format='%(refname:strip=3)' refs/upstream/android/)
base=$(sed -nE 's/^v([0-9]+\.[0-9]+\.[0-9]+)$/\1/p' <<< "$tags" | tail -1)
if [[ -z $base ]]; then
  echo "No upstream Android release found for $upstream" >&2
  exit 1
fi

revision=0
while read -r tag; do
  suffix=${tag##*-}
  if [[ $suffix =~ ^[1-9][0-9]*$ ]] && (( suffix > revision )); then
    revision=$suffix
  fi
done < <(git tag --list "v$base-*")
echo "$base-$((revision + 1))"
