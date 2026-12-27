plugins {
    id("com.android.application")
}

val arm64Only = providers.gradleProperty("arm64Only").orNull.toBoolean()
val supportedAbis = if (arm64Only) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64")
val ffmpegDirectory = rootProject.file("app/src/main/jniLibs")
val licenseAssets = layout.buildDirectory.dir("generated/ffmpeg-license")
val copyFfmpegLicense by tasks.registering(Copy::class) {
    from(rootProject.file("app/src/main/assets/ffmpeg-LGPL-2.1.txt"))
    into(licenseAssets)
}

android {
    namespace = "app.cove.ffmpeg"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.cove.ffmpeg"
        minSdk = 29
        targetSdk = 35
        versionCode = providers.gradleProperty("ffmpegModuleCode").orNull?.toInt() ?: 80104
        versionName = providers.gradleProperty("ffmpegModuleVersion").orNull ?: "8.1.4"
        ndk { abiFilters += supportedAbis }
    }
    sourceSets["main"].jniLibs.srcDir(ffmpegDirectory)
    sourceSets["main"].assets.srcDir(licenseAssets)
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

tasks.named("preBuild") {
    dependsOn(copyFfmpegLicense)
    doFirst {
        for (abi in supportedAbis) {
            for (tool in listOf("libffmpeg.so", "libffprobe.so")) {
                check(ffmpegDirectory.resolve("$abi/$tool").isFile) {
                    "Run tools/build-ffmpeg.sh for $abi before assembling the FFmpeg module."
                }
            }
        }
    }
}
