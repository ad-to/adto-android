#!/usr/bin/env bash
# Check that a new app gets the libraries from a Maven repository, with what they need, and that its
# release build with R8 works: first with adto-android alone, then with adto-android-adid. The app is made in a folder of its own and knows nothing of
# this clone:
#
#   tool/check_install.sh https://maven.adto.app     # what is published
#   tool/check_install.sh build/repo                 # a folder, served on this computer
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
gradle() { "$here/gradlew" -p "$app" --gradle-user-home "$app/gradle-home" --no-daemon --console=plain "$@"; }
analyzer="$(command -v apkanalyzer || echo "${ANDROID_HOME:?set ANDROID_HOME}/cmdline-tools/latest/bin/apkanalyzer")"

# Builds the app, and checks that it got the modules, and that its release build has the texts. R8 gives classes
# other names, but keeps texts.
build() {
  gradle --max-workers=3 assembleDebug assembleRelease
  gradle -q dependencies --configuration releaseRuntimeClasspath >"$app/tree"
  permissions="$("$analyzer" manifest permissions "$app"/build/outputs/apk/release/*.apk)"
  rm -rf "$app/apk"
  unzip -q "$app"/build/outputs/apk/release/*.apk 'classes*.dex' -d "$app/apk"
}
has_module() { grep -qF -- "$1" "$app/tree" || { echo "the app did not get $1" >&2; exit 1; }; }
has_text() { LC_ALL=C grep -qaF "$1" "$app"/apk/classes*.dex || { echo "$1 is not in the release build" >&2; exit 1; }; }

build
has_module "app.adto:adto-android:$version"
has_module com.android.installreferrer:installreferrer
has_module org.jetbrains.kotlin:kotlin-stdlib
has_module org.jetbrains.kotlinx:kotlinx-coroutines-android
# One of the SDK, one of Google's referrer library.
has_text install_attempt_id
has_text com.google.android.finsky.externalreferrer.IGetInstallReferrerService
if grep -qF com.google.android.gms "$app/tree" || grep -qF AD_ID <<<"$permissions"; then
  echo "the app got something of the advertising id without asking for it" >&2
  exit 1
fi
echo "a new app builds with app.adto:adto-android:$version from $1"

# The same app with the advertising id. The library for it brings the SDK along.
sed -i.bak 's/app.adto:adto-android:/app.adto:adto-android-adid:/' "$app/build.gradle.kts"
sed -i.bak 's/^import app.adto.AdtoConfig$/&\nimport app.adto.adid.AdtoAdId/; s/\.build())/.advertisingIdProvider(AdtoAdId.provider(this)).build())/' \
  "$app/src/main/kotlin/NewApp.kt"
rm "$app"/*.bak "$app"/src/main/kotlin/*.bak
grep -q 'AdtoAdId.provider(this)' "$app/src/main/kotlin/NewApp.kt"
build
has_module "app.adto:adto-android-adid:$version"
has_module "app.adto:adto-android:$version"
has_module com.google.android.gms:play-services-ads-identifier
has_text install_attempt_id
# What Google's reader connects to.
has_text com.google.android.gms.ads.identifier.service.START
grep -qxF com.google.android.gms.permission.AD_ID <<<"$permissions" || { echo "the app does not ask for the advertising id" >&2; exit 1; }
echo "and with app.adto:adto-android-adid:$version"
