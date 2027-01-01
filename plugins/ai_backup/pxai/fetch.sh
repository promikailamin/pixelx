#!/bin/sh
# Shallow, sparse checkout of the source repositories: Java and layout XML only.
set -e
OUT=${1:?usage: fetch.sh <dir> [list]}
LIST=${2:-$(cd "$(dirname "$0")/.." && pwd)/data/sources.txt}
grep -v '^#' "$LIST" | while read -r repo licence; do
  d="$OUT/$(basename "$repo")"
  [ -d "$d" ] && continue
  git clone -q --depth 1 --filter=blob:none --no-checkout "https://github.com/$repo" "$d"
  git -C "$d" sparse-checkout set --no-cone '*.java' '**/res*/layout*/*.xml' '/LICENSE*' '/NOTICE*'
  git -C "$d" checkout -q
  echo "$repo $(git -C "$d" rev-parse HEAD) $(du -sh "$d" | cut -f1)"
done
