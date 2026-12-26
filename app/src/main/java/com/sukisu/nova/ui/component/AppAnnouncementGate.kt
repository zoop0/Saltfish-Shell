package com.sukisu.nova.ui.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.sukisu.nova.R
import com.sukisu.nova.ui.onboarding.AnnouncementDismissStore
import com.sukisu.nova.ui.onboarding.AnnouncementRepository
import com.sukisu.nova.ui.onboarding.RemoteAnnouncement

@Composable
fun AppAnnouncementGate(
    enabled: Boolean,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    var announcement by remember { mutableStateOf<RemoteAnnouncement?>(null) }
    var finished by remember { mutableStateOf(false) }

    LaunchedEffect(enabled) {
        if (!enabled || finished) return@LaunchedEffect
        val current = AnnouncementRepository.fetch(context)
        if (current != null && !AnnouncementDismissStore.isDismissed(context, current)) {
            announcement = current
        } else {
            finished = true
            onFinished()
        }
    }

    val current = announcement ?: return
    fun skipAnnouncement() {
        AnnouncementDismissStore.dismiss(context, current)
        announcement = null
        finished = true
        onFinished()
    }

    AlertDialog(
        onDismissRequest = { skipAnnouncement() },
        title = { Text(current.title) },
        text = { Text(current.body) },
        confirmButton = {
            TextButton(onClick = { skipAnnouncement() }) {
                Text(stringResource(R.string.announcement_skip))
            }
        },
    )
}
