package com.sukisu.nova.data.model

/**
 * Trusted download locations for official Saltfish Shell update packages.
 * Releases are used by CI builds; the admin panel publishes uploads to the
 * project's GitHub Pages /apk/ directory, so both locations must be accepted.
 */
object AppUpdateUrls {
    const val RELEASE_ASSET_PREFIX =
        "https://github.com/zoop0/Saltfish-Shell/releases/download/"
    const val PAGES_ASSET_PREFIX =
        "https://zoop0.github.io/Saltfish-Shell/apk/"

    fun isAllowed(url: String): Boolean {
        val value = url.trim()
        if (!value.startsWith(RELEASE_ASSET_PREFIX) && !value.startsWith(PAGES_ASSET_PREFIX)) {
            return false
        }
        return value.substringBefore('?').endsWith(".apk", ignoreCase = true)
    }
}