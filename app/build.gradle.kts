import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.kapt)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.kotlin.parcelize)
}

// ── Version management ────────────────────────────────────────────────────────
// versionCode auto-increments on every preBuild (see task below).
// versionName is managed manually in version.properties; bump semantics:
//   patch (x.y.Z) — bug fixes, cosmetic changes
//   minor (x.Y.0) — new features
//   major (X.0.0) — architectural overhauls
val versionPropsFile = rootProject.file("version.properties")
val versionProps = Properties().apply {
    if (versionPropsFile.exists()) load(versionPropsFile.inputStream())
}
val buildVersionCode = versionProps.getProperty("VERSION_CODE", "1").toInt()
val buildVersionName = versionProps.getProperty("VERSION_NAME", "0.1.0")

android {
    namespace = "com.coughcounter"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.coughcounter"
        minSdk = 26
        targetSdk = 35
        versionCode = buildVersionCode
        versionName = buildVersionName

        testInstrumentationRunner = "com.coughcounter.HiltTestRunner"

        javaCompileOptions {
            annotationProcessorOptions {
                arguments += mapOf("room.schemaLocation" to "$projectDir/schemas")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    kapt(libs.room.compiler)

    // Material Design Components (View-based Material3 themes used by themes.xml)
    implementation(libs.material)

    // Hilt
    implementation(libs.hilt.android)
    kapt(libs.hilt.compiler)

    // Navigation + Hilt-Navigation
    implementation(libs.navigation.compose)
    implementation(libs.hilt.navigation.compose)

    // Material Icons
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.room.testing)
    // Real org.json implementation for unit tests (android.jar stubs return default values)
    testImplementation("org.json:json:20231013")

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.room.testing)
    androidTestImplementation("com.google.dagger:hilt-android-testing:2.51.1")
    kaptAndroidTest("com.google.dagger:hilt-android-compiler:2.51.1")

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// ---------------------------------------------------------------------------
// Security: audit release classpath for banned network/analytics artifacts.
// Fails the build if any of the listed group/artifact substrings are found.
// Policy reference: docs/security/network-egress-policy.md §5.3
// ---------------------------------------------------------------------------
tasks.register("auditNetworkDeps") {
    doLast {
        val banned = listOf(
            "okhttp3", "retrofit2", "volley",
            "firebase", "gms",
            "sentry", "bugsnag", "mixpanel", "amplitude",
            "ktor-client", "launchdarkly", "play-services-ads",
        )
        val deps = configurations.getByName("releaseRuntimeClasspath")
            .resolvedConfiguration
            .resolvedArtifacts
            .map { it.moduleVersion.id.toString() }
        val violations = deps.filter { dep -> banned.any { ban -> dep.contains(ban) } }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "BANNED network/analytics dependencies detected:\n${violations.joinToString("\n")}"
            )
        }
    }
}

afterEvaluate {
    tasks.named("assembleRelease") { dependsOn("auditNetworkDeps") }
}

// ── Auto-increment versionCode on every build ─────────────────────────────────
// Runs before preBuild so the incremented value is baked into every APK.
tasks.register("incrementVersionCode") {
    doFirst {
        val props = Properties()
        if (versionPropsFile.exists()) props.load(versionPropsFile.inputStream())
        val next = props.getProperty("VERSION_CODE", "1").toInt() + 1
        props.setProperty("VERSION_CODE", next.toString())
        versionPropsFile.writer().use { props.store(it, null) }
        println("versionCode → $next  (versionName=${props.getProperty("VERSION_NAME")})")
    }
}

tasks.named("preBuild") { dependsOn("incrementVersionCode") }

// ── Release notes gate (must pass before installing/deploying) ────────────────
// Verifies that AboutDialog.kt contains a ReleaseNote entry for the current
// VERSION_NAME. Runs automatically before installDebug/installRelease. Also call manually before adb install:
//   ./gradlew validateReleaseNotes && adb install ...
tasks.register("validateReleaseNotes") {
    doLast {
        val currentVersion = versionProps.getProperty("VERSION_NAME", "")
        val aboutDialog = file("src/main/java/com/coughcounter/ui/about/AboutDialog.kt")
        if (!aboutDialog.exists()) throw GradleException("AboutDialog.kt not found")
        val pattern = Regex("""ReleaseNote\s*\(\s*"${Regex.escape(currentVersion)}"""")
        if (!aboutDialog.readText().contains(pattern)) {
            throw GradleException(
                "DEPLOY BLOCKED: No release notes found for v$currentVersion in AboutDialog.kt.\n" +
                "Add a ReleaseNote(\"$currentVersion\", listOf(...)) entry before deploying."
            )
        }
        println("✓ Release notes confirmed for v$currentVersion")
    }
}

afterEvaluate {
    tasks.matching { it.name == "installDebug" || it.name == "installRelease" }.configureEach {
        dependsOn("validateReleaseNotes")
    }
}
