plugins {
    alias(libs.plugins.agp.app) apply false
    alias(libs.plugins.agp.library) apply false
    alias(libs.plugins.kotlin) apply false
    alias(libs.plugins.compose.compiler) apply false
}

extra["androidMinSdkVersion"] = 29 // Android 10 baseline; API 29 and below use the legacy terminal activation path
extra["androidTargetSdkVersion"] = 36
extra["androidCompileSdkVersion"] = 37
extra["androidCompileSdkVersionMinor"] = 2
extra["androidBuildToolsVersion"] = "36.0.0" // Build tools remain independent from compileSdk; minSdk 29 keeps Android 10 support
extra["androidCompileNdkVersion"] = libs.versions.ndk.get()
extra["androidSourceCompatibility"] = JavaVersion.VERSION_21
extra["androidTargetCompatibility"] = JavaVersion.VERSION_21
extra["managerVersionCode"] = getVersionCode()
extra["managerVersionName"] = getVersionName()

fun getGitCommitCount(): Int {
    val process = Runtime.getRuntime().exec(arrayOf("git", "rev-list", "--count", "HEAD"))
    return process.inputStream.bufferedReader().use { it.readText().trim().toInt() }
}

private fun git(vararg args: String): String =
    Runtime.getRuntime().exec(arrayOf("git") + args)
        .inputStream.bufferedReader().use { it.readText().trim() }

fun getGitDescribe(): String {
    // Only version tags. The repository also carries the rolling `manager-ci`
    // tag, and without the pattern it becomes the version name, so every APK
    // was called SukiSU_Nova_manager-ci_<code>-<abi>-release.apk.
    val described = git("describe", "--tags", "--always", "--abbrev=0", "--match", "v[0-9]*")
    // --always falls back to a commit hash when no version tag is reachable, and a
    // hash in the file name is noise: use the newest version tag instead.
    if (described.isNotEmpty() && !described.matches(Regex("^[0-9a-f]{7,40}$"))) {
        return described
    }
    return git("tag", "--list", "v*", "--sort=-v:refname")
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
        ?: "dev"
}

fun getVersionCode(): Int {
    // Theme packages require manager versionCode 35000 or newer.
    // Keep the build number increasing from this compatibility baseline.
    return 35000 + getGitCommitCount()
}

fun getVersionName(): String {
    // Saltfish Shell Android manager UI release line.
    return "1.0"
}