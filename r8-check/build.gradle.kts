// Not a sample and never published: the smallest app that turns R8 on, to show
// that a release build keeps what the SDK looks up by name.
//
//   ./gradlew :r8-check:assembleRelease && tool/check_r8.sh

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "app.adto.r8check"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()
    }

    buildTypes.named("release") {
        isMinifyEnabled = true
        // Android's own rules only. What the SDK needs must come with the SDK.
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
    }

    // What an app adds itself: the Samsung and Xiaomi libraries, or the one for
    // the advertising id. R8 must accept the SDK with and without them.
    flavorDimensions += "added"
    productFlavors {
        register("withStores") { dimension = "added" }
        register("withoutStores") { dimension = "added" }
        register("withAdId") { dimension = "added" }
    }
}

dependencies {
    implementation(project(":adto"))
    "withStoresImplementation"(libs.samsung.referrer)
    "withStoresImplementation"(libs.xiaomi.referrer)
    "withAdIdImplementation"(project(":adto-adid"))
}
