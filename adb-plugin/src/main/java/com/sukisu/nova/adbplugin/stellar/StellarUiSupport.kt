/*
 * Portions of this file are adapted from Stellar (https://github.com/roro2239/Stellar),
 * licensed under MPL-2.0. Package/theme/viewmodel adapted for Saltfish plugin.
 */
package com.sukisu.nova.adbplugin.stellar

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sukisu.nova.adbplugin.R
import android.content.res.Configuration

object StellarBuildUtils {
    val atLeast28: Boolean get() = Build.VERSION.SDK_INT >= 28
    val atLeast30: Boolean get() = Build.VERSION.SDK_INT >= 30
    val atLeast33: Boolean get() = Build.VERSION.SDK_INT >= 33
    val atLeast34: Boolean get() = Build.VERSION.SDK_INT >= 34
    val atLeast37: Boolean get() = Build.VERSION.SDK_INT >= 37
    fun systemProperty(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        clazz.getMethod("get", String::class.java).invoke(null, key) as? String
    }.getOrNull().orEmpty()
}

object StellarLocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    fun isRequired(): Boolean = StellarBuildUtils.atLeast37
    fun hasAccess(context: Context): Boolean {
        if (!isRequired()) return true
        return context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
    }
}

@Immutable
data class AppShapes(
    val iconMedium18: RoundedCornerShape = RoundedCornerShape(18.dp),
    val iconSmall: RoundedCornerShape = RoundedCornerShape(12.dp),
    val cardLarge: RoundedCornerShape = RoundedCornerShape(24.dp),
    val cardMedium24: RoundedCornerShape = RoundedCornerShape(24.dp),
    val cardMedium: RoundedCornerShape = RoundedCornerShape(16.dp),
    val buttonMedium: RoundedCornerShape = RoundedCornerShape(16.dp),
    val buttonSmall14: RoundedCornerShape = RoundedCornerShape(14.dp),
    val inputField: RoundedCornerShape = RoundedCornerShape(16.dp),
    val dialog: RoundedCornerShape = RoundedCornerShape(28.dp),
    val dialogContent: RoundedCornerShape = RoundedCornerShape(16.dp),
    val tag: RoundedCornerShape = RoundedCornerShape(6.dp),
    val fab: RoundedCornerShape = RoundedCornerShape(16.dp),
)

object AppShape {
    val shapes = AppShapes()
}

object AppSpacing {
    val topBarContentSpacing = 16.dp
    val screenHorizontalPadding = 16.dp
    val screenBottomPadding = 16.dp
    val itemSpacing = 16.dp
    val cardSpacing = 12.dp
    val dialogPadding = 24.dp
    val dialogContentSpacing = 12.dp
    val dialogButtonSpacing = 8.dp
    val selectorPadding = 6.dp
    val selectorItemSpacing = 4.dp
    val selectorItemHeight = 40.dp
    val selectorItemHeightSmall = 36.dp
    val sectionSpacing = 16.dp
    val cardPadding = 16.dp
    val iconContainerSize = 40.dp
    val iconSize = 22.dp
    val titleSubtitleSpacing = 4.dp
    val iconTextSpacing = 12.dp
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FixedTopAppBar(
    title: String,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {}
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val colors = if (isLandscape) {
        TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface
        )
    } else {
        TopAppBarDefaults.topAppBarColors()
    }
    androidx.compose.material3.TopAppBar(
        title = { Text(text = title, fontWeight = FontWeight.Bold) },
        navigationIcon = navigationIcon,
        actions = { actions() },
        colors = colors
    )
}

data class StarterActivation(
    val uid: Int,
    val host: String,
    val port: Int,
    val model: String,
    val permanent: Boolean = false,
)
