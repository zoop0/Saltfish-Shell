package com.sukisu.nova.ui.screen.about

import androidx.compose.runtime.Immutable
import com.sukisu.nova.ui.component.AppUpdateRequest
import com.sukisu.nova.ui.util.BuiltinAppIcon

@Immutable
data class AboutUiState(
    val title: String,
    val appName: String,
    val versionName: String,
    val versionCode: Int,
    val icon: BuiltinAppIcon,
    val links: List<LinkInfo>,
    val checkUpdate: Boolean = true,
    val checkCiUpdate: Boolean = false,
    val checkModuleUpdate: Boolean = true,
    val updateCheckStatus: AppUpdateRequest.Status = AppUpdateRequest.Status.Idle,
)

@Immutable
data class AboutScreenActions(
    val onBack: () -> Unit,
    val onOpenLink: (String) -> Unit,
    val onCheckUpdate: () -> Unit = {},
    val onSetCheckUpdate: (Boolean) -> Unit = {},
    val onSetCheckCiUpdate: (Boolean) -> Unit = {},
    val onSetCheckModuleUpdate: (Boolean) -> Unit = {},
)
