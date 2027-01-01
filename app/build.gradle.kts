plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

val arm64Only = providers.gradleProperty("arm64Only").orNull.toBoolean()
val ytDlpVersion = "2026.12.12"
val streamlinkVersion = "8.7.0"

android {
    namespace = "app.cove"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.cove.gallery"
        minSdk = 29
        targetSdk = 37
        versionCode = 16
        versionName = "2.8.0"
        buildConfigField("String", "FFMPEG_VERSION", "\"8.1.4\"")
        buildConfigField("String", "STREAMLINK_VERSION", "\"$streamlinkVersion\"")
        ndk {
            abiFilters += setOf("arm64-v8a", "x86_64")
            if (arm64Only) abiFilters.remove("x86_64")
        }
    }
    packaging {
        jniLibs {
            // Android runs the FFmpeg executables from the extracted native library directory.
            useLegacyPackaging = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        pyc { pip = false }
        extractPackages("streamlink", "pycountry")
        pip {
            options("--find-links", layout.projectDirectory.dir("streamlink-wheels").asFile.path)
            install("gallery-dl==1.32.23")
            install("requests==2.32.5")
            install("packaging==25.0")
            install("yt-dlp[default]==$ytDlpVersion")
            install("streamlink==$streamlinkVersion")
            install("lxml==5.3.0")
            install("chaquopy-libxml2==2.13.9")
            install("chaquopy-libxslt==1.1.43")
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("net.lingala.zip4j:zip4j:2.12.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}

tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
}
