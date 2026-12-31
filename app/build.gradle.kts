// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

import java.io.File
import java.io.FileInputStream
import java.util.Properties
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact

plugins {
    alias(libs.plugins.android.application)
    // NOTE: no org.jetbrains.kotlin.android plugin - AGP 9 provides built-in Kotlin support
    // and applying the standalone plugin fails the build.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// F9.2 (D4/S6/B9/A23): release builds are signed with a PINNED release key -
// the former debug key copied to its own keystore with new passwords, its
// certificate kept so existing installs update in place (no reinstall).
//
// The key is configured through local.properties (never committed) with
//   release.storeFile / release.storePassword / release.keyAlias /
//   release.keyPassword
// falling back to the environment
//   RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS /
//   RELEASE_KEY_PASSWORD.
// The debug keystore under ~/.android is NEVER read for release signing:
// Android Studio silently regenerates a missing debug keystore, which would
// silently ship a different certificate (A23) - hence the pin.
//
// Nothing is read or checked at configuration time: a machine without the
// key still configures (debug builds, unit tests, lint). The failure lives
// on the release packaging tasks, so `assembleRelease` without a configured
// key fails with a message naming the missing properties.

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        FileInputStream(file).use { stream -> load(stream) }
    }
}

fun releaseSigningValue(localKey: String, envKey: String): String? =
    localProperties.getProperty(localKey)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envKey)?.takeIf { it.isNotBlank() }

val releaseStoreFile: String? = releaseSigningValue("release.storeFile", "RELEASE_STORE_FILE")
val releaseStorePassword: String? = releaseSigningValue("release.storePassword", "RELEASE_STORE_PASSWORD")
val releaseKeyAlias: String? = releaseSigningValue("release.keyAlias", "RELEASE_KEY_ALIAS")
val releaseKeyPassword: String? = releaseSigningValue("release.keyPassword", "RELEASE_KEY_PASSWORD")

val releaseKeyConfigured: Boolean = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { !it.isNullOrBlank() }

// D01.3 production-wired instrumentation route: `./gradlew -Pprodwired ...`
// builds the androidTest APK against the REAL application graph (see the
// testInstrumentationRunner comment below and docs/e2e-testing.md). The
// default build (no property) is identical to before this switch existed.
val prodWiredRoute = providers.gradleProperty("prodwired").isPresent

// The androidTest APK's manifest carries the route's filter as meta-data on
// the instrumentation element (androidx.test reads it as a runner arg), so
// each route's suite selection is EXACT: the default APK excludes the
// @ProductionWired classes; the -Pprodwired APK runs a POSITIVE package
// filter - only the production-wired classes, never a fake suite and never
// any other androidTest class under the real application.
// The dedicated, test-only fixture package of the production route; the
// debug block's ".prodwire" suffix and ProdWiredRunner.DEDICATED_PACKAGE
// hard-guard this exact id. Default and release application IDs unchanged.
val prodWiredFixturePackage = "org.readaloud.app.prodwire"

val prodWiredTestRunner =
    if (prodWiredRoute) "org.readaloud.app.testing.ProdWiredRunner"
    else "org.readaloud.app.testing.HiltTestRunner"
val prodWiredFilterArg = if (prodWiredRoute) "package" else "notAnnotation"
val prodWiredFilterValue =
    if (prodWiredRoute) prodWiredFixturePackage
    else "org.readaloud.app.prodwire.ProductionWired"

val missingReleaseProperties: List<String> = listOf(
    "release.storeFile (RELEASE_STORE_FILE)" to releaseStoreFile,
    "release.storePassword (RELEASE_STORE_PASSWORD)" to releaseStorePassword,
    "release.keyAlias (RELEASE_KEY_ALIAS)" to releaseKeyAlias,
    "release.keyPassword (RELEASE_KEY_PASSWORD)" to releaseKeyPassword,
).filter { it.second.isNullOrBlank() }.map { it.first }

