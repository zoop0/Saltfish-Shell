package com.sukisu.nova.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.ui.onboarding.AnnouncementDismissStore
import com.sukisu.nova.ui.onboarding.RemoteAnnouncement

@Composable
fun AppAnnouncementGate(
    enabled: Boolean,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val startupState by AppStartupPrefetch.state.collectAsState()
    var announcement by remember { mutableStateOf<RemoteAnnouncement?>(null) }
    var finished by remember { mutableStateOf(false) }
    var suppress24h by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (enabled) AppStartupPrefetch.start(context)
    }

    // Every cold start (including swiping the app from recents and reopening)
    // reaches this gate again. Only an unexpired explicit 24-hour suppression
    // for the same announcement signature hides the dialog.
    LaunchedEffect(enabled, startupState.announcementReady) {
        if (!enabled || finished || !startupState.announcementReady) return@LaunchedEffect
        val current = startupState.announcement
        if (current != null &&
            !AnnouncementDismissStore.isSuppressed(context, current) &&
            !AnnouncementDismissStore.consumeSessionSeen(current)
        ) {
            suppress24h = false
            announcement = current
        } else {
            finished = true
            onFinished()
        }
    }

    val current = announcement ?: return
    fun confirmAnnouncement() {
        if (suppress24h) AnnouncementDismissStore.suppress24h(context, current)
        announcement = null
        finished = true
        onFinished()
    }

    AlertDialog(
        onDismissRequest = { /* must press 确定; outside/back tap does not dismiss */ },
        title = { Text(current.title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = current.body,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { suppress24h = !suppress24h },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = suppress24h,
                        onCheckedChange = { suppress24h = it },
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.announcement_suppress_24h),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { confirmAnnouncement() }) {
                Text(stringResource(R.string.announcement_confirm))
            }
        },
    )
}
