package com.sukisu.nova.ui.screen.whaleai

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.data.repository.AccountRepository
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class WhaleRole { USER, ASSISTANT, SYSTEM }

private enum class WhaleMode(val apiValue: String) {
    CHAT("chat"),
    SHELL("shell"),
    ROOT("root"),
}

private data class WhaleMessage(
    val role: WhaleRole,
    val content: String,
    val title: String? = null,
    val extra: String? = null,
    val images: List<androidx.compose.ui.graphics.ImageBitmap> = emptyList(),
    val files: List<String> = emptyList(),
)

private data class WhaleAttachment(
    val name: String,
    val text: String,
    val preview: androidx.compose.ui.graphics.ImageBitmap? = null,
    val imageDataUrl: String? = null,
)

private object WhaleChatStore {
    private const val PREFS = "whale_ai_account_chats"
    private const val MAX_MESSAGES = 120

    fun keyFor(sessions: Map<String, com.sukisu.nova.data.model.AccountSession>): String {
        val session = sessions.values.firstOrNull { it.token.isNotBlank() } ?: return "guest"
        val base = session.baseUrl.trim().trimEnd('/').ifBlank { "default" }
        val uid = session.user.id.takeIf { it.isNotBlank() }
            ?: session.user.username.takeIf { it.isNotBlank() }
            ?: session.user.email?.takeIf { it.isNotBlank() }
            ?: "anonymous"
        return base + "|" + uid
    }

    private fun storageKey(accountKey: String): String = "chat_" + Integer.toHexString(accountKey.hashCode())

    fun load(context: Context, accountKey: String): List<WhaleMessage> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(storageKey(accountKey), null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val role = runCatching { WhaleRole.valueOf(o.optString("role")) }.getOrDefault(WhaleRole.ASSISTANT)
                val content = o.optString("content")
                val filesArr = o.optJSONArray("files")
                val files = if (filesArr != null) (0 until filesArr.length()).map { filesArr.optString(it) } else emptyList()
                WhaleMessage(
                    role = role,
                    content = content,
                    title = o.optString("title").takeIf { it.isNotBlank() },
                    extra = o.optString("extra").takeIf { it.isNotBlank() },
                    files = files,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, accountKey: String, messages: List<WhaleMessage>) {
        runCatching {
            val arr = JSONArray()
            messages.filter { it.images.isEmpty() }.takeLast(MAX_MESSAGES).forEach { m ->
                val o = JSONObject()
                o.put("role", m.role.name)
                o.put("content", m.content)
                m.title?.let { o.put("title", it) }
                m.extra?.let { o.put("extra", it) }
                if (m.files.isNotEmpty()) o.put("files", JSONArray(m.files))
                arr.put(o)
            }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(storageKey(accountKey), arr.toString()).apply()
        }
    }

    fun clear(context: Context, accountKey: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(storageKey(accountKey)).apply()
    }
}

private val WhaleGlassBorder = Color.White.copy(alpha = 0.40f)

@Composable
private fun whaleGlass(alpha: Float = 0.22f): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    // 保持足够透明度，让主题背景图片透出到页面与输入区。
    val translucent = (alpha * 0.55f).coerceIn(0.06f, 0.20f)
    return if (dark) Color.Black.copy(alpha = translucent + 0.04f) else Color.White.copy(alpha = translucent)
}

private fun Context.displayName(uri: Uri): String {
    runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0) ?: "file"
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
}

private fun Context.readAttachment(uri: Uri): WhaleAttachment? {
    val name = displayName(uri)
    val mime = contentResolver.getType(uri).orEmpty()
    val ext = name.substringAfterLast('.', "").lowercase()
    val textLike = mime.startsWith("text/") || ext in setOf(
        "txt", "md", "kt", "java", "py", "js", "ts", "json", "xml", "html", "htm", "php", "css", "sh", "c", "cpp", "h", "gradle", "yml", "yaml", "ini", "conf", "log",
    )
    if (ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif") || mime.startsWith("image/")) {
        return readPhotoAttachment(uri)
    }
    if (!textLike) return WhaleAttachment(name, "[Non-text attachment: $name, type ${mime.ifBlank { "unknown" }}. Only the file name is provided to the model.]")
    val text = runCatching {
        contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
    }.getOrNull().orEmpty().take(30_000)
    return WhaleAttachment(name, text)
}

