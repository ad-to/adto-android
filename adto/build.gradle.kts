import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.plugin.KotlinBaseApiPlugin
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "app.adto"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        // Go into the library: R8 uses them in the app's own build.
        consumerProguardFiles("consumer-rules.pro")
        // What an app must compile with. Without this the plugin asks for our own
        // compileSdk, and raising that one would break every app's build. 30 knows
        // the <queries> in the manifest; nothing here needs more.
        aarMetadata { minCompileSdk = 30 }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.java.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.java.get())
    }

    lint {
        warningsAsErrors = true
        // Dependabot reports new versions; they must not fail an unrelated change.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        // The tests run on two Android versions on purpose.
        disable += "SimilarGradleDependency"
    }

    publishing {
        singleVariant("release") { withSourcesJar() }
    }

    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin {
    coreLibrariesVersion = libs.versions.kotlinStdlib.get()
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget(libs.versions.java.get())
        languageVersion = KotlinVersion.fromVersion(libs.versions.kotlinLevel.get())
        apiVersion = languageVersion
        // Kotlin 2.5 warns that a later compiler drops level 2.2. The level is a
        // promise to apps with an older Kotlin, so it stays until then.
        freeCompilerArgs.add("-Xsuppress-version-warnings")
        // Else a null that an app in Java gives for a value that cannot be null
        // throws into the app. `orNull` looks for it instead.
        freeCompilerArgs.add("-Xno-param-assertions")
    }
}

// Explicit API mode: what is public must say so. The shared AdtoDevice.kt does
// not, and must not be changed here, so the mode cannot be on for the module.
// This compiles everything else once more with the mode and warnings as errors.
val compileOwnSources = plugins.apply(KotlinBaseApiPlugin::class).run {
    registerKotlinJvmCompileTask(
        "compileOwnSourcesStrictly",
        createCompilerJvmOptions(),
        provider { ExplicitApiMode.Strict },
    )
}
compileOwnSources.configure {
    val main = tasks.named<KotlinJvmCompile>("compileReleaseKotlin")
    source(fileTree("src/main/kotlin") { exclude("app/adto/core/**") })
    libraries.from(main.flatMap { it.destinationDirectory }, main.map { it.libraries })
    friendPaths.from(main.flatMap { it.destinationDirectory })
    destinationDirectory = layout.buildDirectory.dir("own-sources-strict")
    multiPlatformEnabled = false
    compilerOptions {
        jvmTarget = kotlin.compilerOptions.jvmTarget
        languageVersion = kotlin.compilerOptions.languageVersion
        apiVersion = kotlin.compilerOptions.apiVersion
        freeCompilerArgs = kotlin.compilerOptions.freeCompilerArgs
        moduleName = main.flatMap { it.compilerOptions.moduleName }
        noJdk = true
        allWarningsAsErrors = true
    }
}
tasks.named("check") { dependsOn(compileOwnSources) }

// The public API is in api/adto.api. A change to it fails apiCheck, a part of
// `check`, until apiDump has put it in the same commit.
//
// These are the tasks of JetBrains' binary-compatibility-validator, set up by
// hand: neither its plugin nor Kotlin's own abiValidation() finds the classes
// when the Android plugin compiles the Kotlin. abiValidation() then dumps
// nothing at all.
val apiTools = configurations.create("apiTools") { isCanBeConsumed = false }
val apiBuild = tasks.register<KotlinApiBuildTask>("apiBuild") {
    inputClassesDirs.from(tasks.named<KotlinJvmCompile>("compileReleaseKotlin").flatMap { it.destinationDirectory })
    outputApiFile = layout.buildDirectory.file("api/adto.api")
    runtimeClasspath.from(apiTools)
}
val apiDump = tasks.register<Copy>("apiDump") {
    group = "other"
    description = "Writes the public API to api/adto.api."
    from(apiBuild)
    into("api")
}
val apiCheck = tasks.register<KotlinApiCompareTask>("apiCheck") {
    group = "verification"
    description = "Checks that the public API is the one in api/adto.api."
    projectApiFile = layout.projectDirectory.file("api/adto.api")
    generatedApiFile = apiBuild.flatMap { it.outputApiFile }
    mustRunAfter(apiDump)
}
tasks.named("check") { dependsOn(apiCheck) }

// The promise to apps with an older Kotlin holds only while the standard library
// they end up with is of the same level. A new version of a dependency can raise
// it without a word.
val checkKotlinLevel = tasks.register("checkKotlinLevel") {
    group = "verification"
    description = "Checks that no dependency brings a newer Kotlin standard library than the SDK promises."
    val level = libs.versions.kotlinLevel.get()
    val stdlib = configurations.named("releaseRuntimeClasspath")
        .flatMap { it.incoming.resolutionResult.rootComponent }
        .map { root ->
            val seen = mutableSetOf(root)
            val waiting = ArrayDeque(seen)
            while (waiting.isNotEmpty()) {
                waiting.removeFirst().dependencies.filterIsInstance<ResolvedDependencyResult>()
                    .map { it.selected }.filter(seen::add).forEach(waiting::add)
            }
            seen.mapNotNull { it.moduleVersion }.single { it.name == "kotlin-stdlib" }.version
        }
    doLast {
        check(stdlib.get().startsWith("$level.")) {
            "An app would get kotlin-stdlib ${stdlib.get()}, but the SDK promises Kotlin level $level"
        }
    }
}
tasks.named("check") { dependsOn(checkKotlinLevel) }

// The Android versions that the tests run on. Gradle fetches them, so they are
// cached and no test needs the network. One configuration each: two versions of
// one module in the same one would leave only the newer.
val robolectricSdks = listOf(libs.robolectric.sdk24, libs.robolectric.sdk34).map { sdk ->
    configurations.detachedConfiguration(sdk.get()).apply { isTransitive = false }
}
val copyRobolectricSdks = tasks.register<Sync>("copyRobolectricSdks") {
    from(robolectricSdks)
    into(layout.buildDirectory.dir("robolectric-sdks"))
}
tasks.withType<Test>().configureEach {
    testLogging.exceptionFormat = TestExceptionFormat.FULL
    // Most of a test class's time is the start of an Android version.
    maxParallelForks = 2
    inputs.files(copyRobolectricSdks).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("adto.version", project.version)
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-sdks").get().asFile.path)
}

dependencies {
    apiTools(libs.asm.tree)
    apiTools(libs.kotlin.metadata)

    // All that an app gets with the SDK. Google's referrer library is a small
    // client of the Play Store: no Play services and no advertising id.
    // `api`: the public API has a Flow in it.
    api(libs.coroutines.android)
    implementation(libs.install.referrer)

    testImplementation(libs.asm.tree)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    // An app that ships through these stores adds their library itself. The
    // tests run our readers against the real ones.
    testImplementation(libs.samsung.referrer)
    testImplementation(libs.xiaomi.referrer)
}

publishing {
    publications.register<MavenPublication>("release") {
        artifactId = "adto-android"
        afterEvaluate { from(components["release"]) }
        pom {
            name = "AdTo for Android"
            description = "The native Android SDK for AdTo: links, deferred links and install attribution."
            url = "https://adto.app"
            licenses {
                license {
                    name = "MIT License"
                    url = "https://opensource.org/license/mit"
                }
            }
        }
    }
    // Only a folder, to look at what would be published.
    repositories.maven(layout.buildDirectory.dir("repo")) { name = "buildFolder" }
}
