pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val mirror = providers.environmentVariable("ANDROID_COMMON_MAVEN_MIRROR").orNull?.takeIf { it.isNotBlank() }
            ?: "https://everyonesoftware.github.io/android-common-maven/maven2/"
        val endpoint = uri(mirror)
        require(endpoint.scheme == "https" && endpoint.host != null && endpoint.userInfo == null &&
            endpoint.query == null && endpoint.fragment == null) { "Android Common Maven mirror must be a public HTTPS URL" }
        exclusiveContent {
            forRepository { maven { url = endpoint } }
            filter {
                includeModule("net.everyonesoftware.android", "updates-ui")
                includeModule("net.everyonesoftware.android", "apk-transfer")
            }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "TuberTV"