/** System photo picker / camera result: decode a small preview and keep a description for the model. */
private fun Context.readPhotoAttachment(uri: Uri): WhaleAttachment? {
    val name = displayName(uri)
    val mime = contentResolver.getType(uri).orEmpty().ifBlank { "image/*" }
    val bitmap = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 720) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()
    val preview = bitmap?.asImageBitmap()
    val text = "[Photo attachment: $name, type $mime.]"
    return WhaleAttachment(name = name, text = text, preview = preview, imageDataUrl = bitmap?.toJpegDataUrl())
}

/** 把图片压成适合随对话发给后台多模态模型的 JPEG data URL（约几十 KB）。 */
private fun Bitmap.toJpegDataUrl(quality: Int = 78): String? = runCatching {
    val out = ByteArrayOutputStream()
    compress(Bitmap.CompressFormat.JPEG, quality, out)
    "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}.getOrNull()

private fun savePastedFile(context: Context, text: String): File {
    val ext = when {
        text.contains("<?php", ignoreCase = true) -> "php"
        text.contains("<html", ignoreCase = true) || text.contains("<!DOCTYPE html", ignoreCase = true) -> "html"
        else -> "md"
    }
    val dir = File(context.filesDir, "whale_ai").apply { mkdirs() }
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    val file = File(dir, "paste-$stamp.$ext")
    file.writeText(text)
    return file
}

private fun readPastedText(file: File): String =
    runCatching { file.readText().take(30_000) }.getOrDefault("")

private fun extractCommand(text: String): Pair<String, String>? {
    val regex = Regex("```(shell|sh|bash|root)\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
    val match = regex.find(text) ?: return null
    val mode = match.groupValues[1].lowercase()
    val command = match.groupValues[2].trim()
    if (command.isEmpty()) return null
    return (if (mode == "root") "root" else "shell") to command
}

private fun stripCommandBlocks(text: String): String =
    text.replace(Regex("```(shell|sh|bash|root)\\s*\\n[\\s\\S]*?```", RegexOption.IGNORE_CASE), "").trim()

private fun callBackend(messages: JSONArray, mode: String): Pair<String, String?> {
    val payload = JSONObject()
        .put("messages", messages)
        .put("mode", mode)
    val request = TianaBackend.request("/ai/chat")
        .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    ksuApp.okhttpClient.newCall(request).execute().use { response ->
        val text = response.body.string()
        val root = runCatching { JSONObject(text) }.getOrNull()
        if (!response.isSuccessful) {
            val detail = root?.optString("error")?.takeIf { it.isNotBlank() }
                ?: root?.optString("message")?.takeIf { it.isNotBlank() }
            error("HTTP ${response.code}${if (detail.isNullOrBlank()) "" else "：${detail.take(200)}"}")
        }
        val content = root?.optString("content")?.trim().orEmpty()
        if (content.isEmpty()) {
            error(root?.optString("error")?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}: empty response")
        }
        val provider = root?.optString("provider")?.takeIf { it.isNotBlank() }
        return content to provider
    }
}

private fun photoPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasPhotoPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 33) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
    }
    if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return true
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

private fun queryRecentImages(context: Context, limit: Int): List<Uri> {
    val result = ArrayList<Uri>()
    runCatching {
        val projection = arrayOf(MediaStore.Images.Media._ID)
        contentResolverQuery(
            context,
            projection,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && result.size < limit) {
                val id = cursor.getLong(0)
                result.add(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id))
            }
        }
    }
    return result
}

private fun contentResolverQuery(context: Context, projection: Array<String>, sortOrder: String) =
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        projection,
        null,
        null,
        sortOrder,
    )

