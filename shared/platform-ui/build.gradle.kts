plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * The screen kit every app is built from (app.hub.ui): one set of components for a remote (the Onn
 * boxes) and for touch (phones, tablets). Foundation and BasicText only, with our own colours
 * (Tokens), so neither Material library comes along. The TV app's remote know-how lives here: how
 * lists scroll as the highlight moves, Select held, focus that takes when a screen changes.
 */
android {
    namespace = "app.hub.ui"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    // The same Compose the apps use.
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    api(composeBom)
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.ui:ui")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // BackSteps: the system Back button (BackHandler), the version both apps use.
    implementation("androidx.activity:activity-compose:1.13.0")
    // HubImage (Art.kt): pictures through the app's image loader (hubclient's HubImageLoader), same version.
    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
}
