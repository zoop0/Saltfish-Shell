package com.sukisu.nova.ui.component

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.data.model.AppUpdateManifestParser
import com.sukisu.nova.data.repository.CiManagerUpdater
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.util.module.LatestVersionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** Fetches the manifest published by the token-less docs admin backend. */
object AppUpdateChecker {
    suspend fun check(betaChannel: Boolean): Result<LatestVersionInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val channel = if (betaChannel) "beta" else "stable"
            // The permanent Saltfish backend is the primary source. Older
            // manifests on GitHub remain a read-only fallback so devices that
            // have not migrated yet can still update to this build.
            var backendRaw: String? = null
            for (attempt in 0 until 2) {
                backendRaw = runCatching {
                    ksuApp.okhttpClient.newCall(TianaBackend.request("/manifest/$channel").build()).execute().use { response ->
                        if (!response.isSuccessful) null else response.body.string()
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() }
                if (backendRaw != null) break
                if (attempt == 0) Thread.sleep(250)
            }
            val raw = backendRaw ?: run {
                val path = if (betaChannel) "docs/app-update-beta.json" else "docs/app-update.json"
                val rawUrl = if (betaChannel) BETA_UPDATE_MANIFEST_URL else STABLE_UPDATE_MANIFEST_URL
                com.sukisu.nova.data.repository.RemoteManifestClient.fetchText(
                    ksuApp.okhttpClient,
                    path,
                    rawUrl,
                )
            }
            AppUpdateManifestParser.parse(raw, BuildConfig.APPLICATION_ID)
                ?.takeIf { it.versionCode > BuildConfig.VERSION_CODE.toLong() }
        }
    }
}

fun LatestVersionInfo.displayName(): String =
    title.ifBlank { "Saltfish Shell $versionName" }

private val VersionRedLight = Color(0xFFE5484D)
private val VersionRedDark = Color(0xFFFF6B6B)
private val VersionGreenLight = Color(0xFF1DA85A)
private val VersionGreenDark = Color(0xFF4ADE80)

/**
 * Frosted-glass update sheet. Stable and beta channels share the same cards.
 * The card starts centered, can be pulled up twice to grow taller and pin to
 * the top, and uses a glass surface with highlight border + frosted grain.
 * A slim progress strip at the bottom sweeps left -> right while checking or
 * downloading, and follows real download progress when the total is known.
 */
