package com.sukisu.nova.ui.screen.donation

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.sukisu.nova.R
import com.sukisu.nova.ui.component.material.TopBarBackButton
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DonationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agreementPrefs = remember { context.getSharedPreferences("saltfish_donation", 0) }
    val agreementVersion = 1
    var agreed by remember {
        mutableStateOf(agreementPrefs.getInt("agreement_version", 0) == agreementVersion)
    }
    var qrBytes by remember { mutableStateOf<ByteArray?>(null) }
    var qrFailed by remember { mutableStateOf(false) }

    LaunchedEffect(agreed) {
        if (!agreed) return@LaunchedEffect
        runCatching { DonationQrAsset.load(context) }
            .onSuccess { bytes ->
                if (DonationQrAsset.isValidImage(bytes)) qrBytes = bytes else qrFailed = true
            }
            .onFailure { qrFailed = true }
    }

    fun copyRewardCode() {
        val bytes = qrBytes ?: return
        runCatching { DonationQrAsset.copyToClipboard(context, bytes) }
            .onSuccess {
                Toast.makeText(context, context.getString(R.string.donation_qr_copy_success), Toast.LENGTH_SHORT).show()
            }
            .onFailure {
                Toast.makeText(context, context.getString(R.string.donation_qr_copy_failed), Toast.LENGTH_LONG).show()
            }
    }

    fun performSave() {
        val bytes = qrBytes ?: return
        scope.launch {
            runCatching { DonationQrAsset.save(context, bytes) }
                .onSuccess {
                    Toast.makeText(context, context.getString(R.string.donation_qr_saved), Toast.LENGTH_LONG).show()
                }
                .onFailure {
                    Toast.makeText(context, context.getString(R.string.donation_qr_save_failed), Toast.LENGTH_LONG).show()
                }
        }
    }

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) performSave()
        else Toast.makeText(context, context.getString(R.string.donation_qr_save_failed), Toast.LENGTH_LONG).show()
    }

    fun saveRewardCode() {
        if (qrBytes == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            performSave()
        }
    }

    val qrBitmap = remember(qrBytes) {
        qrBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }

    if (!agreed) {
        AlertDialog(
            onDismissRequest = onBack,
            title = { Text(stringResource(R.string.donation_disclaimer_title)) },
            text = { Text(stringResource(R.string.donation_disclaimer)) },
            confirmButton = {
                TextButton(onClick = {
                    agreementPrefs.edit()
                        .putInt("agreement_version", agreementVersion)
                        .putLong("agreement_accepted_at", System.currentTimeMillis())
                        .apply()
                    agreed = true
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = onBack) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.donation_title)) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        if (agreed) Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                        Icon(Icons.Rounded.Favorite, contentDescription = null,
                            modifier = Modifier.padding(14.dp).size(28.dp),
                            tint = MaterialTheme.colorScheme.onPrimary)
                    }
                    Text(stringResource(R.string.donation_hero_title),
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(stringResource(R.string.donation_hero_summary),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.donation_qr_title),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap!!,
                            contentDescription = stringResource(R.string.donation_qr_title),
                            modifier = Modifier.fillMaxWidth().height(300.dp)
                                .combinedClickable(onClick = {}, onLongClick = { copyRewardCode() }),
                            contentScale = ContentScale.Fit,
                        )
                        Text(stringResource(R.string.donation_qr_long_press),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { copyRewardCode() }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.donation_qr_copy))
                        }
                        Button(onClick = { saveRewardCode() }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.donation_qr_save))
                        }
                    } else {
                        Text(
                            stringResource(if (qrFailed) R.string.donation_qr_load_failed else R.string.donation_qr_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(stringResource(R.string.donation_qr_steps),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Text(
                stringResource(R.string.donation_footer),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.donation_disclaimer_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.donation_disclaimer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
