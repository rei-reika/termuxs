pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        google()
        maven("https://repo1.maven.org/maven2")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "TermuxS"

// Upstream termux-app native terminal & bootstrap modules
include(":terminal-emulator")
include(":terminal-view")
include(":termux-shared")

// Modern Kotlin + Material 3 GUI application module (applicationId: com.android.termuxs)
include(":app")
