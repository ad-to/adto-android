#!/usr/bin/env bash
# Check that the release build of r8-check kept every class and method that the
# Samsung and Xiaomi referrer readers look up by name, and that Google's reader
# of the advertising id and its permission are in the app that added
# adto-android-adid, and in no other. Build it first:
#
#   ./gradlew :r8-check:assembleRelease && tool/check_r8.sh
#
# The check of the stores is shared by every AdTo SDK (check_r8_keeps.sh, a copy from
# flutter_adto); it reads the names from the reader's source in adto/.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
apk() { echo "$here/r8-check/build/outputs/apk/$1/release/r8-check-$1-release-unsigned.apk"; }
for app in withStores withoutStores withAdId; do
  [ -f "$(apk $app)" ] || { echo "no $(apk $app): run ./gradlew :r8-check:assembleRelease" >&2; exit 2; }
done

"$here/tool/check_r8_keeps.sh" "$(apk withStores)" "$here/adto"

analyzer="$(command -v apkanalyzer || echo "${ANDROID_HOME:?set ANDROID_HOME}/cmdline-tools/latest/bin/apkanalyzer")"
client=com.google.android.gms.ads.identifier.AdvertisingIdClient
permission=com.google.android.gms.permission.AD_ID
for app in withStores withoutStores; do
  # Into variables: a failed analyzer must end this script and not look like an app without them.
  dex="$("$analyzer" dex packages --defined-only "$(apk $app)")"
  permissions="$("$analyzer" manifest permissions "$(apk $app)")"
  if grep -qF 'com.google.android.gms' <<<"$dex" || grep -qF 'AD_ID' <<<"$permissions"; then
    echo "$app has something of the advertising id, which only adto-android-adid may bring" >&2
    exit 1
  fi
done
dex="$("$analyzer" dex packages --defined-only "$(apk withAdId)" | awk -F'\t' '{ print substr($1, 1, 1), $NF }')"
permissions="$("$analyzer" manifest permissions "$(apk withAdId)")"
for line in "M $client $client\$Info getAdvertisingIdInfo(android.content.Context)" \
  "M $client\$Info java.lang.String getId()" "M $client\$Info boolean isLimitAdTrackingEnabled()"; do
  grep -qxF -- "$line" <<<"$dex" || { echo "R8 removed: $line" >&2; exit 1; }
done
grep -qxF "$permission" <<<"$permissions" || { echo "withAdId does not ask for $permission" >&2; exit 1; }
echo "the advertising id is in the app that added it, and in no other"
