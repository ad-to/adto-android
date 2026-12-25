#!/usr/bin/env bash
# Copy the files every AdTo SDK shares from flutter_adto, which holds the
# originals, or check that the copies are still the same byte for byte:
#
#   - app.adto.core, the framework-free device reads, and its tests
#   - the R8 rules for what those reads look up by name, and the script that
#     checks them on a release APK
#   - the golden server answers (wire/) and the link cases (url-cases.json)
#
# The files come from the commit in tool/flutter_adto.commit, never from the
# clone's working tree. Never edit a copy: change flutter_adto first, then put
# the new commit in that file and run this.
#
#   tool/sync_shared.sh            copy
#   tool/sync_shared.sh --check    exit 1 when a file differs, is missing or is extra
#   FLUTTER_ADTO_REPO=... tool/sync_shared.sh    a clone that is not ../flutter_adto
#
# Exit 2: the originals could not be read. That is a failure, not a skip.
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
source_repo="${FLUTTER_ADTO_REPO:-$here/../flutter_adto}"
commit="$(tr -d '[:space:]' < "$here/tool/flutter_adto.commit")"
mode="${1:-copy}"

case "$mode" in
  copy | --check) ;;
  *) echo "usage: $0 [--check]" >&2; exit 2 ;;
esac
[[ "$commit" =~ ^[0-9a-f]{40}$ ]] || { echo "tool/flutter_adto.commit must hold one full commit id" >&2; exit 2; }
git -C "$source_repo" cat-file -e "$commit^{commit}" 2>/dev/null || {
  echo "flutter_adto commit $commit not found in $source_repo (clone or fetch it, or set FLUTTER_ADTO_REPO)" >&2
  exit 2
}

# "<folder in flutter_adto>|<folder here>|<file name pattern>". A folder here
# holds no other file that matches the pattern.
folders=(
  "android/src/main/kotlin/app/adto/core|adto/src/main/kotlin/app/adto/core|*.kt"
  "android/src/test/kotlin/app/adto/core|adto/src/test/kotlin/app/adto/core|*.kt"
  "test/fixtures/wire|adto/src/test/resources/fixtures/wire|*.json"
  "test/fixtures|adto/src/test/resources/fixtures|url-cases.json"
)
# "<file in flutter_adto>|<file here>"
files=(
  "android/consumer-rules.pro|adto/consumer-rules.pro"
  "tool/check_r8_keeps.sh|tool/check_r8_keeps.sh"
)

for folder in "${folders[@]}"; do
  IFS='|' read -r from to pattern <<<"$folder"
  found=0
  while IFS= read -r path; do
    name="${path##*/}"
    # shellcheck disable=SC2053 # the pattern is meant to match as a pattern
    [[ "$name" == $pattern ]] || continue
    files+=("$path|$to/$name")
    found=1
  done < <(git -C "$source_repo" ls-tree --name-only "$commit" "$from/")
  [ "$found" -eq 1 ] || { echo "no $pattern in $from at $commit" >&2; exit 2; }
done

problems=0
problem() {
  echo "$1"
  problems=$((problems + 1))
}

# What is here and not in flutter_adto.
for folder in "${folders[@]}"; do
  IFS='|' read -r _ to pattern <<<"$folder"
  while IFS= read -r local_file; do
    local_file="${local_file#"$here/"}"
    case "$(printf '%s\n' "${files[@]}")"$'\n' in
      *"|$local_file"$'\n'*) continue ;;
    esac
    if [ "$mode" = copy ]; then rm "$here/$local_file"; else problem "extra: $local_file"; fi
  done < <(find "$here/$to" -maxdepth 1 -type f -name "$pattern" 2>/dev/null || true)
done

for file in "${files[@]}"; do
  IFS='|' read -r from to <<<"$file"
  blob="$(git -C "$source_repo" rev-parse --verify --quiet "$commit:$from")" || {
    echo "no $from at $commit" >&2
    exit 2
  }
  if [ "$mode" = copy ]; then
    mkdir -p "$(dirname "$here/$to")"
    git -C "$source_repo" cat-file blob "$blob" > "$here/$to"
  elif [ ! -f "$here/$to" ]; then
    problem "missing: $to"
  elif ! git -C "$source_repo" cat-file blob "$blob" | cmp -s - "$here/$to"; then
    problem "differs: $to"
  fi
done

if [ "$mode" = copy ]; then
  chmod +x "$here/tool/check_r8_keeps.sh"
  echo "copied ${#files[@]} files from flutter_adto $commit"
elif [ "$problems" -gt 0 ]; then
  echo "$problems of the shared files do not match flutter_adto $commit" >&2
  exit 1
else
  echo "${#files[@]} shared files match flutter_adto $commit"
fi
