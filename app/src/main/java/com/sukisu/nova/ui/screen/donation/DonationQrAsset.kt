package com.sukisu.nova.ui.screen.donation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.media.MediaScannerConnection
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The QR image is stored encrypted in the APK. This is obfuscation at rest,
 * not DRM: the key is present in the client and the rendered image can be copied.
 */
object DonationQrAsset {
    private const val ASSET_PATH = "donation/reward_qr.enc.b64"
    private const val KEY_B64 = "2Xa+EqjTLrRC8QM89H+sDIYKD3dTlG6Z3+SN0zSDhPQ="
    private val AAD = "com.sukisu.nova:donation-reward-qr:v1".toByteArray()

    suspend fun load(context: Context): ByteArray = withContext(Dispatchers.IO) {
        val encoded = context.assets.open(ASSET_PATH).bufferedReader(Charsets.US_ASCII).use { it.readText() }
        val encrypted = Base64.decode(encoded, Base64.DEFAULT)
        require(encrypted.size > 12 + 16) { "Encrypted reward image is incomplete" }
        val key = SecretKeySpec(Base64.decode(KEY_B64, Base64.DEFAULT), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypted, 0, 12))
        cipher.updateAAD(AAD)
        cipher.doFinal(encrypted, 12, encrypted.size - 12)
    }

    private fun imageFormat(image: ByteArray): Pair<String, String> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, options)
        val mime = options.outMimeType?.takeIf { it.startsWith("image/") } ?: "image/png"
        val extension = when (mime.lowercase()) {
            "image/webp" -> "webp"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/gif" -> "gif"
            else -> "png"
        }
        return mime to extension
    }

    fun copyToClipboard(context: Context, image: ByteArray) {
        val (mime, extension) = imageFormat(image)
        val file = File(context.cacheDir, "donation/reward_qr.$extension")
        file.parentFile?.mkdirs()
        file.writeBytes(image)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, "Saltfish Shell WeChat reward QR", uri))
    }

    suspend fun save(context: Context, image: ByteArray): Uri = withContext(Dispatchers.IO) {
        val (mime, extension) = imageFormat(image)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "SaltfishShell_WeChat_Reward.$extension")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Saltfish Shell")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Unable to create an image in the gallery")
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { it.write(image) }
                    ?: error("Unable to write the reward image")
                val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, ready, null, null)
                uri
            } catch (error: Throwable) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        } else {
            val directory = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "Saltfish Shell",
            )
            check(directory.exists() || directory.mkdirs()) { "Unable to create the Pictures folder" }
            val file = File(directory, "SaltfishShell_WeChat_Reward.$extension")
            file.writeBytes(image)
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mime), null)
            Uri.fromFile(file)
        }
    }

    fun isValidImage(bytes: ByteArray): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outWidth > 0 && options.outHeight > 0 && options.outMimeType?.startsWith("image/") == true
    }
}
