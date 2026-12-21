package com.sukisu.nova.data.repository

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

class SaltfishAppUpdater(
    private val context: Context,
    private val client: OkHttpClient = ksuApp.okhttpClient,
) {
    suspend fun downloadAndInstall(update: SaltfishAppUpdateInfo) = withContext(Dispatchers.IO) {
        require(update.versionCode > installedVersionCode()) {
            context.getString(R.string.app_update_not_newer)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permissionIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(permissionIntent) }
            throw IOException(context.getString(R.string.app_update_unknown_sources))
        }

        val apk = File.createTempFile("saltfish-shell-update-", ".apk", context.cacheDir)
        try {
            download(update, apk)
            verifyApk(update, apk)
            submitInstall(apk)
        } finally {
            apk.delete()
        }
    }

    private fun download(update: SaltfishAppUpdateInfo, destination: File) {
        val request = Request.Builder().url(update.downloadUrl).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(context.getString(R.string.app_update_download_failed))
            }
            val finalUrl = response.request.url
            if (!finalUrl.isHttps || finalUrl.host !in ALLOWED_DOWNLOAD_HOSTS) {
                throw IOException(context.getString(R.string.app_update_download_failed))
            }
            val body = response.body
            if (body.contentLength() > MAX_APK_BYTES) {
                throw IOException(context.getString(R.string.app_update_download_failed))
            }
            val digest = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_APK_BYTES) {
                            throw IOException(context.getString(R.string.app_update_download_failed))
                        }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            val actualSha256 = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            if (!actualSha256.equals(update.sha256, ignoreCase = true)) {
                throw IOException(context.getString(R.string.app_update_checksum_mismatch))
            }
        }
    }

    private fun verifyApk(update: SaltfishAppUpdateInfo, apk: File) {
        val candidate = context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags())
            ?: throw IOException(context.getString(R.string.app_update_invalid_apk))
        if (candidate.packageName != BuildConfig.APPLICATION_ID ||
            candidate.longVersionCodeCompat() != update.versionCode ||
            candidate.versionName != update.versionName
        ) {
            throw IOException(context.getString(R.string.app_update_invalid_apk))
        }
        val installed = context.packageManager.getPackageInfo(context.packageName, signingFlags())
        if (!sameSignature(candidate, installed)) {
            throw IOException(context.getString(R.string.app_update_signature_mismatch))
        }
    }

    private fun signingFlags(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        @Suppress("DEPRECATION")
        PackageManager.GET_SIGNATURES
    }

    private fun PackageInfo.longVersionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else {
            @Suppress("DEPRECATION")
            versionCode.toLong()
        }

    @Suppress("DEPRECATION")
    private fun sameSignature(candidate: PackageInfo, installed: PackageInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val candidateSigners = candidate.signingInfo?.apkContentsSigners ?: return false
            return candidateSigners.isNotEmpty() && candidateSigners.all { signer ->
                context.packageManager.hasSigningCertificate(
                    context.packageName,
                    signer.toByteArray(),
                    PackageManager.CERT_INPUT_RAW_X509,
                )
            }
        }
        val candidateSignatures = candidate.signatures ?: return false
        val installedSignatures = installed.signatures ?: return false
        return candidateSignatures.isNotEmpty() && candidateSignatures.all { signature ->
            installedSignatures.any { it == signature }
        }
    }

    @SuppressLint("RequestInstallPackagesPolicy")
    private fun submitInstall(apk: File) {
        val installer = context.packageManager.packageInstaller
        val sessionId = installer.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(BuildConfig.APPLICATION_ID)
                setSize(apk.length())
            },
        )
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("saltfish-shell.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callback = Intent(context, SaltfishAppUpdateInstallReceiver::class.java)
                    .setAction(SaltfishAppUpdateInstallReceiver.ACTION_INSTALL_RESULT)
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    android.app.PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }
                val pendingIntent = android.app.PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callback,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                )
                session.commit(pendingIntent.intentSender)
                committed = true
            }
        } finally {
            if (!committed) installer.abandonSession(sessionId)
        }
    }

    private fun installedVersionCode(): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return info.longVersionCodeCompat()
    }

    companion object {
        private const val MAX_APK_BYTES = 512L * 1024L * 1024L
        private val ALLOWED_DOWNLOAD_HOSTS = setOf("github.com", "release-assets.githubusercontent.com")
    }
}
