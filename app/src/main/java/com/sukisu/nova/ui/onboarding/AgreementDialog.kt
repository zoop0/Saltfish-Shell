package com.sukisu.nova.ui.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import java.util.Locale

/**
 * Shown on the home screen once after onboarding. Rejecting leaves the app; agreeing
 * persists the acceptance and unlocks normal use.
 */
@Composable
fun AgreementDialog(
    onAgree: () -> Unit,
    onReject: () -> Unit,
) {
    val locale = Locale.getDefault()
    val language = when {
        locale.language.equals("zh", ignoreCase = true) && locale.country.equals("TW", ignoreCase = true) -> "zh-TW"
        locale.language.equals("zh", ignoreCase = true) -> "zh-CN"
        else -> "en"
    }
    val texts = onboardingTexts(language)
    var expandedOne by remember { mutableStateOf(false) }
    var expandedTwo by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = { /* The user must choose explicitly. */ }) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            shadowElevation = 10.dp,
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = texts.agreementTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = texts.agreementIntro,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = texts.agreementOneLink,
                    modifier = Modifier.fillMaxWidth().clickable { expandedOne = !expandedOne },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (expandedOne) {
                    AgreementBody(texts.agreementOneBody)
                }

                Text(
                    text = texts.agreementTwoLink,
                    modifier = Modifier.fillMaxWidth().clickable { expandedTwo = !expandedTwo },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (expandedTwo) {
                    AgreementBody(texts.agreementTwoBody)
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onReject,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(texts.rejectExit)
                    }
                    Button(onClick = onAgree) {
                        Text(texts.agree)
                    }
                }
            }
        }
    }
}

@Composable
private fun AgreementBody(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}