android {
    namespace = "org.readaloud.app"
    compileSdk = 37
    // Compose 1.13.1 requires compileSdk 37.1+; AGP 9 resolves the minor version here.
    compileSdkMinor = 2

    signingConfigs {
        if (releaseKeyConfigured) {
            create("release") {
                // The values exist (releaseKeyConfigured); non-null asserts are
                // safe and keep the config free of placeholder strings.
                storeFile = File(releaseStoreFile!!)
                storePassword = releaseStorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeyPassword!!
            }
        }
    }

    defaultConfig {
        applicationId = "org.readaloud.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 41
        versionName = "0.11.1"

        testInstrumentationRunner = prodWiredTestRunner
        manifestPlaceholders["prodWiredTestRunner"] = prodWiredTestRunner
        manifestPlaceholders["prodWiredFilterArg"] = prodWiredFilterArg
        manifestPlaceholders["prodWiredFilterValue"] = prodWiredFilterValue
        vectorDrawables {
            useSupportLibrary = true
        }

        // Launcher label (AndroidManifest.xml: android:label="${appLabel}").
        // The debug build type overrides it with @string/app_name_debug.
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseKeyConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
            // Without a key NO signing config exists: the failure for that
            // case lives on the packaging tasks (see below the android
            // block) - lazily at execution.
        }
        debug {
            isMinifyEnabled = false
            // Review remediation plan F0.3 (T5): a debug install must never
            // share its data directory, launcher entry or WorkManager database
            // with the release app. The namespace (R class, class names) is
            // unchanged; only the application id differs and the launcher
            // label names the install.
            //
            // D01.3 fixture isolation: the -Pprodwired build gets a DISTINCT,
            // test-only application id (`org.readaloud.app.prodwire`) instead
            // of `.debug`, so the production-wired route's fixture data can
            // never touch (nor require wiping) a debug user's data - the two
            // installs coexist. Without the property the suffix stays `.debug`.
            // ProdWiredRunner.DEDICATED_PACKAGE hard-guards this exact id.
            applicationIdSuffix = if (prodWiredRoute) ".prodwire" else ".debug"
            manifestPlaceholders["appLabel"] =
                if (prodWiredRoute) "@string/app_name_prodwire" else "@string/app_name_debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipeExtractor URL helpers use Java 10 Charset overloads only added to Android in API 33;
        // core library NIO desugaring supplies them on minSdk 29-32.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        // F6.5 (S1): release logging is gated on BuildConfig.DEBUG, which
        // needs the BuildConfig class generated.
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    sourceSets {
        getByName("androidTest") {
            assets.srcDir("$projectDir/schemas")
            // The instrumented repository/worker tests serve the recorded live
            // fixtures from the unit-test fixtures directory (instrumentation
            // context assets).
            assets.srcDir("$projectDir/src/test/fixtures")
        }
    }

    lint {
        // Review remediation plan F0.2: lint is a gate. New findings are fixed,
        // never baselined (there is no lint-baseline.xml).
        abortOnError = true
    }

}

// F9.2 (S6/B9): without a configured key NO signing config exists, and AGP
// would silently produce an UNSIGNED apk. The release packaging tasks fail
// lazily at EXECUTION with the missing property names - this is not part of
// configuration, so machines without the key still configure and build
// debug variants, unit tests, lint and assembleDebugAndroidTest.
if (!releaseKeyConfigured) {
    val message = "Release signing is not configured - set these in local.properties " +
        "or as environment variables: " + missingReleaseProperties.joinToString(", ") +
        ". See README, 'Release signing'."
    tasks.matching { task ->
        task.name.startsWith("packageRelease") ||
            task.name == "assembleRelease" ||
            task.name.startsWith("bundleRelease")
    }.configureEach {
        doFirst {
            throw GradleException(message)
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Resolve releaseRuntimeClasspath with Gradle's built-in Maven POM query, then
// let the stdlib checker enforce licenses and packaging policy without plugins.
val checkPhase0Packaging = tasks.register<Exec>("checkPhase0Packaging") {
    group = "verification"
    description = "Checks release dependency POM licenses and Phase 0 packaging policy."
    workingDir = rootDir
    doFirst {
        val componentIds = configurations.getByName("releaseRuntimeClasspath")
            .incoming.resolutionResult.allComponents.map { it.id }
            .filterIsInstance<ModuleComponentIdentifier>()
        val resolution = dependencies.createArtifactResolutionQuery()
            .forComponents(componentIds)
            .withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java)
            .execute()
        val resolved = resolution.resolvedComponents.associateBy { it.id }
        val records = componentIds.map { id ->
            val component = resolved[id]
                ?: throw GradleException("Cannot resolve release POM for $id")
            val pom = component.getArtifacts(MavenPomArtifact::class.java)
                .filterIsInstance<ResolvedArtifactResult>().singleOrNull()?.file
                ?: throw GradleException("Missing release POM for $id")
            "${id.group}:${id.module}:${id.version}\t${pom.absolutePath}"
        }.sorted()
        val listing = layout.buildDirectory.file("phase0Packaging/release-poms.tsv")
            .get().asFile
        listing.parentFile.mkdirs()
        listing.writeText(records.joinToString("\n", postfix = "\n"))
        commandLine(
            "python3", rootProject.file("tools/check_phase0_packaging.py").absolutePath,
            "--source", "--pom-listing", listing.absolutePath,
        )
    }
}
tasks.matching { it.name == "check" || it.name == "lintDebug" }.configureEach {
    dependsOn(checkPhase0Packaging)
}

dependencies {
    // Core AndroidX
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Compose (BOM-managed)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    // Navigation
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.navigation.compose)

    // Dependency injection
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)

    // Networking
    implementation(libs.retrofit)
    implementation(libs.retrofit.serialization.converter)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.kotlinx.serialization.json)

    // Persistence
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    // Playback
    implementation(libs.media3.exoplayer)
    // Yandex Books (plan R9 addenda): some playlists expose only the HLS
    // master playlist (no `offline` progressive URLs, verified 2026-12-08);
    // DefaultMediaSourceFactory picks HLS up from the .m3u8 URI once the
    // module is on the classpath. Progressive .m4a chapters keep the plain path.
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)

    // Downloads
    implementation(libs.androidx.work.runtime.ktx)

    // Images
    implementation(libs.coil.compose)

    // HTML parsing (akniga.org)
    implementation(libs.jsoup)

    // YouTube in-process extraction (anonymous InnerTube + player cipher deobfuscation).
    // Uses the app's Kotlin stdlib rather than NPE's newer 2.5.0 stdlib.
    implementation(libs.newpipe.extractor) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)

    // Unit tests
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.room.testing)

    // Instrumented / E2E tests
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.hilt.android.testing)
    androidTestImplementation(libs.room.testing)
    kspAndroidTest(libs.hilt.android.compiler)
    debugImplementation(libs.compose.ui.test.manifest)
}

// D01's inventory checker remains available for historical replay.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    if (!providers.gradleProperty("discoveryHistoricalInventory").isPresent) {
        exclude("org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest*.class")
    }
}
