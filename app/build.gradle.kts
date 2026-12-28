plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.example.livetv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.livetv"   // <-- rename to your own, e.g. com.yourname.livetv
        minSdk = 24                            // Android 7.0 — covers Shield TV comfortably
        targetSdk = 34
        versionCode = 8
        versionName = "1.0.0-beta8"
    }

    buildTypes {
        release {
            // Signed with the same key as the debug builds already installed, so a release build updates them in
            // place and keeps playlists, favorites and recordings. Android only accepts updates signed with this key
            // (~/.android/debug.keystore): keep a copy of it. Personal sideloading only, not for an app store.
            signingConfig = signingConfigs.getByName("debug")
            // R8 strips code and resources nothing uses and optimizes the rest (smaller, quicker to open).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    testImplementation("junit:junit:4.13.2")

    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")      // HLS / .m3u8 streams
    implementation("androidx.media3:media3-ui:$media3")
    implementation(files("libs/ffmpeg-decoder.aar"))     // Dolby Digital sound; see third_party/ffmpeg

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Channel logos (cached, recycled-view safe image loading).
    implementation("io.coil-kt:coil:2.6.0")

    // --- M1: local persistence ---
    // Encrypted, on-device credential storage (backed by the Android Keystore).
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // Pulled in by Media3 and AndroidX at 33.0.0; 33.7.2 fixes a memory-exhaustion bug in Java deserialization (GHSA-xxph-c9ww-hj94).
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") { because("security fix; same API as 33.0.0") }
    }

    // Room: cached channels (offline-tolerant) + persistent favorites.
    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")
}

// Android's emulator-test tooling (not part of the app) brings old copies of these libraries. Newer ones of the same
// release line are used there; nothing here reaches the APK.
configurations.matching { it.name.startsWith("_internal-unified-test-platform") }.configureEach {
    resolutionStrategy.eachDependency {
        when {
            requested.group == "io.netty" -> useVersion("4.1.137.Final")
            requested.group == "com.google.protobuf" && requested.name == "protobuf-java" -> useVersion("3.25.5")
            requested.group == "commons-io" && requested.name == "commons-io" -> useVersion("2.14.0")
        }
    }
}