@Composable
fun AppUpdateBottomSheet(
    update: LatestVersionInfo,
    forceUpdate: Boolean,
    isBeta: Boolean = false,
    onDismiss: () -> Unit,
    onSkip: () -> Unit,
    onInstalledImmediately: () -> Unit = onDismiss,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val effectiveForce = forceUpdate && !isBeta
    var isDownloading by remember(update.versionCode) { mutableStateOf(false) }
    var downloadedBytes by remember(update.versionCode) { mutableLongStateOf(0L) }
    var totalBytes by remember(update.versionCode) {
        mutableLongStateOf(update.sizeBytes.takeIf { it > 0L } ?: -1L)
    }
    var verifying by remember(update.versionCode) { mutableStateOf(false) }
    var installSubmitted by remember(update.versionCode) { mutableStateOf(false) }
    var error by remember(update.versionCode) { mutableStateOf<String?>(null) }
    var canInstallPackages by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls())
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canInstallPackages = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    val dismissEnabled = !effectiveForce && !isDownloading && !installSubmitted
    val currentVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val newVersion = "${update.versionName} (${update.versionCode})"

    val scrollState = rememberScrollState()

    // Give the dialog window a softer dim so the frosted card stays readable
    // while the app underneath is still visible through the glass.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            runCatching {
                (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0.38f)
            }
        }
    }

    val darkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val currentColor = if (darkTheme) VersionRedDark else VersionRedLight
    val targetColor = if (darkTheme) VersionGreenDark else VersionGreenLight

    fun openInstallPermissionSettings() {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }
    }

    fun startDownload() {
        if (isDownloading) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            openInstallPermissionSettings()
            return
        }
        isDownloading = true
        verifying = false
        installSubmitted = false
        downloadedBytes = 0L
        totalBytes = update.sizeBytes.takeIf { it > 0L } ?: -1L
        error = null
        scope.launch {
            try {
                val installedImmediately = withContext(Dispatchers.IO) {
                    val autoDelete = SettingsRepositoryImpl().autoDeleteUpdateApk
                    CiManagerUpdater(context).updateAndInstall(
                        update = update,
                        keepApk = !autoDelete,
                        onProgress = { done, total ->
                            scope.launch {
                                downloadedBytes = done
                                val effectiveTotal = when {
                                    total > 0L -> total
                                    update.sizeBytes > 0L -> update.sizeBytes
                                    else -> -1L
                                }
                                totalBytes = effectiveTotal
                                if (effectiveTotal > 0L && done >= effectiveTotal) verifying = true
                            }
                        },
                    )
                }
                if (installedImmediately) {
                    onInstalledImmediately()
                } else {
                    verifying = false
                    installSubmitted = true
                }
            } catch (e: Exception) {
                verifying = false
                error = e.message ?: context.getString(R.string.app_update_unknown_error)
            } finally {
                isDownloading = false
            }
        }
    }

    val progressFraction = if (totalBytes > 0L) {
        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    } else null

    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = dismissEnabled,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val availableHeight = (maxHeight - statusTop - navBottom).coerceAtLeast(300.dp)
            val cardHeight = (availableHeight * 0.74f).coerceAtMost(560.dp)
            val cardTop = statusTop + ((availableHeight - cardHeight) / 2f).coerceAtLeast(0.dp)

            // Transparent full-screen layer: taps outside the card dismiss when allowed.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = dismissEnabled,
                        onClick = onDismiss,
                    ),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .offset(y = cardTop)
                    .height(cardHeight),
            ) {
                FrostedGlassPanel(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    shape = RoundedCornerShape(30.dp),
                    accent = MaterialTheme.colorScheme.primary,
                    secondaryAccent = MaterialTheme.colorScheme.tertiary,
                    contentPadding = PaddingValues(0.dp),
                    fillHeight = true,
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Spacer(Modifier.height(10.dp))

                        // Scrollable body; the action row and progress strip stay fixed below.
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(horizontal = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (isBeta) R.string.app_update_sheet_beta_title
                                        else R.string.app_update_sheet_title,
                                    ),
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (effectiveForce) {
                                    GlassPill(
                                        text = stringResource(R.string.app_update_force_badge),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }

                            /* ── 版本对照：当前版本红色 / 更新版本绿色 ── */
                            FrostedGlassPanel(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(22.dp),
                                accent = currentColor,
                                secondaryAccent = targetColor,
                                contentPadding = PaddingValues(16.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.app_update_current_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = currentColor.copy(alpha = 0.86f),
                                        )
                                        Text(
                                            text = currentVersion,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = currentColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 12.dp)
                                            .width(1.dp)
                                            .height(38.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(
                                                        Color.Transparent,
                                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f),
                                                        Color.Transparent,
                                                    ),
                                                ),
                                            ),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (isBeta) R.string.app_update_beta_version_label_short
                                                else R.string.app_update_target_label,
                                            ),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = targetColor.copy(alpha = 0.88f),
                                        )
                                        Text(
                                            text = newVersion,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = targetColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            /* ── 更新公告（磨砂玻璃板块） ─────────────── */
                            FrostedGlassPanel(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(22.dp),
                                accent = targetColor,
                                secondaryAccent = MaterialTheme.colorScheme.primary,
                                contentPadding = PaddingValues(16.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = stringResource(
                                            if (isBeta) R.string.app_update_beta_changelog_label
                                            else R.string.app_update_changelog_label,
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = update.changelog.ifBlank {
                                            stringResource(R.string.app_update_no_changelog)
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = update.displayName(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            /* ── 下载错误（下载中只由底部巡航动画展示） ── */
                            error?.let { message ->
                                FrostedGlassPanel(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(18.dp),
                                    accent = MaterialTheme.colorScheme.error,
                                    secondaryAccent = MaterialTheme.colorScheme.primary,
                                    contentPadding = PaddingValues(14.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.app_update_install_failed, message),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                                !canInstallPackages && !installSubmitted
                            ) {
                                OutlinedButton(
                                    onClick = ::openInstallPermissionSettings,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text(stringResource(R.string.app_update_allow_installs))
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                        }
                        }

                        /* ── 底部操作区：巡航动画在上，按钮行在下；下载中隐藏按钮 ── */
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp)
                                .padding(top = 6.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (isDownloading || installSubmitted) {
                                val cruiseLabel = when {
                                    installSubmitted -> stringResource(R.string.app_update_install_submitted)
                                    verifying -> stringResource(R.string.app_update_verifying)
                                    progressFraction != null -> stringResource(
                                        R.string.app_update_downloading,
                                        (progressFraction * 100f).toInt().coerceIn(0, 100),
                                    )
                                    else -> stringResource(R.string.app_update_downloading_unknown)
                                }
                                DownloadCruiseBar(
                                    modifier = Modifier.fillMaxWidth(),
                                    progress = when {
                                        installSubmitted -> 1f
                                        verifying -> null
                                        else -> progressFraction
                                    },
                                    label = cruiseLabel,
                                    verifying = verifying,
                                )
                            }
                            when {
                                isDownloading -> Unit
                                installSubmitted -> Button(
                                    onClick = onDismiss,
                                    modifier = Modifier.fillMaxWidth().height(50.dp),
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text(stringResource(R.string.app_update_done))
                                }
                                else -> Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (!effectiveForce) {
                                        OutlinedButton(
                                            onClick = onSkip,
                                            modifier = Modifier.weight(1f).height(50.dp),
                                            shape = RoundedCornerShape(16.dp),
                                        ) {
                                            Text(stringResource(R.string.app_update_skip))
                                        }
                                    }
                                    Button(
                                        onClick = ::startDownload,
                                        modifier = Modifier.weight(1f).height(50.dp),
                                        shape = RoundedCornerShape(16.dp),
                                    ) {
                                        Text(
                                            if (error != null) stringResource(R.string.app_update_retry)
                                            else stringResource(R.string.app_update_download),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        color.copy(alpha = 0.55f),
                        Color.White.copy(alpha = 0.28f),
                        color.copy(alpha = 0.42f),
                    ),
                ),
                RoundedCornerShape(50),
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
        )
    }
}

/**
 * Frosted glass surface used by the update sheet. Works on Android 10+:
 * layered translucent gradients + soft radial color blobs (blurred on API 31+),
 * fine frosted grain and a bright linear highlight border.
 */
@Composable
private fun FrostedGlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    accent: Color = MaterialTheme.colorScheme.primary,
    secondaryAccent: Color = MaterialTheme.colorScheme.tertiary,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    fillHeight: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val surface = MaterialTheme.colorScheme.surface
    val topTint = if (dark) Color(0xFF2C313C) else Color.White
    val bottomTint = if (dark) Color(0xFF11141A) else Color.White
    val baseBrush = Brush.linearGradient(
        listOf(
            topTint.copy(alpha = if (dark) 0.72f else 0.66f),
            surface.copy(alpha = if (dark) 0.68f else 0.54f),
            bottomTint.copy(alpha = if (dark) 0.74f else 0.48f),
        ),
    )
    val borderBrush = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = if (dark) 0.46f else 0.90f),
            Color.White.copy(alpha = 0.10f),
            accent.copy(alpha = if (dark) 0.34f else 0.22f),
            Color.White.copy(alpha = if (dark) 0.28f else 0.55f),
        ),
    )
    val grain = remember {
        val rnd = Random(73)
        List(240) {
            Triple(rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat())
        }
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = 22.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.22f),
                spotColor = Color.Black.copy(alpha = 0.30f),
            )
            .clip(shape)
            .background(baseBrush),
    ) {
        // Decorative layers sit behind the content and match the final card size.
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .blur(34.dp),
        ) {
            val firstRadius = size.maxDimension * 0.55f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.34f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.06f),
                    radius = firstRadius,
                ),
                radius = firstRadius,
                center = Offset(size.width * 0.12f, size.height * 0.06f),
            )
            val secondRadius = size.maxDimension * 0.50f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(secondaryAccent.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(size.width * 0.90f, size.height * 0.94f),
                    radius = secondRadius,
                ),
                radius = secondRadius,
                center = Offset(size.width * 0.90f, size.height * 0.94f),
            )
        }
        Canvas(modifier = Modifier.matchParentSize()) {
            grain.forEach { (x, y, a) ->
                drawCircle(
                    color = Color.White.copy(alpha = 0.025f + a * 0.050f),
                    radius = 0.7f + a * 0.7f,
                    center = Offset(x * size.width, y * size.height),
                )
            }
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .border(1.dp, borderBrush, shape),
        )
        Column(
            modifier = (if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * 下载巡航动画：仅在点击下载后显示在操作按钮上方。
 */
@Composable
private fun DownloadCruiseBar(
    modifier: Modifier = Modifier,
    progress: Float?,
    label: String,
    verifying: Boolean = false,
) {
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val transition = rememberInfiniteTransition(label = "download-cruise")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cruise-head",
    )
    val shimmer by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "cruise-shimmer",
    )
    val fraction = progress?.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(
                        accent.copy(alpha = if (dark) 0.16f else 0.10f),
                        MaterialTheme.colorScheme.surface.copy(alpha = if (dark) 0.50f else 0.60f),
                        accent.copy(alpha = if (dark) 0.14f else 0.08f),
                    ),
                ),
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        accent.copy(alpha = 0.50f),
                        Color.White.copy(alpha = if (dark) 0.28f else 0.75f),
                        accent.copy(alpha = 0.28f),
                    ),
                ),
                RoundedCornerShape(18.dp),
            ),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val radius = CornerRadius(18.dp.toPx(), 18.dp.toPx())
            val h = size.height
            val w = size.width
            drawRoundRect(color = track, cornerRadius = radius)
            if (fraction != null) {
                val fillW = (w * fraction).coerceAtLeast(0f)
                if (fillW > 0f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.34f),
                                accent.copy(alpha = 0.62f),
                            ),
                            startX = 0f,
                            endX = fillW.coerceAtLeast(1f),
                        ),
                        size = Size(fillW, h),
                        cornerRadius = radius,
                    )
                    val headX = fillW.coerceIn(10.dp.toPx(), w - 10.dp.toPx())
                    if (!verifying && fraction < 1f) {
                        val glowRadius = 26.dp.toPx()
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(accent.copy(alpha = 0.55f), Color.Transparent),
                                center = Offset(headX, h / 2f),
                                radius = glowRadius,
                            ),
                            radius = glowRadius,
                            center = Offset(headX, h / 2f),
                        )
                        val cruiseW = 34.dp.toPx()
                        val cruiseH = 8.dp.toPx()
                        val shift = (sweep - 0.5f) * 18.dp.toPx()
                        val left = (headX - cruiseW / 2f + shift).coerceIn(
                            4.dp.toPx(),
                            (w - cruiseW - 4.dp.toPx()).coerceAtLeast(4.dp.toPx()),
                        )
                        drawRoundRect(
                            color = Color.White.copy(alpha = if (dark) 0.82f else 0.94f),
                            topLeft = Offset(left, h / 2f - cruiseH / 2f),
                            size = Size(cruiseW, cruiseH),
                            cornerRadius = CornerRadius(cruiseH, cruiseH),
                        )
                    }
                }
                if (fillW > 32.dp.toPx() && fraction < 1f) {
                    val streakW = 40.dp.toPx()
                    val travel = fillW + streakW * 2f
                    val streakLeft = (travel * shimmer - streakW).coerceIn(0f, (fillW - streakW).coerceAtLeast(0f))
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.34f), Color.Transparent),
                            startX = streakLeft,
                            endX = streakLeft + streakW,
                        ),
                        topLeft = Offset(streakLeft, 0f),
                        size = Size(streakW, h),
                        cornerRadius = radius,
                    )
                }
            } else {
                val capsuleW = (w * 0.30f).coerceAtLeast(64.dp.toPx())
                val left = (-capsuleW + (w + capsuleW) * shimmer).coerceIn(-capsuleW, w)
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            accent.copy(alpha = 0.55f),
                            Color.White.copy(alpha = 0.55f),
                            accent.copy(alpha = 0.45f),
                            Color.Transparent,
                        ),
                        startX = left,
                        endX = left + capsuleW,
                    ),
                    topLeft = Offset(left, 4.dp.toPx()),
                    size = Size(capsuleW, h - 8.dp.toPx()),
                    cornerRadius = CornerRadius(h / 2f, h / 2f),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

/**
 * Slim glass progress strip. During a check/indeterminate download it sweeps
 * from left to right; with a known total it fills left to right exactly.
 */
@Composable
fun UpdateSweepBar(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    indeterminate: Boolean = false,
    active: Boolean = true,
) {
    // 42634 的标准 M3 下载动画：无任务 / 校验中 / 未知总大小时从左到右滑动，
    // 有真实任务时按实际下载比例从左到右填充。
    val fraction = if (!indeterminate && active) progress?.coerceIn(0f, 1f) else null
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val accent = MaterialTheme.colorScheme.primary
    if (fraction != null) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = modifier,
            color = accent,
            trackColor = trackColor,
        )
    } else {
        LinearProgressIndicator(
            modifier = modifier,
            color = accent,
            trackColor = trackColor,
        )
    }
}
