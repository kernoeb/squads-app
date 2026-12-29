import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.dagger.hilt.android")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val withCalling = providers.gradleProperty("withCalling").isPresent

android {
    if (withCalling) {
        flavorDimensions += "calls"
        productFlavors {
            create("standard") { dimension = "calls" }
            create("calling") { dimension = "calls" }
        }
    } else {
        sourceSets
            .getByName("main")
            .kotlin.directories
            .add("src/standard/java")
    }
    namespace = "com.squads.app"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }

    defaultConfig {
        applicationId = "com.squads.app"
        minSdk = 26
        if (providers.gradleProperty("arm64Only").isPresent) {
            ndk { abiFilters += "arm64-v8a" }
        }
        targetSdk = 35
        versionCode = 17
        versionName = "0.10.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystoreFile = file("release.keystore")
            if (keystoreFile.exists()) {
                val props = Properties()
                val localProps = rootProject.file("local.properties")
                if (localProps.exists()) props.load(localProps.inputStream())
                storeFile = keystoreFile
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: props.getProperty("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: props.getProperty("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD") ?: props.getProperty("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            if (file("release.keystore").exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Never fall back to the debug key: without the keystore, verifyReleaseSigning fails the build.
            signingConfig =
                if (file("release.keystore").exists()) signingConfigs.getByName("release") else null
        }
        // Release speed with the dev package and names, to judge performance next to Squads Dev.
        create("releaseDev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            matchingFallbacks += listOf("release")
            // A local build to install next to Squads Dev, so the debug key is fine here.
            signingConfig =
                if (file("release.keystore").exists()) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    sourceSets {
        getByName("releaseDev").res.directories.add("src/debug/res")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }

    @Suppress("UnstableApiUsage")
    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
        }
    }
}

// Checked when a release APK or AAB is packaged, not at configuration time:
// debug builds, tests, lint and Gradle sync must work without the keystore.
val verifyReleaseSigning =
    tasks.register("verifyReleaseSigning") {
        val keystore = file("release.keystore")
        doLast {
            if (!keystore.exists()) {
                throw GradleException(
                    "Release signing needs ${keystore.path}. Add the keystore and set KEYSTORE_PASSWORD, " +
                        "KEY_ALIAS and KEY_PASSWORD (environment or local.properties). " +
                        "For a local release-speed build, use assembleReleaseDev.",
                )
            }
        }
    }
tasks.configureEach {
    if (name.matches(Regex("(package(Standard|Calling)?Release|sign(Standard|Calling)?ReleaseBundle)"))) dependsOn(verifyReleaseSigning)
}

dependencies {
    if (withCalling) add("callingImplementation", project(":calling"))
    // Compose BOM — single version for all Compose libs
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)

    // Compose UI
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3:1.5.0")

    // Activity & Navigation
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.navigation3:navigation3-runtime:1.2.2")
    implementation("androidx.navigation3:navigation3-ui:1.2.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-navigation3:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0")

    // Lifecycle & ViewModel
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")

    // Hilt DI
    implementation("com.google.dagger:hilt-android:2.61")
    ksp("com.google.dagger:hilt-android-compiler:2.61")
    // Hilt 2.61 bundles a metadata reader that stops at Kotlin 2.4; remove once Hilt ships one for 2.5.
    ksp("org.jetbrains.kotlin:kotlin-metadata-jvm:2.5.0")
    implementation("androidx.hilt:hilt-navigation-compose:1.4.0")

    // Background calendar sync
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.hilt:hilt-work:1.4.0")
    ksp("androidx.hilt:hilt-compiler:1.4.0")

    // Google Fonts for Compose (Inter font)
    implementation("androidx.compose.ui:ui-text-google-fonts")

    // Haze (glassmorphism / blur effects)
    implementation("dev.chrisbanes.haze:haze:2.3.0")
    implementation("dev.chrisbanes.haze:haze-blur:2.3.0")
    implementation("dev.chrisbanes.haze:haze-blur-materials:2.3.0")

    // HTTP client
    implementation("com.squareup.okhttp3:okhttp:5.5.1")

    // Image loading (Coil 3)
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")

    // Room database
    val roomVersion = "2.8.5"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // HTML parsing
    implementation("org.jsoup:jsoup:1.24.1")

    // Browser (CustomTab for OAuth)
    implementation("androidx.browser:browser:1.10.0")

    // Baseline profile installer
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    // Splash screen
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.core:core-splashscreen:1.2.0")

    // Testing
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.json:json:20261213")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
