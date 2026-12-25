#!/usr/bin/env bash
# Check that the release build of r8-check kept every class and method that the
# Samsung and Xiaomi referrer readers look up by name. Build it first:
#
#   ./gradlew :r8-check:assembleRelease && tool/check_r8.sh
#
# The check itself is shared by every AdTo SDK (check_r8_keeps.sh, a copy from
# flutter_adto). It looks for the reader's source in android/, which is adto/
# here, so it runs in a temporary folder with that name.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
apk="$here/r8-check/build/outputs/apk/withStores/release/r8-check-withStores-release-unsigned.apk"
[ -f "$apk" ] || { echo "no $apk: run ./gradlew :r8-check:assembleRelease" >&2; exit 2; }

layout="$(mktemp -d)"
trap 'rm -rf "$layout"' EXIT
mkdir "$layout/tool"
cp "$here/tool/check_r8_keeps.sh" "$layout/tool/"
ln -s "$here/adto" "$layout/android"
"$layout/tool/check_r8_keeps.sh" "$apk"
