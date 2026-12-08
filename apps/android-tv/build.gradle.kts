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
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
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
androidComponents.onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(tvBrandAssets, TvBrandAssets::output)
}
