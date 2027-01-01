#!/bin/sh
# Shallow, sparse checkout of everything an Android project is made of.
OUT=${1:?usage: fetch2.sh <dir> <list>}
grep -v '^#' "$2" | while read -r repo licence; do
  d="$OUT/$(basename "$repo")"
  [ -d "$d" ] && continue
  git clone -q --depth 1 --filter=blob:none --no-checkout "https://github.com/$repo" "$d" || continue
  git -C "$d" sparse-checkout set --no-cone '*.java' '*.kt' '*.kts' '*.xml' '*.c' '*.cc' '*.cpp' '*.h' '*.hpp' \
      '*.aidl' '*.gradle' 'CMakeLists.txt' '*.mk' '*.pro' '*.json' '/LICENSE*' '/NOTICE*' '!**/res/values-*/**'
  git -C "$d" checkout -q || echo "checkout failed: $repo"
  echo "$repo $(git -C "$d" rev-parse HEAD) $(du -sh "$d" | cut -f1)"
done
