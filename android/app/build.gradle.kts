import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.surge.dm"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.surge.dm"
        minSdk = 29
        targetSdk = 35
        versionCode = 32
        versionName = "1.0.32"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The key that signs Surge isn't part of its source: signing.properties says where it is. Without it, the result is
    // signed with the key of the computer it is built on, and can't take the place of a Surge from its page.
    val signing = Properties().apply { rootProject.file("signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
    signingConfigs {
        if (!signing.isEmpty) create("surge") {
            storeFile = rootProject.file(signing.getProperty("file"))
            storePassword = signing.getProperty("password")
            keyAlias = signing.getProperty("alias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("surge") ?: signingConfigs.getByName("debug")
        }
        debug {
            signingConfig = signingConfigs.findByName("surge") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Android lets an app say everything a browser says, Java only when it is told to.
            all { it.systemProperty("sun.net.http.allowRestrictedHeaders", "true") }
        }
    }
    packaging {
        jniLibs {
            // Unpacked on installing: Python and QuickJS (see tools/youtube_runtime.py) are programs that get started.
            useLegacyPackaging = true
            keepDebugSymbols += listOf("**/libpython.so", "**/libpyparts.so", "**/libqjs.so")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    // The back gesture. Newer than what activity and Compose ask for: until 1.2 the app crashed when a menu closed while
    // somebody was swiping back (BackSwipeTest).
    implementation("androidx.navigationevent:navigationevent-compose:1.2.0")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Finding files in web pages: jsoup reads their source, webkit controls the hidden browser.
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("androidx.webkit:webkit:1.18.0")

    // Linking a PC: the camera, and reading the QR code it sees.
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.zxing:core:3.6.0")

    // Torrents. Only the Java classes: the library behind them (src/main/jniLibs/*/libtorrent4j.so) is built by
    // tools/torrent_library.sh, from the stable libtorrent. The ready-made one holds an unfinished version that crashes.
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")

    // JVM screen rendering (Robolectric) used to check the UI without a device.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
