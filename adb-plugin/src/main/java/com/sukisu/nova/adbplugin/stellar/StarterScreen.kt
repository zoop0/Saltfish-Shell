package com.sukisu.nova.adbplugin.stellar

import com.sukisu.nova.adbplugin.R
import com.sukisu.nova.adbplugin.AdbPairingService
import kotlinx.coroutines.flow.StateFlow

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private class NotRootedException : Exception("没有 Root 权限")

enum class StepStatus { PENDING, RUNNING, COMPLETED, ERROR, WARNING }

data class StepData(
    val title: String,
    val icon: ImageVector,
    val status: StepStatus = StepStatus.PENDING,
    val description: String = "",
    val needsUserAction: Boolean = false,
    val isOptional: Boolean = false
)

@RequiresApi(Build.VERSION_CODES.O)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StarterScreen(
    isRoot: Boolean,
    host: String?,
    port: Int,
    hasSecureSettings: Boolean = false,
    onClose: () -> Unit,
    onActivated: (StarterActivation) -> Unit = {}
) {
    val context = LocalContext.current
    val viewModel: StarterViewModel = viewModel(
        key = "starter_${isRoot}_${host}_${port}_$hasSecureSettings",
        factory = StarterViewModelFactory(context, isRoot, host, port, hasSecureSettings, onActivated)
    )
    val steps by viewModel.steps.collectAsState()
    val currentStepIndex by viewModel.currentStepIndex.collectAsState()
    val isCompleted by viewModel.isCompleted.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val outputLines by viewModel.outputLines.collectAsState()
    val command by viewModel.command.collectAsState()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val scrollState = rememberScrollState()

    val horizontalPadding = if (isLandscape) 48.dp else AppSpacing.screenHorizontalPadding

    val hasLocalNetworkPermission by viewModel.hasLocalNetworkPermission.collectAsState()

    // Android 17 (API 37) blocks local network access - and therefore all mDNS
    // discovery used for wireless ADB - until ACCESS_LOCAL_NETWORK is granted.
    // Request it once up front so the retry loops below have a chance to work.
    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setLocalNetworkPermission(granted)
        if (!granted) {
            Toast.makeText(
                context,
                context.getString(R.string.need_local_network_permission),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    LaunchedEffect(isRoot) {
        if (viewModel.needsLocalNetworkPermission()) {
            localNetworkPermissionLauncher.launch(StellarLocalNetwork.PERMISSION)
        }
    }

    LaunchedEffect(currentStepIndex, steps) {
        if (currentStepIndex > 0) {
            val targetScroll = (currentStepIndex * 140).coerceAtMost(scrollState.maxValue)
            scrollState.animateScrollTo(
                targetScroll,
                animationSpec = tween(durationMillis = 500, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            )
        }
    }

    LaunchedEffect(isCompleted, steps) {
        if (isCompleted && steps.none { it.status == StepStatus.ERROR } && errorMessage == null) {
            delay(3000.milliseconds)
            onClose()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            FixedTopAppBar(
                title = if (isRoot) stringResource(R.string.root_start_title) else stringResource(R.string.wireless_debugging_start),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(paddingValues)
                .padding(
                    horizontal = horizontalPadding,
                    vertical = AppSpacing.topBarContentSpacing
                )
                .padding(bottom = AppSpacing.screenBottomPadding)
        ) {
            steps.forEachIndexed { index, step ->
                // 跳过不需要的可选步骤
                if (step.isOptional && step.status == StepStatus.PENDING && index < currentStepIndex) {
                    return@forEachIndexed
                }

                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(index) {
                    delay((index * 100L).milliseconds)
                    visible = true
                }

                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -24 }
                ) {
                    val animatedAlpha by animateFloatAsState(
                        targetValue = if (step.status == StepStatus.PENDING) 0.7f else 1f,
                        animationSpec = tween(300),
                        label = "alpha"
                    )

                    Box(modifier = Modifier.graphicsLayer { alpha = animatedAlpha }) {
                        TimelineStep(
                            isFirst = index == 0,
                            isLast = index == steps.lastIndex && errorMessage == null,
                            title = step.title,
                            icon = step.icon,
                            status = step.status,
                            description = step.description,
                            action = if (step.needsUserAction && step.status == StepStatus.RUNNING) {
                                { StepActionContent(step, viewModel, context) }
                            } else null
                        )
                    }
                }
            }

            if (errorMessage != null) {
                var logVisible by remember { mutableStateOf(false) }
                LaunchedEffect(errorMessage) {
                    delay((steps.size * 100L + 200L).milliseconds)
                    logVisible = true
                    delay(300.milliseconds)
                    scrollState.animateScrollTo(
                        scrollState.maxValue,
                        animationSpec = tween(500, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
                }

                AnimatedVisibility(
                    visible = logVisible,
                    enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -24 }
                ) {
                    Column {
                        if (outputLines.isNotEmpty()) {
                            TimelineLogCard(
                                isLast = false,
                                title = stringResource(R.string.error_report),
                                icon = Icons.Filled.Description,
                                command = command,
                                outputLines = outputLines,
                                context = context,
                                isSuccess = false,
                                errorMessage = errorMessage
                            )
                        }

                        TimelineActionStep(
                            isLast = false,
                            title = stringResource(R.string.retry),
                            icon = Icons.Filled.Refresh,
                            onClick = { viewModel.retry() }
                        )

                        TimelineActionStep(
                            isLast = true,
                            title = stringResource(R.string.back),
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            onClick = onClose
                        )
                    }
                }
            }

            if (isCompleted && outputLines.isNotEmpty()) {
                var logVisible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay((steps.size * 100L + 200L).milliseconds)
                    logVisible = true
                    delay(300.milliseconds)
                    scrollState.animateScrollTo(
                        scrollState.maxValue,
                        animationSpec = tween(500, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
                }

                AnimatedVisibility(
                    visible = logVisible,
                    enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -24 }
                ) {
                    TimelineLogCard(
                        isLast = true,
                        title = stringResource(R.string.startup_log),
                        icon = Icons.Filled.Description,
                        command = command,
                        outputLines = outputLines,
                        context = context,
                        isSuccess = true
                    )
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
private fun StepActionContent(
    step: StepData,
    viewModel: StarterViewModel,
    context: Context
) {
    val hasNotificationPermission by viewModel.hasNotificationPermission.collectAsState()
    val hasLocalNetworkPermission by viewModel.hasLocalNetworkPermission.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.setNotificationPermission(isGranted)
        if (!isGranted) {
            Toast.makeText(context, context.getString(R.string.need_notification_permission), Toast.LENGTH_LONG).show()
        }
    }

    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setLocalNetworkPermission(granted)
        if (!granted) {
            Toast.makeText(context, context.getString(R.string.need_local_network_permission), Toast.LENGTH_LONG).show()
        }
    }

    Column {
        Spacer(Modifier.height(12.dp))

        // Android 17 needs the local network grant before any mDNS discovery can
        // succeed, so offer a way back if the user dismissed or denied it.
        if (!hasLocalNetworkPermission && !viewModel.isRootMode()) {
            Text(
                text = stringResource(R.string.need_local_network_permission),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { localNetworkPermissionLauncher.launch(StellarLocalNetwork.PERMISSION) },
                modifier = Modifier.fillMaxWidth(),
                shape = AppShape.shapes.cardMedium
            ) {
                Text(stringResource(R.string.grant_permission), Modifier.padding(vertical = 4.dp))
            }
            Spacer(Modifier.height(12.dp))
        }

        when (step.title) {
            stringResource(R.string.enable_wireless_debugging) -> {
                if (viewModel.canEnableWirelessDebuggingDirectly()) {
                    Button(
                        onClick = { viewModel.enableWirelessDebugging() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.enable_wireless_debugging), Modifier.padding(vertical = 4.dp))
                    }
                } else {
                    Button(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                                    }
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, context.getString(R.string.cannot_open_dev_options), Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.open_dev_options), Modifier.padding(vertical = 4.dp))
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = { viewModel.continueAfterSetup() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShape.shapes.cardMedium
                ) {
                    Text(stringResource(R.string.already_enabled_continue), Modifier.padding(vertical = 4.dp))
                }
            }

            stringResource(R.string.grant_notification_permission) -> {
                if (!hasNotificationPermission) {
                    Button(
                        onClick = {
                            if (StellarBuildUtils.atLeast33) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                try {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, context.getString(R.string.cannot_open_notification_settings), Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShape.shapes.cardMedium
                    ) {
                        Text(stringResource(R.string.grant_permission), Modifier.padding(vertical = 4.dp))
                    }
                }
            }

            stringResource(R.string.wireless_debugging_pairing) -> {
                val isMiuiOrHyperOs = remember {
                    StellarBuildUtils.systemProperty("ro.miui.ui.version.name").isNotEmpty() ||
                    StellarBuildUtils.systemProperty("ro.mi.os.version.name").isNotEmpty()
                }
                if (isMiuiOrHyperOs) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.miui_pairing_warning_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    stringResource(R.string.miui_pairing_warning_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
                Button(
                    onClick = {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                    putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                                }
                            )
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, context.getString(R.string.cannot_open_dev_options), Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShape.shapes.cardMedium
                ) {
                    Text(stringResource(R.string.open_wireless_debugging_settings), Modifier.padding(vertical = 4.dp))
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = { viewModel.continueAfterSetup() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShape.shapes.cardMedium
                ) {
                    Text(stringResource(R.string.pairing_done_continue), Modifier.padding(vertical = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun TimelineStep(
    isFirst: Boolean,
    isLast: Boolean,
    title: String,
    icon: ImageVector,
    status: StepStatus,
    description: String,
    action: (@Composable ColumnScope.() -> Unit)? = null
) {
    val isCompleted = status == StepStatus.COMPLETED
    val isRunning = status == StepStatus.RUNNING
    val isPending = status == StepStatus.PENDING
    val isError = status == StepStatus.ERROR
    val isWarning = status == StepStatus.WARNING

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(36.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        when {
                            isCompleted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            isError -> MaterialTheme.colorScheme.error.copy(alpha = 0.15f)
                            isWarning -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.15f)
                            isRunning -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.1f)
                        },
                        CircleShape
                    )
                    .padding(6.dp)
                    .background(
                        when {
                            isCompleted -> MaterialTheme.colorScheme.primary
                            isError -> MaterialTheme.colorScheme.error
                            isWarning -> MaterialTheme.colorScheme.tertiary
                            isRunning -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        },
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isCompleted -> Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    isError -> Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.size(16.dp)
                    )
                    isWarning -> Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    isRunning -> CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
            if (!isLast) {
                Box(
                    Modifier
                        .width(2.dp)
                        .weight(1f)
                        .background(
                            when {
                                isCompleted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                                isError -> MaterialTheme.colorScheme.error.copy(alpha = 0.3f)
                                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                            }
                        )
                )
            }
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp),
            shape = AppShape.shapes.cardLarge,
            color = when {
                isCompleted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                isError -> MaterialTheme.colorScheme.errorContainer
                isWarning -> MaterialTheme.colorScheme.tertiaryContainer
                isRunning -> MaterialTheme.colorScheme.surfaceContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(
                                when {
                                    isCompleted -> MaterialTheme.colorScheme.primaryContainer
                                    isError -> MaterialTheme.colorScheme.errorContainer
                                    isWarning -> MaterialTheme.colorScheme.tertiaryContainer
                                    isRunning -> MaterialTheme.colorScheme.primaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                },
                                AppShape.shapes.iconSmall
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = when {
                                isCompleted -> MaterialTheme.colorScheme.primary
                                isError -> MaterialTheme.colorScheme.error
                                isWarning -> MaterialTheme.colorScheme.tertiary
                                isRunning -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            },
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isPending -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            isError -> MaterialTheme.colorScheme.onErrorContainer
                            isWarning -> MaterialTheme.colorScheme.onTertiaryContainer
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = when {
                        isPending -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        isError -> MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f)
                        isWarning -> MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                action?.invoke(this)
            }
        }
    }
}

@SuppressLint("StringFormatInvalid")
@Composable
private fun TimelineLogCard(
    isLast: Boolean,
    title: String,
    icon: ImageVector,
    command: String,
    outputLines: List<String>,
    context: Context,
    isSuccess: Boolean,
    errorMessage: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(36.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        if (isSuccess) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                        else MaterialTheme.colorScheme.error.copy(alpha = 0.15f),
                        CircleShape
                    )
                    .padding(6.dp)
                    .background(
                        if (isSuccess) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSuccess) Icons.Default.Check else Icons.Default.Close,
                    contentDescription = null,
                    tint = if (isSuccess) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onError,
                    modifier = Modifier.size(16.dp)
                )
            }
            if (!isLast) {
                Box(
                    Modifier
                        .width(2.dp)
                        .weight(1f)
                        .background(
                            if (isSuccess) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                            else MaterialTheme.colorScheme.error.copy(alpha = 0.3f)
                        )
                )
            }
        }
        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp),
            shape = AppShape.shapes.cardLarge,
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(
                                if (isSuccess) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.errorContainer,
                                AppShape.shapes.iconSmall
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSuccess) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            val packageInfo = try {
                                context.packageManager.getPackageInfo(context.packageName, 0)
                            } catch (_: Exception) { null }
                            val unknownStr = context.getString(R.string.unknown)
                            val versionName = packageInfo?.versionName ?: unknownStr
                            val versionCode = if (StellarBuildUtils.atLeast28) {
                                packageInfo?.longVersionCode?.toString() ?: unknownStr
                            } else {
                                @Suppress("DEPRECATION")
                                packageInfo?.versionCode?.toString() ?: unknownStr
                            }
                            val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                            val currentTime = dateFormat.format(java.util.Date())

                            val logText = buildString {
                                appendLine("=== Stellar ${if (isSuccess) context.getString(R.string.startup_log) else context.getString(R.string.error_report)} ===")
                                appendLine()
                                appendLine(context.getString(R.string.device_info))
                                appendLine(context.getString(R.string.device_model, "${Build.MANUFACTURER} ${Build.MODEL}"))
                                appendLine(context.getString(R.string.android_version, "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"))
                                appendLine(context.getString(R.string.app_version, "$versionName ($versionCode)"))
                                appendLine(context.getString(R.string.time_label, currentTime))
                                appendLine()
                                appendLine(context.getString(R.string.executed_command))
                                appendLine(command)
                                appendLine()
                                appendLine(context.getString(R.string.command_output))
                                outputLines.forEach { appendLine(it) }
                                if (!isSuccess && !errorMessage.isNullOrBlank()) {
                                    appendLine()
                                    appendLine(context.getString(R.string.error_info))
                                    appendLine(errorMessage)
                                }
                            }
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Stellar Log", logText))
                            Toast.makeText(context, context.getString(R.string.log_copied), Toast.LENGTH_SHORT).show()
                        },
                        shape = AppShape.shapes.buttonSmall14
                    ) {
                        Icon(
                            Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.copy), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineActionStep(
    isLast: Boolean,
    title: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(36.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                        CircleShape
                    )
                    .padding(6.dp)
                    .background(
                        MaterialTheme.colorScheme.primary,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp)
                )
            }
            if (!isLast) {
                Box(
                    Modifier
                        .width(2.dp)
                        .weight(1f)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                )
            }
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp),
            shape = AppShape.shapes.cardLarge,
            color = MaterialTheme.colorScheme.surfaceContainer,
            onClick = onClick
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(
                            MaterialTheme.colorScheme.primaryContainer,
                            AppShape.shapes.iconSmall
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}
