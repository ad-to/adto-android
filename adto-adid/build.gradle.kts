import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

// app.adto:adto-android-adid. It makes the same promises to an app as adto, so the parts of its build
// that say them are the same: keep the two alike.

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "app.adto.adid"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        // Go into the library: R8 uses them in the app's own build.
        consumerProguardFiles("consumer-rules.pro")
        // What an app must compile with, as in adto.
        aarMetadata { minCompileSdk = 30 }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.java.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.java.get())
    }

    lint {
        warningsAsErrors = true
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        disable += "SimilarGradleDependency"
    }

    publishing {
        singleVariant("release") { withSourcesJar() }
    }

    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin {
    // What is public must say so.
    explicitApi()
    coreLibrariesVersion = libs.versions.kotlinStdlib.get()
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget(libs.versions.java.get())
        languageVersion = KotlinVersion.fromVersion(libs.versions.kotlinLevel.get())
        apiVersion = languageVersion
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xsuppress-version-warnings")
        freeCompilerArgs.add("-Xno-param-assertions")
    }
}

// Android has no JDK: the library's own code compiles against android.jar alone.
tasks.withType<KotlinJvmCompile>().configureEach {
    if (!name.contains("Test")) compilerOptions.noJdk = true
}

// The public API is in api/adto-adid.api. adto/build.gradle.kts says why the tasks are set up by hand.
val apiTools = configurations.create("apiTools") { isCanBeConsumed = false }
val apiBuild = tasks.register<KotlinApiBuildTask>("apiBuild") {
    inputClassesDirs.from(tasks.named<KotlinJvmCompile>("compileReleaseKotlin").flatMap { it.destinationDirectory })
    outputApiFile = layout.buildDirectory.file("api/adto-adid.api")
    runtimeClasspath.from(apiTools)
}
val apiDump = tasks.register<Copy>("apiDump") {
    group = "other"
    description = "Writes the public API to api/adto-adid.api."
    from(apiBuild)
    into("api")
}
val apiCheck = tasks.register<KotlinApiCompareTask>("apiCheck") {
    group = "verification"
    description = "Checks that the public API is the one in api/adto-adid.api."
    projectApiFile = layout.projectDirectory.file("api/adto-adid.api")
    generatedApiFile = apiBuild.flatMap { it.outputApiFile }
    mustRunAfter(apiDump)
}
tasks.named("check") { dependsOn(apiCheck) }

// Google's libraries could bring a newer one than adto does.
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

// The Android versions that the tests run on, as in adto.
val robolectricSdks = listOf(libs.robolectric.sdk24, libs.robolectric.sdk34).map { sdk ->
    configurations.detachedConfiguration(sdk.get()).apply { isTransitive = false }
}
val copyRobolectricSdks = tasks.register<Sync>("copyRobolectricSdks") {
    from(robolectricSdks)
    into(layout.buildDirectory.dir("robolectric-sdks"))
}
tasks.withType<Test>().configureEach {
    testLogging.exceptionFormat = TestExceptionFormat.FULL
    inputs.files(copyRobolectricSdks).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-sdks").get().asFile.path)
}

dependencies {
    apiTools(libs.asm.tree)
    apiTools(libs.kotlin.metadata)

    // `api`: what the provider is for. An app that adds only this one has the SDK too.
    api(project(":adto"))
    // This one and the permission for the advertising id are why this is a library of its own.
    implementation(libs.ads.identifier)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}

publishing {
    publications.register<MavenPublication>("release") {
        artifactId = "adto-android-adid"
        afterEvaluate { from(components["release"]) }
        pom {
            name = "AdTo for Android: advertising ID"
            description = "Google's advertising ID for the AdTo Android SDK, for apps that want it."
            url = "https://adto.app"
            licenses {
                license {
                    name = "MIT License"
                    url = "https://opensource.org/license/mit"
                }
            }
        }
    }
    repositories.maven(rootProject.layout.buildDirectory.dir("repo")) { name = "buildFolder" }
}
