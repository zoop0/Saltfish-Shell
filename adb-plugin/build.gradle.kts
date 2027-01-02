@file:Suppress("UnstableApiUsage")

plugins {
    alias(libs.plugins.agp.app)
    alias(libs.plugins.compose.compiler)
}

val androidCompileSdkVersion = rootProject.extra["androidCompileSdkVersion"] as Int
val androidCompileSdkVersionMinor = rootProject.extra["androidCompileSdkVersionMinor"] as Int
val androidBuildToolsVersion = rootProject.extra["androidBuildToolsVersion"] as String
val androidMinSdkVersion = rootProject.extra["androidMinSdkVersion"] as Int
val androidTargetSdkVersion = rootProject.extra["androidTargetSdkVersion"] as Int
val androidSourceCompatibility = rootProject.extra["androidSourceCompatibility"] as JavaVersion
val androidTargetCompatibility = rootProject.extra["androidTargetCompatibility"] as JavaVersion

// The plugin deliberately reuses Saltfish Shell's own launcher artwork. Pull the
// binary assets from the app module at build time so the plugin APK ships the
// exact same icon without duplicating binaries in the source tree.
abstract class CopyPluginIconsTask : DefaultTask() {
    @get:InputFiles
    abstract val iconFiles: ConfigurableFileCollection

    @get:Internal
    abstract val resRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copyIcons() {
        val root = resRoot.get().asFile
        val out = outputDir.get().asFile
        out.deleteRecursively()
        iconFiles.files.forEach { source ->
            val target = out.resolve(source.relativeTo(root).path)
            target.parentFile?.mkdirs()
            source.copyTo(target, overwrite = true)
        }
    }
}

val copyPluginIcons = tasks.register<CopyPluginIconsTask>("copyPluginIcons") {
    resRoot.set(layout.projectDirectory.dir("../app/src/main/res"))
    iconFiles.from(
        file("../app/src/main/res/drawable-nodpi/ic_launcher_standard.webp"),
        file("../app/src/main/res/drawable-xxxhdpi/ic_launcher_fish_art.png"),
        file("../app/src/main/res/mipmap-hdpi/ic_launcher.webp"),
        file("../app/src/main/res/mipmap-mdpi/ic_launcher.webp"),
        file("../app/src/main/res/mipmap-xhdpi/ic_launcher.webp"),
        file("../app/src/main/res/mipmap-xxhdpi/ic_launcher.webp"),
        file("../app/src/main/res/mipmap-xxxhdpi/ic_launcher.webp"),
    )
}

android {
    namespace = "com.sukisu.nova.adbplugin"

    compileSdk {
        version =
            release(androidCompileSdkVersion) {
                minorApiLevel = androidCompileSdkVersionMinor
            }
    }
    buildToolsVersion = androidBuildToolsVersion

    defaultConfig {
        applicationId = "com.sukisu.nova.adbplugin"
        minSdk = androidMinSdkVersion
        targetSdk = androidTargetSdkVersion
        versionCode = 10115
        versionName = "1.1.15"
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
        prefab = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Must use the same signing certificate as Saltfish Shell so the
            // signature-level BIND_ADB_PLUGIN permission and APK verification pass.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = androidSourceCompatibility
        targetCompatibility = androidTargetCompatibility
    }

    ndkVersion = (rootProject.extra["androidCompileNdkVersion"] as String)

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.0"
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

base {
    archivesName.set("Saltfish_ADB_Plugin_1.1.15")
}

androidComponents {
    onVariants { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(copyPluginIcons, CopyPluginIconsTask::outputDir)
    }
}

dependencies {
    implementation(project(":stellar-adb"))
    implementation("io.github.vvb2060.ndk:boringssl:20250114")
    implementation("org.conscrypt:conscrypt-android:2.5.2")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.80")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material.icons.core)
    implementation(files("libs/material-icons-stellar.jar"))
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.navigationevent.compose)
}
