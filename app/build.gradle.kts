plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// VERSION is the only version source.
val appVersion = rootProject.layout.projectDirectory.file("VERSION").let { providers.fileContents(it).asText.get().trim() }
val appVersionCode = run {
    val parts = Regex("""(0|[1-9]\d{0,3})\.(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})""").matchEntire(appVersion)
    requireNotNull(parts) { "VERSION must be X.Y.Z with minor and patch below 1000, got '$appVersion'" }
    val (major, minor, patch) = parts.destructured
    val code = major.toLong() * 1_000_000 + minor.toLong() * 1_000 + patch.toLong()
    // 2100000000 is the largest versionCode Android stores accept.
    require(code in 1..2_100_000_000) { "VERSION '$appVersion' gives an invalid versionCode $code" }
    code.toInt()
}

android {
    namespace = "io.github.krlooo.nebula"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.krlooo.nebula"
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        // Deliberately a constant: no property or environment variable can turn it on.
        buildConfigField("boolean", "LIVE_TRANSFERS_ENABLED", "false")
    }

    buildTypes {
        release {
            // No signingConfig: the APK is unsigned and signed by a separate release step.
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Test-mode fixtures: compiled into debug (and so visible to its unit tests), never into release.
    sourceSets.getByName("debug").kotlin.directories.add("src/fixtures/kotlin")

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Robolectric downloads its Android jars here instead of ~/.m2.
                it.systemProperty("maven.repo.local", gradle.gradleUserHomeDir.resolve("robolectric").absolutePath)
            }
        }
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkReleaseBuilds = true
        // "A newer version exists" checks would break the build without any change here; Dependabot covers updates.
        disable += listOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "OldTargetApi")
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)

    debugImplementation(libs.mockwebserver3)
    debugImplementation(libs.okhttp.tls)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.coroutines.test)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