/** Hold-to-talk speech recognizer. Callbacks run on the main thread. */
private class WhaleVoiceRecognizer(
    context: Context,
    private val onPartial: (String) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (Int) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val recognizer: SpeechRecognizer? = runCatching {
        if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        } else null
    }.getOrNull()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) onPartial(text)
        }
        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            onListeningChanged(false)
            if (text.isNotBlank()) onResult(text) else onError(SpeechRecognizer.ERROR_NO_MATCH)
        }
        override fun onError(error: Int) {
            onListeningChanged(false)
            onError(error)
        }
    }

    init {
        runCatching { recognizer?.setRecognitionListener(listener) }
    }

    fun isAvailable(): Boolean = recognizer != null

    fun start() {
        val r = recognizer ?: return
        runCatching {
            val intent = android.content.Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            r.startListening(intent)
            onListeningChanged(true)
        }.onFailure { onError(SpeechRecognizer.ERROR_CLIENT) }
    }

    fun stop() {
        runCatching { recognizer?.stopListening() }
    }

    fun destroy() {
        runCatching { recognizer?.destroy() }
    }
}

/**
 * 鲸鱼 AI：顶部显示登录用户名与模式下拉；底部为拍照 / 输入框 / 加号 / 发送，
 * 长按输入框语音转文字；加号面板提供相机、相册、文件与最近图片；整页透明玻璃，
 * 直接透出主题背景。模型和 API 全部在后台自动故障切换，界面不暴露通道和密钥。
 */
