buildscript {
    dependencies {
        // The Android plugin compiles Kotlin itself, with an older Kotlin plugin
        // unless the build names one.
        classpath(libs.kotlin.gradle.plugin)
        // Only its tasks, see adto/build.gradle.kts.
        classpath(libs.api.validator)
    }
}

plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.application) apply false
}
