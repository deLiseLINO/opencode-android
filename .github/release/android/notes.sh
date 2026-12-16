#!/usr/bin/env bash
set -euo pipefail

base=v${1%-*}
last=$2
repo=anomalyco/opencode-mobile

printf 'Based on [OpenCode Mobile for Android %s](https://github.com/%s/releases/tag/android/%s).\n\n' "$base" "$repo" "$base"
if [[ ${last%-*} != "$base" ]]; then
  gh api "repos/$repo/releases/tags/android%2F$base" | jq -r --arg tag "android/$base" '
    if .tag_name == $tag and .draft == false and .prerelease == false then .body // empty
    else error("Expected a published stable release for \($tag)") end'
  echo
fi

if [[ -n $last ]]; then
  changes=$(git log --first-parent --format=%s "$last..HEAD" -- android/ ':!android/docs/' ':!android/*.md' |
    sed -E '
      /^(chore|ci|docs|test|build)(\([^)]*\))?!?:/d
      s/^(feat|fix|perf|refactor|style)(\([^)]*\))?!?: *//
      s/^./- \u&/
    ')
  if [[ -n $changes ]]; then
    printf '## Custom changes\n\n%s\n\n' "$changes"
  fi
fi

echo '---'
echo 'Unofficial Android 13+ build. Installs alongside the official app.'
