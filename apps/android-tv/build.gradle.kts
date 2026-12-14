plugins {
    id("com.android.application") version "8.13.2"
}

android {
    namespace = "com.everyonesoftware.tuber.tv"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.everyonesoftware.tuber.tv"
        minSdk = 26
        targetSdk = 36
        val ciVersion = providers.gradleProperty("tuberTvBuildVersion").orNull
        if (ciVersion != null) {
            require(Regex("0\\.1\\.[1-9][0-9]{0,8}").matches(ciVersion)) { "Invalid Android TV build version" }
        }
        versionCode = ciVersion?.substringAfterLast('.')?.toInt() ?: 1
        versionName = ciVersion ?: "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The native TV app does not use profile initialization or its exported receiver.
configurations.configureEach {
    exclude(group = "androidx.profileinstaller", module = "profileinstaller")
}

dependencies {
    implementation("net.everyonesoftware.android:updates-ui:0.1.15") {
        // TV uses the client, verifier and installer with its native Views, not the Compose panel.
        exclude(group = "androidx.compose")
        exclude(group = "androidx.compose.runtime")
        exclude(group = "androidx.compose.ui")
        exclude(group = "androidx.compose.foundation")
        exclude(group = "androidx.compose.material")
        exclude(group = "androidx.compose.material3")
    }
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}

// Reuse provider transports and device ID storage without pulling in phone UI.
abstract class TvAccountSources : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun copySources() = files.sync {
        from(sources) {
            into("com/everyonesoftware/yourtube")
            filesMatching("VideoPublication.java") {
                filter { line: String ->
                    if (line == "package com.everyonesoftware.yourtube;")
                        "$line\n\nimport com.everyonesoftware.tuber.tv.R;"
                    else line
                }
            }
        }
        into(output)
    }.let { Unit }
}

val tvAccountSources = tasks.register<TvAccountSources>("tvAccountSources") {
    val phone = layout.projectDirectory.dir("../android/app/src/main/java/com/everyonesoftware/yourtube")
    sources.from(listOf("YouTubeAuth", "TvYouTubeAuth", "YouTubeLoginStore", "HistoryResults", "WatchPlayerContext",
        "VideoThumbnails", "VideoPublication", "VideoPublicationDates", "PublicVideoSearch", "PublicVideoSource", "PublicMediaDataSource", "PublicCaptions",
        "DashIndexAlignment", "DashSegmentIndex", "VideoChapters", "StreamDiscovery", "PlayerReadyTiming", "VideoAccountClient",
        "WatchProgress")
        .map { phone.file("$it.java") })
    output.set(layout.buildDirectory.dir("generated/tvAccountSources"))
}

abstract class TvBrandAssets : DefaultTask() {
    @get:InputFile abstract val logo: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun copyLogo() = files.sync {
        from(logo) { into("drawable-nodpi") }
        into(output)
    }.let { Unit }
}

val tvBrandAssets = tasks.register<TvBrandAssets>("tvBrandAssets") {
    logo.set(layout.projectDirectory.file("../android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png"))
    output.set(layout.buildDirectory.dir("generated/tvBrandAssets"))
}

abstract class TvSharedAsset : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val asset: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun copyAsset() = files.sync {
        from(asset)
        into(output)
    }.let { Unit }
}

val tvPlaybackFixture = tasks.register<TvSharedAsset>("tvPlaybackFixture") {
    asset.set(layout.projectDirectory.file("../windows/YourTube.Playback.NativeValidation/Fixtures/video.mp4"))
    output.set(layout.buildDirectory.dir("generated/tvPlaybackFixture"))
}

val tvCaptionAudioFixture = tasks.register<TvSharedAsset>("tvCaptionAudioFixture") {
    asset.set(layout.projectDirectory.file("../windows/YourTube.Playback.NativeValidation/Fixtures/audio.mp4"))
    output.set(layout.buildDirectory.dir("generated/tvCaptionAudioFixture"))
}

val tvPlaybackNotice = tasks.register<TvSharedAsset>("tvPlaybackNotice") {
    asset.set(layout.projectDirectory.file("../android/app/src/main/assets/YoutubeExplode-NOTICE.txt"))
    output.set(layout.buildDirectory.dir("generated/tvPlaybackNotice"))
}

androidComponents.onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(tvBrandAssets, TvBrandAssets::output)
    variant.sources.java?.addGeneratedSourceDirectory(tvAccountSources, TvAccountSources::output)
    variant.sources.assets?.addGeneratedSourceDirectory(tvPlaybackNotice, TvSharedAsset::output)
    variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(tvPlaybackFixture, TvSharedAsset::output)
    variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(tvCaptionAudioFixture, TvSharedAsset::output)
}
