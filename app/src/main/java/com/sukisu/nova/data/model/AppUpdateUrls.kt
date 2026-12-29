package com.sukisu.nova.data.model

import com.sukisu.nova.data.repository.TianaBackend

/**
 * Trusted download locations for official Saltfish Shell update packages.
 * Releases are used by CI builds; the admin panel publishes uploads to the
 * project's GitHub Pages /apk/ directory or the permanent Saltfish backend.
 */
object AppUpdateUrls {
    const val RELEASE_ASSET_PREFIX =
        "https://github.com/zoop0/Saltfish-Shell/releases/download/"
    const val PAGES_ASSET_PREFIX =
        "https://zoop0.github.io/Saltfish-Shell/apk/"
    const val CDN_ASSET_PREFIX =
        "https://aka.doubaocdn.com/s/"

    fun isAllowed(url: String): Boolean {
        val value = url.trim()
        val trusted = value.startsWith(RELEASE_ASSET_PREFIX) ||
            value.startsWith(PAGES_ASSET_PREFIX) ||
            value.startsWith(CDN_ASSET_PREFIX) ||
            value.startsWith("${TianaBackend.BASE_URL}/apk/")
        if (!trusted) return false
        if (value.startsWith(CDN_ASSET_PREFIX)) return true
        return value.substringBefore('?').endsWith(".apk", ignoreCase = true)
    }
}