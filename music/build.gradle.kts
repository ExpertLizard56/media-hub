import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** This machine's settings (untracked, shared with the TV app): the SDK and the signing key. */
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}

/** Numbered by the commit count, as the TV app is: a newer build always has a higher versionCode. */
val commitCount: Int = if (!rootProject.file(".git").exists()) 1 else
    400 + providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()

android {
    namespace = "app.music"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "app.music"
        minSdk = 26
        targetSdk = 36
        versionCode = commitCount
        versionName = "0.1.$commitCount"
        // No hub is built in: each device saves the hub it uses, or pairs with one (shared HubSettings).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        // The same permanent key as the TV app: an update installs only over a build signed with it.
        localProperties.getProperty("signing.storeFile")?.let { store ->
            create("permanent") {
                storeFile = file(store)
                storePassword = localProperties.getProperty("signing.storePassword")
                keyAlias = localProperties.getProperty("signing.keyAlias")
                keyPassword = localProperties.getProperty("signing.keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("permanent") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The shared Rust core (shared/core, libmedia_core.so) in its Music mode: the library list.
    sourceSets["main"].jniLibs.directories.add("build/rust")
}

// The shared Rust core in its Music mode (shared/core/rust.gradle.kts).
extra["rustMode"] = "music"
extra["ndkVersion"] = android.ndkVersion
apply(from = rootProject.file("shared/core/rust.gradle.kts"))

// gradle.lockfile lists the outside code in the app, to check it for known holes. After changing a dependency:
// ./gradlew :music:dependencies --configuration releaseRuntimeClasspath --write-locks
configurations.matching { it.name == "releaseRuntimeClasspath" }.configureEach { resolutionStrategy.activateDependencyLocking() }

dependencies {
    // Compose with Material 3: a phone and tablet app (the TV app uses Compose for TV instead).
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")

    // Playback. Media3 is imported by the player package only; media3-session is what keeps music
    // playing in the background, with the lock screen, notification, headphone and car controls.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")

    // Covers: Coil comes from hubclient (app.hub.image.HubImageLoader, over the app's OkHttp).

    implementation("com.squareup.okhttp3:okhttp:5.5.0")

    // The hub client, event log and self-updater, shared with the TV app.
    implementation(project(":hubclient"))
    // The screen kit shared with the TV app (app.hub.ui): tokens, notices, the Update button, art.
    implementation(project(":platform-ui"))
    implementation(project(":platform-player"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

}
