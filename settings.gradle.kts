pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        val token = providers.environmentVariable("N2K02_PACKAGES_TOKEN").orNull
        require(!token.isNullOrBlank()) { "N2K02_PACKAGES_TOKEN is required for the shared libraries" }
        listOf("n2k02theme" to "theme", "n2k02updater" to "updater",
            "n2k02AdbCoreLibrary" to "adb-core", "n2k02NetworkCore" to "networkcore").forEach { (repo, artifact) ->
            maven {
                name = "N2K02_$artifact"
                url = uri("https://maven.pkg.github.com/N2K02/$repo")
                credentials { username = "N2K02"; password = token }
                content {
                    includeModule("dev.n2k02", artifact)
                    if (artifact == "networkcore") includeModule("dev.n2k02", "networkcore-updater")
                }
            }
        }
    }
}
rootProject.name = "LocalAdb"
include(":app")

// Test-only client is opt-in in CI; it never ships in the LocalADB APK.
if (providers.gradleProperty("withPermissionSmoke").orNull == "true") include(":permission-smoke")
