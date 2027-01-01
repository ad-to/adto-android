import java.util.Properties

// The sample app. Its settings are in adto.properties, see README.md. Without
// that file it builds too, and says on its screen that the key is missing.

plugins {
    alias(libs.plugins.android.application)
}

val settings = Properties().apply {
    val text = providers.fileContents(layout.projectDirectory.file("adto.properties")).asText.orNull
    if (text != null) load(text.reader())
}

fun setting(name: String, default: String = ""): String =
    settings.getProperty(name)?.trim()?.ifEmpty { null } ?: default

// Whether the app has the library for the advertising id: adId=true in that file, or -PadId=true.
val hasAdId = providers.gradleProperty("adId").getOrElse(setting("adId")).toBoolean()

fun quoted(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "app.adto.example"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = setting("package", "app.adto.sdktest")
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"

        val linkHost = setting("linkHost", "yourname.example.com")
        manifestPlaceholders["linkHost"] = linkHost
        manifestPlaceholders["linkScheme"] = setting("scheme", "adtosdktest")
        buildConfigField("String", "ADTO_KEY", quoted(setting("key")))
        buildConfigField("String", "ADTO_ENVIRONMENT", quoted(setting("environment")))
        buildConfigField("String", "LINK_HOST", quoted(linkHost))
    }

    buildFeatures.buildConfig = true

    // The one place where the two builds differ. Without the library its classes are not there.
    sourceSets.named("main") { kotlin.directories.add("src/${if (hasAdId) "withAdId" else "withoutAdId"}/kotlin") }

    signingConfigs.named("debug") {
        val keystore = setting("keystore")
        if (keystore.isNotEmpty()) {
            storeFile = file(keystore)
            storePassword = setting("keystorePassword", "android")
            keyAlias = setting("keyAlias", "androiddebugkey")
            keyPassword = setting("keystorePassword", "android")
        }
    }

    buildTypes.named("release") {
        // As an app in a store: with R8. What the SDK needs comes with the SDK.
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        // One signature for both builds, so that links open both.
        signingConfig = signingConfigs.getByName("debug")
    }
}

dependencies {
    implementation(project(":adto"))
    if (hasAdId) implementation(project(":adto-adid"))
    testImplementation(libs.junit)
}
