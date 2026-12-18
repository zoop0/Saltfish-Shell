@file:Suppress("UnstableApiUsage")
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "KernelSU"
include(":app")
include(":ai-api")
include(":shell-app")

val aiEnabled = providers.gradleProperty("ai").orNull?.toBoolean() ?: true
if (aiEnabled && file("ai/build.gradle.kts").isFile) {
    include(":ai")
}
