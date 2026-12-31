plugins {
    id("com.android.library")
}

// Code used by both the phone and TV apps. Both standalone builds include this directory, so
// the TV build keeps its own outputs instead of sharing the phone build's.
if (rootProject.name == "TuberTV") {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("shared"))
}

android {
    namespace = "com.everyonesoftware.tuber.shared"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api("com.squareup.okhttp3:okhttp:4.12.0")
    api("androidx.media3:media3-exoplayer:1.8.0")
    api("androidx.media3:media3-exoplayer-dash:1.8.0")
}
