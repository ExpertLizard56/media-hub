plugins {
    id("com.android.library")
}

/**
 * The platform both apps (and any later one) are built on: reaching the Media Hub (server/) at home or
 * away ([app.hub.Hub]), the event log, device report and its upload (app.hub.diagnostics), updating
 * from the hub (app.hub.update), saving files safely (app.hub.store), the network coming back
 * (app.hub.net), search text (app.hub.text) and pictures (app.hub.image).
 */
android {
    namespace = "app.hub"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // OkHttp is in Hub's and Updater's signatures, so the apps see it through this module too.
    api("com.squareup.okhttp3:okhttp:5.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    // Already in both apps (through Compose and Media3), at these versions.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.core:core-ktx:1.18.0")
    // Pictures (HubImageLoader): the versions both apps already use; api, since apps call Coil directly too.
    api("io.coil-kt.coil3:coil-compose:3.6.3")
    api("io.coil-kt.coil3:coil-network-okhttp:3.6.3")

}
