package com.sukisu.nova.data.repository

import okhttp3.Request

/**
 * Saltfish permanent backend (Tiana Function, direct mode).
 *
 * The Function Token is the single-instance public entry token described by
 * Tiana's direct Function mode. It contains no user identity, never expires,
 * and is intentionally shipped with the app so the admin backend needs no
 * manual token pairing.
 */
object TianaBackend {
    const val BASE_URL = "https://ep-4td6zj2ejb1g6m4btqk2r8d9p2.ep.tianacloud.com"
    const val FUNCTION_TOKEN = "tia_1iK1p4kInNCGctjcY1sOwN4XUs8ydUxSvwoOoFB9jItU"

    fun isTianaUrl(url: String): Boolean =
        url.startsWith("$BASE_URL/")

    fun request(path: String): Request.Builder =
        Request.Builder().url("$BASE_URL$path").withTianaAuth()

    fun authorize(builder: Request.Builder): Request.Builder = builder.withTianaAuth()

    fun Request.Builder.withTianaAuth(): Request.Builder =
        header("Authorization", "Bearer $FUNCTION_TOKEN")
            .header("Cache-Control", "no-cache")
}