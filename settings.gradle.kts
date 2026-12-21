// DSH-Mizar Android client.
//
// Two modules, for the same reason the iOS side is a Swift package plus an app
// target: `mizarkit` is the protocol layer and its tests run on a plain JVM in
// about a second, while anything that needs a device or an emulator costs far
// more per iteration. The app module owns the Compose UI, Firebase Messaging and
// the notification plumbing, none of which the protocol layer should depend on.
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "dsh-mizar-android"

include(":mizarkit")
// Compiles mizarkit's sources against android.jar so a JDK-only method cannot
// reach a phone. Ships nothing; see the module's build file.
//
// Excluded during Android Studio / IntelliJ Gradle Sync by default because it
// intentionally shares `mizarkit/src/main/kotlin` as its source root (which
// triggers duplicate content root warnings in the IDE) and requires API 26's
// `android.jar` at configuration time. CLI builds, CI, and Run Configurations
// (including `./gradlew :mizarkit-android-api:androidApiCheck`) still include
// it normally. Pass `-PincludeAndroidApiCheck=true` to force-include in Sync.
val isIdeSync = System.getProperty("idea.sync.active").toBoolean()
val forceIncludeApiCheck = providers.gradleProperty("includeAndroidApiCheck")
    .map { it.toBoolean() }
    .getOrElse(false)
if (!isIdeSync || forceIncludeApiCheck) {
    include(":mizarkit-android-api")
}
// The local agent: the iOS local kernel's JavaScript bundle on QuickJS with the
// Android host bridged in. A library so the PoC can be exercised without the
// app; see localagent/README.md.
include(":localagent")
include(":app")