@Composable
fun WhaleAiScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val messages = remember { mutableStateListOf<WhaleMessage>() }
    val attachments = remember { mutableStateListOf<WhaleAttachment>() }
    val recentPhotos = remember { mutableStateListOf<Uri>() }
    var input by remember { mutableStateOf("") }
    var selectedMode by remember { mutableStateOf<WhaleMode?>(null) }
    var modeMenuExpanded by remember { mutableStateOf(false) }
    var showPlusSheet by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var executingKey by remember { mutableStateOf<String?>(null) }
    var inputFocused by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var voiceBase by remember { mutableStateOf("") }
    var voiceStartRequest by remember { mutableIntStateOf(0) }
    var pendingVoicePermission by remember { mutableStateOf(false) }
    var photoPermissionGranted by remember { mutableStateOf(hasPhotoPermission(context)) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    val focusRequester = remember { FocusRequester() }

    val accountRepository = remember(context) { AccountRepository(context) }
    val sessions by accountRepository.sessions.collectAsState()
    val username = remember(sessions) {
        val session = sessions.values.firstOrNull { it.token.isNotBlank() && (it.user.username.isNotBlank() || it.user.displayName.isNotBlank()) }
        session?.user?.username?.takeIf { it.isNotBlank() } ?: session?.user?.displayName.orEmpty()
    }
    val accountChatKey = remember(sessions) { WhaleChatStore.keyFor(sessions) }
    // 进入对应账号就加载对应账号的聊天记录，切换/退出账号自动切换会话。
    LaunchedEffect(accountChatKey) {
        messages.clear()
        messages.addAll(withContext(Dispatchers.IO) { WhaleChatStore.load(context, accountChatKey) })
        if (messages.isNotEmpty()) {
            runCatching { listState.scrollToItem(messages.lastIndex) }
        }
    }

    val execShellTitle = stringResource(R.string.whale_exec_shell_title)
    val execRootTitle = stringResource(R.string.whale_exec_root_title)
    val execFailedTitle = stringResource(R.string.whale_exec_failed_title)
    val noAnswerTitle = stringResource(R.string.whale_no_answer_title)
    val noAnswerBody = stringResource(R.string.whale_no_answer_body)
    val voiceFailed = stringResource(R.string.whale_voice_failed)

    val modeSwitchLabel = stringResource(R.string.whale_mode_switch)
    val modeLabels = mapOf(
        WhaleMode.CHAT to stringResource(R.string.whale_mode_chat),
        WhaleMode.SHELL to stringResource(R.string.whale_mode_shell),
        WhaleMode.ROOT to stringResource(R.string.whale_mode_root),
    )

    fun addPhotoUri(uri: Uri) {
        scope.launch {
            val attachment = withContext(Dispatchers.IO) { context.readPhotoAttachment(uri) }
            if (attachment != null) {
                if (attachments.size >= 9) attachments.removeAt(0)
                attachments.add(attachment)
                Toast.makeText(context, context.getString(R.string.whale_added_attachment, attachment.name), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, R.string.whale_read_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun addFileUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { uris.mapNotNull { context.readAttachment(it) } }
            loaded.forEach { attachment ->
                if (attachments.size >= 9) attachments.removeAt(0)
                attachments.add(attachment)
            }
            if (loaded.isNotEmpty()) {
                Toast.makeText(context, context.getString(R.string.whale_added_attachment, loaded.last().name), Toast.LENGTH_SHORT).show()
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(9),
    ) { uris -> addFileUris(uris) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> addFileUris(uris) }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) addPhotoUri(uri)
    }

    val photoPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        photoPermissionGranted = granted || hasPhotoPermission(context)
    }

    LaunchedEffect(showPlusSheet, photoPermissionGranted) {
        if (!showPlusSheet) return@LaunchedEffect
        if (!photoPermissionGranted) {
            recentPhotos.clear()
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) { queryRecentImages(context, 24) }
        recentPhotos.clear()
        recentPhotos.addAll(loaded)
    }

    val voiceRecognizer = remember {
        WhaleVoiceRecognizer(
            context = context,
            onPartial = { partial -> input = (voiceBase + partial).trim() },
            onResult = { result ->
                input = (voiceBase + result).trim()
                listening = false
            },
            onError = { error ->
                listening = false
                if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    Toast.makeText(context, voiceFailed, Toast.LENGTH_SHORT).show()
                }
            },
            onListeningChanged = { listening = it },
        )
    }
    DisposableEffect(Unit) {
        onDispose { voiceRecognizer.destroy() }
    }

    fun beginVoiceListening() {
        if (!voiceRecognizer.isAvailable()) {
            Toast.makeText(context, voiceFailed, Toast.LENGTH_SHORT).show()
            return
        }
        voiceBase = input
        voiceRecognizer.start()
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && pendingVoicePermission) {
            pendingVoicePermission = false
            voiceStartRequest += 1
        } else {
            pendingVoicePermission = false
            Toast.makeText(context, R.string.whale_voice_permission, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(voiceStartRequest) {
        if (voiceStartRequest > 0) beginVoiceListening()
    }

    fun ensureModeSelected(): Boolean {
        if (selectedMode == null) {
            modeMenuExpanded = true
            Toast.makeText(context, R.string.whale_select_mode_hint, Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    fun startVoicePress() {
        if (!ensureModeSelected()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            beginVoiceListening()
        } else {
            pendingVoicePermission = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun stopVoicePress() {
        if (listening) voiceRecognizer.stop()
    }

    fun launchCamera() {
        if (!ensureModeSelected()) return
        runCatching {
            val dir = File(context.cacheDir, "whale_capture").apply { mkdirs() }
            val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        }.onFailure {
            Toast.makeText(context, R.string.whale_camera_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun launchGallery() {
        if (!ensureModeSelected()) return
        runCatching {
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure {
            Toast.makeText(context, R.string.whale_read_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun launchFilePicker() {
        if (!ensureModeSelected()) return
        runCatching { filePicker.launch(arrayOf("*/*")) }.onFailure {
            Toast.makeText(context, R.string.whale_read_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun openPlusSheet() {
        if (!ensureModeSelected()) return
        showPlusSheet = true
        if (!hasPhotoPermission(context)) {
            runCatching { photoPermissionLauncher.launch(photoPermission()) }
        }
    }

    fun handleInputChange(newValue: String) {
        if (newValue.length > 1800 && (newValue.contains('\n') || newValue.contains("```"))) {
            val file = savePastedFile(context, newValue)
            attachments.add(WhaleAttachment(file.name, readPastedText(file)))
            input = ""
            Toast.makeText(context, context.getString(R.string.whale_long_saved, file.name), Toast.LENGTH_LONG).show()
        } else {
            input = newValue
        }
    }

    fun appendMessage(message: WhaleMessage) {
        messages.add(message)
        WhaleChatStore.save(context, accountChatKey, messages)
        scope.launch { listState.animateScrollToItem((messages.size - 1).coerceAtLeast(0)) }
    }

    fun runCommand(command: String, useRoot: Boolean, key: String) {
        if (executingKey != null) return
        executingKey = key
        scope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    if (useRoot) {
                        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
                        val text = process.inputStream.bufferedReader().readText()
                        val code = process.waitFor()
                        "root exit=$code\n$text"
                    } else {
                        if (!AdbSessionManager.isConnected()) {
                            error("Shell 未激活：请先在主页完成无线调试启动与激活")
                        }
                        val result = AdbSessionManager.executeStreamingWithExit(command) { _, _ -> }
                        "shell exit=${result.exitCode ?: "?"}\n${result.stdout}${result.stderr}"
                    }
                }
                appendMessage(
                    WhaleMessage(
                        role = WhaleRole.SYSTEM,
                        title = if (useRoot) execRootTitle else execShellTitle,
                        content = output.take(6000),
                    ),
                )
            } catch (error: Throwable) {
                appendMessage(
                    WhaleMessage(
                        role = WhaleRole.SYSTEM,
                        title = execFailedTitle,
                        content = error.message ?: "Unknown error",
                    ),
                )
            } finally {
                executingKey = null
            }
        }
    }

    fun send() {
        if (sending) return
        val mode = selectedMode
        if (mode == null) {
            ensureModeSelected()
            return
        }
        val text = input.trim()
        if (text.isEmpty() && attachments.isEmpty()) return
        val attached = attachments.toList()
        attachments.clear()
        input = ""
        val display = text.ifBlank { if (attached.any { it.preview != null }) "请查看图片并给出建议。" else attached.joinToString("、") { it.name } }
        appendMessage(
            WhaleMessage(
                role = WhaleRole.USER,
                content = display,
                images = attached.mapNotNull { it.preview },
                files = attached.filter { it.preview == null }.map { it.name },
            ),
        )
        sending = true
        scope.launch {
            try {
                val systemPrompt = buildString {
                    append("你是「鲸鱼AI」，由楠风科技公司研发，模型原型为「楠风AI」。")
                    append("你现在完整运行在 Saltfish Shell（安卓 ADB Shell 权限管理工具）内，能够使用该应用的全部能力：")
                    append("日常问答与文案、代码编写/分析/修复、长文本与文件阅读、图片识别与视觉分析、拍照/相册/文件附件理解，")
                    append("以及 Shell 模式执行本机 ADB Shell（UID 2000）命令、Root 模式执行 su 命令。")
                    when (mode) {
                        WhaleMode.CHAT -> append("当前模式：普通对话模式（不执行设备命令，不要输出 shell/root 可执行代码块；图片和文件仍可正常分析）。")
                        WhaleMode.SHELL -> append("当前模式：Shell 模式（可在代码块中输出 shell 命令，供用户在对话里点击执行）。")
                        WhaleMode.ROOT -> append("当前模式：Root 模式（可在代码块中输出 root 命令，供用户点击执行；无 Root 权限时如实说明）。")
                    }
                    append("回答要直接、准确、可执行，并使用用户提问的语言回答。需要在本机执行命令时，把命令放在对应代码块中，一次只给最必要的一条命令。")
                }
                val apiMessages = ArrayList<JSONObject>()
                apiMessages.add(JSONObject().put("role", "system").put("content", systemPrompt))
                // 当前用户消息稍后单独组装（包含多模态图片），这里只带历史消息，避免重复发送。
                messages.dropLast(1).filter { it.role != WhaleRole.SYSTEM || it.title == null }.takeLast(23).forEach { msg ->
                    apiMessages.add(
                        JSONObject()
                            .put("role", if (msg.role == WhaleRole.ASSISTANT) "assistant" else "user")
                            .put("content", msg.content),
                    )
                }
                val finalUser = buildString {
                    append(text.ifBlank { "请查看附件内容并给出建议。" })
                    attached.forEach { att ->
                        append("\n\n[Attachment: ${att.name}]\n")
                        append(att.text.take(20_000))
                    }
                }
                val imageAttachments = attached.filter { it.imageDataUrl != null }
                if (imageAttachments.isEmpty()) {
                    apiMessages.add(JSONObject().put("role", "user").put("content", finalUser))
                } else {
                    val content = JSONArray()
                    content.put(JSONObject().put("type", "text").put("text", finalUser))
                    imageAttachments.forEach { att ->
                        content.put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", att.imageDataUrl)),
                        )
                    }
                    apiMessages.add(JSONObject().put("role", "user").put("content", content))
                }

                // 只走后台免费聚合通道：失败最多重试 2 次（间隔 800ms/1500ms），不出现充值/订阅提示。
                var result: Result<Pair<String, String?>> = Result.failure(IllegalStateException("unknown"))
                var lastError: Throwable? = null
                for (attempt in 0 until 3) {
                    val attemptResult = runCatching {
                        withContext(Dispatchers.IO) { callBackend(JSONArray(apiMessages), mode.apiValue) }
                    }
                    result = attemptResult
                    if (attemptResult.isSuccess) break
                    lastError = attemptResult.exceptionOrNull()
                    if (attempt < 2) delay(if (attempt == 0) 800L else 1500L)
                }
                if (result.isSuccess) {
                    val (answer, provider) = result.getOrThrow()
                    appendMessage(
                        WhaleMessage(
                            role = WhaleRole.ASSISTANT,
                            content = stripCommandBlocks(answer).ifBlank { answer },
                            extra = answer,
                        ),
                    )
                } else {
                    appendMessage(
                        WhaleMessage(
                            role = WhaleRole.SYSTEM,
                            title = noAnswerTitle,
                            content = "免费通道暂不可用，请稍后重试。" + (lastError?.message ?: "unknown").take(300),
                        ),
                    )
                }
            } finally {
                sending = false
            }
        }
    }

    // Transparent root: the global theme background in MainActivity stays visible through all glass panels.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header: title + signed-in username on the left, mode dropdown on the right.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.whale_ai_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = username.ifBlank { stringResource(R.string.whale_not_logged_in) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (messages.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            if (sending) return@IconButton
                            messages.clear()
                            WhaleChatStore.clear(context, accountChatKey)
                        },
                        modifier = Modifier.size(42.dp),
                    ) {
                        Icon(
                            Icons.Rounded.DeleteSweep,
                            contentDescription = "清空当前账号对话",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                        )
                    }
                }
                Box {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = whaleGlass(0.24f),
                        border = BorderStroke(1.dp, WhaleGlassBorder),
                    ) {
                        Row(
                            modifier = Modifier
                                .clickable {
                                    if (sending) return@clickable
                                    modeMenuExpanded = true
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = selectedMode?.let { modeLabels[it] } ?: modeSwitchLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = modeMenuExpanded,
                        onDismissRequest = { modeMenuExpanded = false },
                    ) {
                        WhaleMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(modeLabels[mode].orEmpty()) },
                                onClick = {
                                    selectedMode = mode
                                    modeMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }

            if (messages.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.whale_greeting),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.74f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 28.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(whaleGlass(0.16f))
                            .border(1.dp, WhaleGlassBorder.copy(alpha = 0.25f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(messages.size) { index ->
                        val msg = messages[index]
                        MinimalMessage(
                            msg = msg,
                            allowExecution = selectedMode != null && selectedMode != WhaleMode.CHAT,
                            executingKey = executingKey,
                            onExecute = { command, useRoot, key -> runCommand(command, useRoot || selectedMode == WhaleMode.ROOT, key) },
                        )
                    }
                }
            }

            if (listening) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(whaleGlass(0.30f))
                        .border(1.dp, WhaleGlassBorder, RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.whale_voice_listening),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            ComposerBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 10.dp),
                input = input,
                onInputChange = { newValue -> handleInputChange(newValue) },
                attachments = attachments,
                onRemoveAttachment = { index -> if (index in attachments.indices) attachments.removeAt(index) },
                modeSelected = selectedMode != null,
                inputFocused = inputFocused,
                onFocusChanged = { inputFocused = it },
                focusRequester = focusRequester,
                onRequestMode = { modeMenuExpanded = true },
                onRequestFocus = {
                    focusRequester.requestFocus()
                    keyboardController?.show()
                },
                onVoiceStart = { startVoicePress() },
                onVoiceStop = { stopVoicePress() },
                onCamera = { launchCamera() },
                onPlus = { openPlusSheet() },
                sending = sending,
                canSend = !sending && (input.isNotBlank() || attachments.isNotEmpty()),
                onSend = { send() },
            )
        }

        if (showPlusSheet) {
            ModalBottomSheet(
                onDismissRequest = { showPlusSheet = false },
                containerColor = Color.Transparent,
                scrimColor = Color.Black.copy(alpha = 0.28f),
                tonalElevation = 0.dp,
                dragHandle = null,
            ) {
                PlusSheetContent(
                    recentPhotos = recentPhotos,
                    photoPermissionGranted = photoPermissionGranted,
                    onCamera = {
                        showPlusSheet = false
                        launchCamera()
                    },
                    onGallery = {
                        showPlusSheet = false
                        launchGallery()
                    },
                    onFile = {
                        showPlusSheet = false
                        launchFilePicker()
                    },
                    onPickRecent = { uri ->
                        showPlusSheet = false
                        addPhotoUri(uri)
                    },
                )
            }
        }
    }
}

@Composable
private fun PlusSheetContent(
    recentPhotos: List<Uri>,
    photoPermissionGranted: Boolean,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onFile: () -> Unit,
    onPickRecent: (Uri) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = whaleGlass(0.34f),
        border = BorderStroke(1.dp, WhaleGlassBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlusActionTile(
                    icon = Icons.Rounded.CameraAlt,
                    label = stringResource(R.string.whale_camera),
                    onClick = onCamera,
                    modifier = Modifier.weight(1f),
                )
                PlusActionTile(
                    icon = Icons.Rounded.PhotoLibrary,
                    label = stringResource(R.string.whale_gallery),
                    onClick = onGallery,
                    modifier = Modifier.weight(1f),
                )
                PlusActionTile(
                    icon = Icons.Rounded.Folder,
                    label = stringResource(R.string.whale_file),
                    onClick = onFile,
                    modifier = Modifier.weight(1f),
                )
            }
            if (recentPhotos.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.whale_recent_photos),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(recentPhotos) { uri ->
                        AsyncImage(
                            model = uri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(78.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onPickRecent(uri) },
                        )
                    }
                }
            } else if (!photoPermissionGranted) {
                Text(
                    text = stringResource(R.string.whale_photo_permission_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                )
            }
        }
    }
}

@Composable
private fun PlusActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(whaleGlass(0.20f))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(whaleGlass(0.26f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ComposerBox(
    modifier: Modifier = Modifier,
    input: String,
    onInputChange: (String) -> Unit,
    attachments: List<WhaleAttachment>,
    onRemoveAttachment: (Int) -> Unit,
    modeSelected: Boolean,
    inputFocused: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    focusRequester: FocusRequester,
    onRequestMode: () -> Unit,
    onRequestFocus: () -> Unit,
    onVoiceStart: () -> Unit,
    onVoiceStop: () -> Unit,
    onCamera: () -> Unit,
    onPlus: () -> Unit,
    sending: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = whaleGlass(0.24f),
        border = BorderStroke(1.dp, WhaleGlassBorder),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(
                    onClick = onCamera,
                    enabled = modeSelected,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.Rounded.CameraAlt,
                        contentDescription = stringResource(R.string.whale_camera),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (modeSelected) 0.86f else 0.40f),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp, max = 140.dp)
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (input.isEmpty()) {
                        Text(
                            text = if (modeSelected) stringResource(R.string.whale_input_hint) else stringResource(R.string.whale_select_mode_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = onInputChange,
                        enabled = modeSelected,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onFocusChanged { onFocusChanged(it.isFocused) },
                        textStyle = TextStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                        ),
                        maxLines = 6,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onSend = { if (modeSelected) onSend() },
                        ),
                    )
                    if (!modeSelected) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        waitForUpOrCancellation()
                                        onRequestMode()
                                    }
                                },
                        )
                    } else if (!inputFocused) {
                        // Tap once to type; press and hold for hold-to-talk (like Doubao).
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        var lifted = false
                                        val timedOut = withTimeoutOrNull(360L) {
                                            waitForUpOrCancellation()
                                            lifted = true
                                            true
                                        } == null
                                        if (!timedOut && lifted) {
                                            onRequestFocus()
                                        } else {
                                            onVoiceStart()
                                            waitForUpOrCancellation()
                                            onVoiceStop()
                                        }
                                    }
                                },
                        )
                    }
                }
                IconButton(
                    onClick = onPlus,
                    enabled = modeSelected,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.Rounded.Add,
                        contentDescription = stringResource(R.string.whale_attach),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (modeSelected) 0.86f else 0.40f),
                    )
                }
                Box(
                    modifier = Modifier
                        .padding(end = 2.dp, bottom = 1.dp)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                        )
                        .clickable(enabled = canSend, onClick = onSend),
                    contentAlignment = Alignment.Center,
                ) {
                    if (sending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(19.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Send,
                            contentDescription = stringResource(R.string.whale_send),
                            tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (attachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 4.dp, end = 4.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    attachments.forEachIndexed { index, att ->
                        Box(modifier = Modifier.size(58.dp)) {
                            if (att.preview != null) {
                                Image(
                                    bitmap = att.preview,
                                    contentDescription = att.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(58.dp)
                                        .clip(RoundedCornerShape(14.dp)),
                                )
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = whaleGlass(0.30f),
                                    border = BorderStroke(1.dp, WhaleGlassBorder.copy(alpha = 0.25f)),
                                    modifier = Modifier.size(58.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(4.dp)) {
                                        Text(
                                            text = att.name,
                                            fontSize = 9.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.50f))
                                    .clickable { onRemoveAttachment(index) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.whale_remove_attachment),
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MinimalMessage(
    msg: WhaleMessage,
    allowExecution: Boolean,
    executingKey: String?,
    onExecute: (String, Boolean, String) -> Unit,
) {
    val isUser = msg.role == WhaleRole.USER
    val glass = whaleGlass(0.18f)
    if (isUser) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.86f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(whaleGlass(0.26f))
                    .border(1.dp, WhaleGlassBorder.copy(alpha = 0.30f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 图片显示在对话气泡内、文本上方，和发消息时的附件缩略图对应。
                msg.images.forEach { bitmap ->
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .widthIn(max = 220.dp)
                            .heightIn(max = 220.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    )
                }
                if (msg.files.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        msg.files.forEach { fileName ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = whaleGlass(0.30f),
                                border = BorderStroke(1.dp, WhaleGlassBorder.copy(alpha = 0.25f)),
                            ) {
                                Text(
                                    text = fileName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (msg.content.isNotBlank()) {
                    Text(
                        text = msg.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(glass)
            .border(1.dp, WhaleGlassBorder.copy(alpha = 0.26f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (msg.role == WhaleRole.SYSTEM) {
            msg.title?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                msg.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            return@Column
        }
        if (msg.content.isNotBlank()) {
            Text(
                text = msg.content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        val command = extractCommand(msg.extra ?: msg.content)
        if (command != null && allowExecution) {
            val (mode, cmd) = command
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = whaleGlass(0.24f),
                border = BorderStroke(1.dp, WhaleGlassBorder.copy(alpha = 0.22f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Text(
                        text = cmd,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val key = "${msg.hashCode()}-$cmd"
                    TextButton(
                        onClick = { onExecute(cmd, mode == "root", key) },
                        enabled = executingKey == null,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    ) {
                        if (executingKey == key) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            when {
                                executingKey == key -> stringResource(R.string.whale_running)
                                mode == "root" -> stringResource(R.string.whale_exec_root)
                                else -> stringResource(R.string.whale_exec_shell)
                            },
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}
