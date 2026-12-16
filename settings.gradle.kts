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
        google()
        mavenCentral()
        // One UI (SESL) libraries by tribalfs: Apache-2.0 / MIT, published only on GitHub Packages, which needs a
        // token with read:packages even for public packages. Give it as gpr.user / gpr.key in ~/.gradle/gradle.properties
        // or as GITHUB_ACTOR / GITHUB_TOKEN in the environment; see docs/build-source.md.
        val gprUser = providers.gradleProperty("gpr.user").orElse(providers.environmentVariable("GITHUB_ACTOR")).orNull
        val gprKey = providers.gradleProperty("gpr.key").orElse(providers.environmentVariable("GITHUB_TOKEN")).orNull
        for (repo in listOf("sesl-androidx", "sesl-material-components-android", "oneui-design")) {
            maven {
                name = repo
                url = uri("https://maven.pkg.github.com/tribalfs/$repo")
                credentials { username = gprUser; password = gprKey }
                content { includeGroupByRegex("sesl\\..*"); includeGroup("io.github.tribalfs") }
            }
        }
    }
}
rootProject.name = "OneAEmu"
include(":app")
