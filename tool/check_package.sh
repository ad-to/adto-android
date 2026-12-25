#!/usr/bin/env bash
# Check what an app gets when it adds the library, as it would be published:
# only the dependencies below, no advertising id permission, no content
# provider, the R8 rules, classes that Java 11 can read, and a compileSdk of 30
# or later. Build it first:
#
#   ./gradlew :adto:publishReleasePublicationToBuildFolderRepository && tool/check_package.sh
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
version="$(sed -n 's/^version=//p' "$here/gradle.properties")"
folder="$here/adto/build/repo/app/adto/adto-android/$version"
[ -d "$folder" ] || { echo "no $folder: publish to the build folder first" >&2; exit 2; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
aar="$(find "$folder" -name '*.aar')"
pom="$(find "$folder" -name '*.pom')"
unzip -q "$aar" -d "$work"

problems=0
problem() {
  echo "$1"
  problems=$((problems + 1))
}

# Artifact and scope of every dependency. The Kotlin library is the one the
# coroutines need too.
expected="installreferrer runtime
kotlin-stdlib compile
kotlinx-coroutines-android runtime"
found="$(awk -F'[<>]' '
  /<dependency>/ { inside = 1 }
  inside && $2 == "artifactId" { name = $3 }
  inside && $2 == "scope" { print name, $3 }
  /<\/dependency>/ { inside = 0 }' "$pom" | sort)"
[ "$found" = "$expected" ] || problem "the dependencies changed:
$(diff <(echo "$expected") <(echo "$found") || true)"

# Comments may name what the library does not have.
manifest="$(perl -0pe 's/<!--.*?-->//gs' "$work/AndroidManifest.xml")"
! grep -q 'AD_ID' <<<"$manifest" || problem "the manifest asks for the advertising id"
# In <queries> a provider only names another app's.
own_parts="$(perl -0pe 's/<queries>.*?<\/queries>//gs' <<<"$manifest")"
! grep -q '<provider' <<<"$own_parts" || problem "the manifest has a content provider"

metadata="$work/META-INF/com/android/build/gradle/aar-metadata.properties"
grep -qx 'minCompileSdk=30' "$metadata" || problem "an app needs another compileSdk than 30: $(grep minCompileSdk= "$metadata" || true)"

cmp -s "$work/proguard.txt" "$here/adto/consumer-rules.pro" || problem "the R8 rules are not in the library"

unzip -q "$work/classes.jar" -d "$work/classes"
while IFS= read -r class; do
  # Bytes 6 and 7: the class file version. 55 is Java 11.
  major="$(od -An -tu1 -j7 -N1 "$class" | tr -d ' ')"
  [ "$major" -le 55 ] || problem "${class#"$work/classes/"} needs a newer Java (class version $major)"
done < <(find "$work/classes" -name '*.class')

[ -n "$(find "$folder" -name '*-sources.jar')" ] || problem "no sources next to the library"

if [ "$problems" -gt 0 ]; then
  echo "$problems problems in the package" >&2
  exit 1
fi
echo "app.adto:adto-android:$version is what it should be"
