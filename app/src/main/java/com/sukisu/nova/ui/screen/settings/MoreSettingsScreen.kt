package com.sukisu.nova.ui.screen.settings

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.util.findActivity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSettingsScreen(
    onBack: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenRepository: () -> Unit,
    onJoinGroup: () -> Unit,
) {
    val context = LocalContext.current
    var languageMenuExpanded by remember { mutableStateOf(false) }
    var selectedLanguage by remember { mutableStateOf(LocaleHelper.getCurrentLanguage(context)) }
    var feedbackDialogVisible by remember { mutableStateOf(false) }
    val languages = remember {
        listOf(LocaleHelper.SYSTEM) + LocaleHelper.SUPPORTED_TAGS
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_more), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.settings_language),
                            modifier = Modifier.padding(start = 10.dp).weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Box {
                            TextButton(onClick = { languageMenuExpanded = true }) {
                                Text(
                                    if (selectedLanguage.isEmpty()) stringResource(R.string.settings_language_system)
                                    else LocaleHelper.displayName(selectedLanguage),
                                )
                            }
                            DropdownMenu(
                                expanded = languageMenuExpanded,
                                onDismissRequest = { languageMenuExpanded = false },
                            ) {
                                languages.forEach { tag ->
                                    val label = if (tag.isEmpty()) {
                                        stringResource(R.string.settings_language_system)
                                    } else {
                                        LocaleHelper.displayName(tag)
                                    }
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        leadingIcon = {
                                            RadioButton(selected = selectedLanguage == tag, onClick = null)
                                        },
                                        onClick = {
                                            selectedLanguage = tag
                                            languageMenuExpanded = false
                                            LocaleHelper.setLanguage(context, tag)
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                                context.findActivity()?.recreate()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        stringResource(R.string.settings_language_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            MoreSettingsAction(
                title = stringResource(R.string.settings_open_source),
                summary = stringResource(R.string.settings_open_source_desc),
                icon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) },
                onClick = onOpenRepository,
            )
            MoreSettingsAction(
                title = stringResource(R.string.settings_join_qq),
                summary = stringResource(R.string.settings_qq_group_summary),
                icon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) },
                onClick = onJoinGroup,
            )
            MoreSettingsAction(
                title = stringResource(R.string.settings_feedback),
                summary = stringResource(R.string.settings_feedback_desc),
                icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                onClick = { feedbackDialogVisible = true },
            )
            MoreSettingsAction(
                title = stringResource(R.string.about),
                summary = stringResource(R.string.about_project_team),
                icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                onClick = onOpenAbout,
            )
        }
    }

    if (feedbackDialogVisible) {
        AlertDialog(
            onDismissRequest = { feedbackDialogVisible = false },
            title = { Text(stringResource(R.string.settings_feedback_pending_title)) },
            text = { Text(stringResource(R.string.settings_feedback_pending_message)) },
            confirmButton = {
                TextButton(onClick = { feedbackDialogVisible = false }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

@Composable
private fun MoreSettingsAction(
    title: String,
    summary: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
