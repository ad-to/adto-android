#!/usr/bin/env bash
# Check what an app gets when it adds a library, as it would be published: only
# the dependencies and permissions below, no content provider, the R8 rules,
# classes that Java 11 can read, and a compileSdk of 30 or later. The advertising
# id is in adto-android-adid and never in adto-android. Build both first:
#
#   ./gradlew publishReleasePublicationToBuildFolderRepository && tool/check_package.sh
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
version="$(sed -n 's/^version=//p' "$here/gradle.properties")"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

problems=0
problem() {
  echo "$artifact: $1"
  problems=$((problems + 1))
}

# <artifact> <its folder here> <artifact and scope of every dependency> <every permission>
check() {
  artifact="$1"
  local folder="$here/build/repo/app/adto/$artifact/$version" files="$work/$1"
  [ -d "$folder" ] || { echo "no $folder: publish to the build folder first" >&2; exit 2; }
  unzip -q "$(find "$folder" -name '*.aar')" -d "$files"

  # With its version for the other library: the two are always published together.
  local found
  found="$(awk -F'[<>]' '
    /<dependency>/ { inside = 1 }
    inside && $2 == "groupId" { group = $3 }
    inside && $2 == "artifactId" { name = $3 }
    inside && $2 == "version" { version = $3 }
    inside && $2 == "scope" { print name (group == "app.adto" ? ":" version : ""), $3 }
    /<\/dependency>/ { inside = 0 }' "$folder/$artifact-$version.pom" | sort)"
  [ "$found" = "$3" ] || problem "the dependencies changed:
$(diff <(echo "$3") <(echo "$found") || true)"

  # Comments may name what the library does not have.
  local manifest own_parts permissions
  manifest="$(perl -0pe 's/<!--.*?-->//gs' "$files/AndroidManifest.xml")"
  permissions="$(perl -0ne 'print "$1\n" while /<uses-permission[^>]*android:name="([^"]*)"/g' <<<"$manifest" | sort)"
  [ "$permissions" = "$4" ] || problem "the permissions changed:
$(diff <(echo "$4") <(echo "$permissions") || true)"
  # In <queries> a provider only names another app's.
  own_parts="$(perl -0pe 's/<queries>.*?<\/queries>//gs' <<<"$manifest")"
  ! grep -q '<provider' <<<"$own_parts" || problem "the manifest has a content provider"

  local metadata="$files/META-INF/com/android/build/gradle/aar-metadata.properties"
  grep -qx 'minCompileSdk=30' "$metadata" || problem "an app needs another compileSdk than 30: $(grep minCompileSdk= "$metadata" || true)"

  cmp -s "$files/proguard.txt" "$here/$2/consumer-rules.pro" || problem "the R8 rules are not in the library"

  unzip -q "$files/classes.jar" -d "$files/classes"
  local class major
  while IFS= read -r class; do
    # Bytes 6 and 7: the class file version. 55 is Java 11.
    major="$(od -An -tu1 -j7 -N1 "$class" | tr -d ' ')"
    [ "$major" -le 55 ] || problem "${class#"$files/classes/"} needs a newer Java (class version $major)"
  done < <(find "$files/classes" -name '*.class')

  [ -n "$(find "$folder" -name '*-sources.jar')" ] || problem "no sources next to the library"
}

# The Kotlin library is the one the coroutines need too. Nothing of Google Play services, and no AD_ID: that
# permission has to be declared in the Play Console, and apps for children may not have it.
check adto-android adto \
  "installreferrer runtime
kotlin-stdlib compile
kotlinx-coroutines-android compile" \
  "android.permission.ACCESS_NETWORK_STATE
android.permission.INTERNET
com.huawei.appmarket.service.commondata.permission.GET_COMMON_DATA"
check adto-android-adid adto-adid \
  "adto-android:$version compile
kotlin-stdlib compile
play-services-ads-identifier runtime" \
  "com.google.android.gms.permission.AD_ID"

if [ "$problems" -gt 0 ]; then
  echo "$problems problems in the packages" >&2
  exit 1
fi
echo "adto-android and adto-android-adid $version are what they should be"
