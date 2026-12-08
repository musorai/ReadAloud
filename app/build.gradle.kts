import java.io.File

plugins {
    alias(libs.plugins.android.application)
    // NOTE: no org.jetbrains.kotlin.android plugin - AGP 9 provides built-in Kotlin support
    // and applying the standalone plugin fails the build.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Release builds are signed with the standard debug keystore when present, so
// `assembleRelease` produces an installable APK for sideloading. Replace with a
// real release keystore before any production distribution; the guard keeps
// builds working on machines without ~/.android/debug.keystore.
val debugKeystore = File(System.getProperty("user.home"), ".android/debug.keystore")

android {
    namespace = "org.readaloud.app"
    compileSdk = 37
    // Compose 1.13.1 requires compileSdk 37.1+; AGP 9 resolves the minor version here.
    compileSdkMinor = 2

    signingConfigs {
        if (debugKeystore.exists()) {
            create("debugSigned") {
                storeFile = debugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    defaultConfig {
        applicationId = "org.readaloud.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 22
        versionName = "0.3.1"

        testInstrumentationRunner = "org.readaloud.app.testing.HiltTestRunner"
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
            if (debugKeystore.exists()) {
                signingConfig = signingConfigs.getByName("debugSigned")
            }
        }
        debug {
            isMinifyEnabled = false
            // Review remediation plan F0.3 (T5): a debug install must never
            // share its data directory, launcher entry or WorkManager database
            // with the release app. The namespace (R class, class names) is
            // unchanged; only the application id becomes
            // org.readaloud.app.debug and the launcher label differs.
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "@string/app_name_debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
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
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)

    // Downloads
    implementation(libs.androidx.work.runtime.ktx)

    // Images
    implementation(libs.coil.compose)

    // HTML parsing (akniga.org)
    implementation(libs.jsoup)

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