import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** This machine's settings (untracked): the SDK and the signing key. */
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}

/**
 * Each build numbers itself by the commit count, so a newer build always has a higher
 * versionCode: auto-update installs only a higher one. The 400 keeps the numbers above those from
 * before the apps moved into this repository. Without git (a downloaded zip) it's 1.
 */
val commitCount: Int = if (!rootProject.file(".git").exists()) 1 else
    400 + providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()

android {
    namespace = "app.tv"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "app.tv"
        minSdk = 26
        targetSdk = 36
        versionCode = commitCount
        versionName = "0.1.$commitCount"
        // No hub is built in: each device saves the hub it uses, or pairs with one (shared HubSettings).

        // The app's own MPEG-2 decoder (src/main/cpp), for devices without one: the phone (arm64),
        // the Onn boxes' 32-bit apps (it must be there for the app to install, though they decode
        // MPEG-2 in hardware), and the emulator it's tested on.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        // Testing only: the device's own MPEG-2 decoder hidden from the player, as on some
        // phone, so the app's is used (./gradlew -Ptv.hideDeviceMpeg2=true; emulator or a box).
        buildConfigField("boolean", "HIDE_DEVICE_MPEG2", (findProperty("tv.hideDeviceMpeg2") == "true").toString())
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    signingConfigs {
        // The permanent key (see local.properties): Android installs an update only if it's signed
        // with the same key as the installed app, so this must never change once boxes have the app.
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
            // Optimised build is what gets installed: debug Compose is several times slower on the Onn box.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The permanent key when this machine has it; otherwise the debug key (a local build only).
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

    // The shared Rust core (shared/core, libmedia_core.so) in its TV mode: channel lists, guides and timeshift's stream joining.
    sourceSets["main"].jniLibs.directories.add("build/rust")
}

// The shared Rust core in its TV mode (shared/core/rust.gradle.kts).
extra["rustMode"] = "tv"
extra["ndkVersion"] = android.ndkVersion
apply(from = rootProject.file("shared/core/rust.gradle.kts"))

// gradle.lockfile lists the outside code in the app, to check it for known holes. After changing a dependency:
// ./gradlew :tv:dependencies --configuration releaseRuntimeClasspath --write-locks
configurations.matching { it.name == "releaseRuntimeClasspath" }.configureEach { resolutionStrategy.activateDependencyLocking() }

dependencies {
    // Compose for TV: D-pad focus handling and TV-styled components.
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")

    // Playback. Media3 is imported by the player package only.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    // Annotations in Media3's FFmpeg extension (src/main/java/androidx), which comes as source.
    compileOnly("org.checkerframework:checker-qual:3.43.0")

    // Channel logos: Coil loads and caches the provider's logo images over the app's OkHttp;
    // Material icons stand in where a channel has no logo.
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")

    // Networking for source modules; JSON parsed by hand so provider quirks don't crash decoding.
    implementation("com.squareup.okhttp3:okhttp:5.5.0")

    // The hub client, event log and self-updater, shared with the Music app.
    implementation(project(":hubclient"))
    implementation(project(":platform-ui"))
    implementation(project(":platform-player"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

}
