package com.sukisu.nova.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdateManifestParserTest {
    private fun manifest(
        status: String = "published",
        packageName: String = "com.sukisu.nova",
        downloadUrl: String = "https://github.com/zoop0/Saltfish-Shell/releases/download/v1.2.0/SaltfishShell.apk",
        sha256: String = "a".repeat(64),
        forceUpdate: Boolean? = null,
    ) = """
        {
          "schema": 1,
          "status": "$status",
          "packageName": "$packageName",
          "versionName": "1.2.0",
          "versionCode": 120,
          "changelog": "Bug fixes",
          ${forceUpdate?.let { "\"forceUpdate\": $it," } ?: ""}
          "apk": {
            "fileName": "SaltfishShell.apk",
            "downloadUrl": "$downloadUrl",
            "sha256": "$sha256",
            "sizeBytes": 123456
          }
        }
    """.trimIndent()

    @Test
    fun acceptsOnlyPublishedOfficialPackageWithChecksum() {
        val result = AppUpdateManifestParser.parse(manifest(), "com.sukisu.nova")
        requireNotNull(result)
        assertEquals(120L, result.versionCode)
        assertEquals("1.2.0", result.versionName)
        assertEquals("a".repeat(64), result.sha256)
        assertEquals("Bug fixes", result.changelog)
        assertEquals(false, result.forceUpdate)
        assertEquals(123456L, result.sizeBytes)
    }

    @Test
    fun acceptsAdminUploadedPagesApkUrl() {
        val result = AppUpdateManifestParser.parse(
            manifest(downloadUrl = "https://zoop0.github.io/Saltfish-Shell/apk/Saltfish_Shell_1.0.apk"),
            "com.sukisu.nova",
        )
        requireNotNull(result)
        assertEquals("https://zoop0.github.io/Saltfish-Shell/apk/Saltfish_Shell_1.0.apk", result.downloadUrl)
    }

    @Test
    fun rejectsNonApkPathsAndOtherPagesProjects() {
        assertNull(
            AppUpdateManifestParser.parse(
                manifest(downloadUrl = "https://zoop0.github.io/Saltfish-Shell/apk/readme.txt"),
                "com.sukisu.nova",
            ),
        )
        assertNull(
            AppUpdateManifestParser.parse(
                manifest(downloadUrl = "https://zoop0.github.io/Other-Project/apk/app.apk"),
                "com.sukisu.nova",
            ),
        )
    }

    @Test
    fun parsesForcedUpdateFlagAndKeepsItOptionalForOlderManifests() {
        val forced = AppUpdateManifestParser.parse(manifest(forceUpdate = true), "com.sukisu.nova")
        requireNotNull(forced)
        assertEquals(true, forced.forceUpdate)

        val optional = AppUpdateManifestParser.parse(manifest(forceUpdate = false), "com.sukisu.nova")
        requireNotNull(optional)
        assertEquals(false, optional.forceUpdate)
    }

    @Test
    fun rejectsMalformedForcedUpdateFlag() {
        val malformed = manifest().replace(
            "\"changelog\": \"Bug fixes\",",
            "\"changelog\": \"Bug fixes\",\n  \"forceUpdate\": \"yes\",",
        )
        assertNull(AppUpdateManifestParser.parse(malformed, "com.sukisu.nova"))
    }

    @Test
    fun rejectsCandidateOrDisabledManifest() {
        assertNull(AppUpdateManifestParser.parse(manifest(status = "disabled"), "com.sukisu.nova"))
        assertNull(AppUpdateManifestParser.parse(manifest(status = "candidate_only_not_published"), "com.sukisu.nova"))
    }

    @Test
    fun rejectsDifferentPackageAndUntrustedAssetHost() {
        assertNull(AppUpdateManifestParser.parse(manifest(packageName = "com.other.app"), "com.sukisu.nova"))
        assertNull(
            AppUpdateManifestParser.parse(
                manifest(downloadUrl = "https://example.com/SaltfishShell.apk"),
                "com.sukisu.nova",
            ),
        )
    }

    @Test
    fun rejectsMissingOrMalformedChecksum() {
        assertNull(AppUpdateManifestParser.parse(manifest(sha256 = "1234"), "com.sukisu.nova"))
    }
}
