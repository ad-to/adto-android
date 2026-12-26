#!/usr/bin/env bash
# Check that a new app gets the library from a Maven repository, with what the library needs, and
# that its release build with R8 works. The app is made in a folder of its own and knows nothing of
# this clone:
#
#   tool/check_install.sh https://maven.adto.app     # what is published
#   tool/check_install.sh adto/build/repo            # a folder, served on this computer
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
url="${1:?usage: tool/check_install.sh <address or folder>}"
version="$(sed -n 's/^version=//p' "$here/gradle.properties")"
agp="$(sed -n 's/^agp = "\(.*\)"/\1/p' "$here/gradle/libs.versions.toml")"

app="$(mktemp -d)"
server=
trap '[ -z "$server" ] || { kill "$server"; wait "$server"; } 2>/dev/null || true; rm -rf "$app"' EXIT

if [ -d "$url" ]; then
  # Port 0 is any free one; the server says which.
  python3 -u -m http.server 0 --bind 127.0.0.1 --directory "$url" >"$app/server.log" 2>&1 &
  server=$!
  for _ in $(seq 50); do
    port="$(sed -n 's/.* port \([0-9]*\) .*/\1/p' "$app/server.log")"
    [ -z "$port" ] || break
    sleep 0.1
  done
  url="http://127.0.0.1:${port:?the server did not start}"
fi

cat >"$app/settings.gradle.kts" <<EOF
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        maven {
            url = uri("$url")
            content { includeGroup("app.adto") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "new-app"
EOF
cat >"$app/build.gradle.kts" <<EOF
plugins { id("com.android.application") version "$agp" }
android {
    namespace = "com.example.newapp"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    buildTypes.named("release") {
        isMinifyEnabled = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
    }
}
dependencies { implementation("app.adto:adto-android:$version") }
EOF
mkdir -p "$app/src/main/kotlin"
cat >"$app/src/main/AndroidManifest.xml" <<EOF
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:name=".NewApp" />
</manifest>
EOF
# The Flow is from the coroutines, which the app does not name itself.
cat >"$app/src/main/kotlin/NewApp.kt" <<EOF
package com.example.newapp

import android.app.Application
import app.adto.Adto
import app.adto.AdtoConfig
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

class NewApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Adto.initialize(this, AdtoConfig.Builder("adto_pub_example").build())
        MainScope().launch { Adto.linkClicks.collect { println(it) } }
    }
}
EOF

# Its own Gradle folder: with this computer's, Gradle takes a file that it has already, and never reads ours.
"$here/gradlew" -p "$app" --gradle-user-home "$app/gradle-home" --no-daemon --console=plain --max-workers=3 assembleDebug assembleRelease
"$here/gradlew" -p "$app" --gradle-user-home "$app/gradle-home" --no-daemon --console=plain -q dependencies --configuration releaseRuntimeClasspath >"$app/tree"
for module in "app.adto:adto-android:$version" com.android.installreferrer:installreferrer \
  org.jetbrains.kotlin:kotlin-stdlib org.jetbrains.kotlinx:kotlinx-coroutines-android; do
  grep -qF -- "$module" "$app/tree" || { echo "the app did not get $module" >&2; exit 1; }
done
# R8 gives classes other names, but keeps texts: one of the SDK, one of Google's referrer library.
unzip -q "$app"/build/outputs/apk/release/*.apk 'classes*.dex' -d "$app/apk"
for text in install_attempt_id com.google.android.finsky.externalreferrer.IGetInstallReferrerService; do
  LC_ALL=C grep -qaF "$text" "$app"/apk/classes*.dex || { echo "$text is not in the release build" >&2; exit 1; }
done
echo "a new app builds with app.adto:adto-android:$version from $1"
