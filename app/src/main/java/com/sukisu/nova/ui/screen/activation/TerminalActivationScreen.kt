package com.sukisu.nova.ui.screen.activation

import androidx.compose.runtime.Composable
import com.sukisu.nova.ui.screen.scripts.TerminalScreen

/**
 * 终端激活：点进激活方式后直接进入整页终端，并自动执行启动校验指令
 * (`id -u` 等)，不再经过额外的落地页。
 */
@Composable
fun TerminalActivationScreen(onBack: () -> Unit) {
    TerminalScreen(onBack = onBack, runStartupCheck = true)
}
