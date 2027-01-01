@file:Suppress("UnstableApiUsage")

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
    // Resolve Android Gradle Plugin from Google's canonical Maven artifact.
    // This avoids relying on the separately published plugin-marker artifact.
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.android.application" ||
                requested.id.id == "com.android.library"
            ) {
                useModule("com.android.tools.build:gradle:${requested.version}")
            }
        }
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "saltfish-shell"
include(":app")
include(":ai-api")
include(":adb-plugin")
include(":stellar-adb")
include(":stellar-embedded")

// The full assistant is optional: drop the module (or build the AAR into
// app/libs) and the host keeps compiling with every AI entry hidden.
val aiEnabled = providers.gradleProperty("ai").orNull?.toBoolean() ?: true
if (aiEnabled && file("ai/build.gradle.kts").isFile) {
    include(":ai")
}
