package com.sukisu.nova.ui.util.module

data class LatestVersionInfo(
    val versionCode: Long = 0L,
    val downloadUrl: String = "",
    val changelog: String = "",
    val sha256: String = "",
    val versionName: String = "",
    val forceUpdate: Boolean = false,
)
