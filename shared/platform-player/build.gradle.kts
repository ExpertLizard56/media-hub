plugins {
    id("com.android.library")
}

/**
 * What every app's player shares (app.hub.player), built on Media3: counting the bytes a stream
 * brings in, and the playback log's common parts (stalls timed, the sound running dry, dropped
 * frames, decoders, the health line each minute). Each app keeps its own player and its own event
 * names; only the measuring is shared.
 */
android {
    namespace = "app.hub.player"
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
    // media3 asks for an older guava with a known hole (GHSA-xxph-c9ww-hj94). Take this out once media3 asks for this one or newer.
    constraints { api("com.google.guava:guava:33.7.2-android") }
    api(project(":hubclient"))
    // The same Media3 both apps use.
    api("androidx.media3:media3-exoplayer:1.11.1")
}
