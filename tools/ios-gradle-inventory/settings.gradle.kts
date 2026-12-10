// Standalone KMP-only inventory project; no Android SDK/NDK plugin is applied.
pluginManagement { repositories { gradlePluginPortal(); google(); mavenCentral() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "nuvio-ios-full-gradle-graph"
