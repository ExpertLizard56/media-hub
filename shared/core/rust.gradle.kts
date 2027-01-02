// Builds the shared Rust core (shared/core, libmedia_core.so) in this app's mode, for each
// processor the app ships for, with the NDK's own compilers. Applied by tv/ and music/ after they
// set extra["rustMode"] ("tv" or "music") and extra["ndkVersion"]; the app adds build/rust to its
// jniLibs. -Pabis=x86_64 builds just one (an emulator) for a quicker build.
import java.util.Properties

val mode = extra["rustMode"] as String
val ndkVersion = extra["ndkVersion"] as String
val sdkDir: String? = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
}.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME")

val processors = mapOf(
    "armeabi-v7a" to Pair("armv7-linux-androideabi", "armv7a-linux-androideabi"),
    "arm64-v8a" to Pair("aarch64-linux-android", "aarch64-linux-android"),
    "x86_64" to Pair("x86_64-linux-android", "x86_64-linux-android"),
)
val wantedAbis = (findProperty("abis") as String?)?.split(",") ?: processors.keys.toList()
val rustLibs = layout.buildDirectory.dir("rust").get().asFile
// One folder per mode, so building one app doesn't throw away the other's compiled code.
val rustTarget = "${System.getProperty("user.home")}/.cargo-target/media-core-$mode"
val rustBuilds = wantedAbis.map { abi ->
    val (target, compiler) = processors.getValue(abi)
    tasks.register<Exec>("rust-$abi") {
        val ndk = "$sdkDir/ndk/$ndkVersion"
        val bin = "$ndk/toolchains/llvm/prebuilt/windows-x86_64/bin"
        val name = target.replace('-', '_')
        workingDir = rootProject.file("shared/core")
        environment("CARGO_TARGET_DIR", rustTarget)
        environment("ANDROID_NDK_HOME", ndk)
        environment("CARGO_TARGET_${name.uppercase()}_LINKER", "$bin/${compiler}26-clang.cmd")
        environment("CC_$name", "$bin/${compiler}26-clang.cmd")
        environment("AR_$name", "$bin/llvm-ar.exe")
        commandLine("cargo", "build", "--release", "--lib", "--features", mode, "--target", target)
        doLast {
            // A sync, so nothing else (an older library's name) stays in the folder.
            sync {
                from("$rustTarget/$target/release/libmedia_core.so")
                into(File(rustLibs, abi))
            }
        }
    }
}
// A processor left out of this build mustn't keep an old copy of the library.
val rustClean = tasks.register("rustClean") {
    doLast { processors.keys.filter { it !in wantedAbis }.forEach { File(rustLibs, it).deleteRecursively() } }
}
tasks.named("preBuild") { dependsOn(rustBuilds, rustClean) }
