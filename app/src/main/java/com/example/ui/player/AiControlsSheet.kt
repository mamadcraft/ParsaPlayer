package com.example.ui.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.AppSettings
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.LiquidGlassPill
import com.example.ui.components.PartialGlassOverlayPanel
import com.example.ui.i18n.LocalAppStrings

@Composable
fun AiControlsSheet(
    visible: Boolean,
    uiState: PlayerUiState,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onToggleTranscribe: () -> Unit,
    onToggleDirectTranslate: () -> Unit,
    onToggleLiveDub: () -> Unit,
    onTranslateColloquial: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val strings = LocalAppStrings.current
    var targetLanguage by remember(settings.defaultTargetLanguage) {
        mutableStateOf(settings.defaultTargetLanguage)
    }

    val quickLanguages = listOf(
        strings.colloquialFaPreset,
        "English",
        "العربية",
        "Français",
        "Español"
    )

    PartialGlassOverlayPanel(
        visible = visible,
        title = strings.aiHubTitle,
        icon = Icons.Rounded.AutoAwesome,
        onDismiss = onDismiss,
        headerAction = {
            LiquidGlassPill(
                text = strings.modelsAndKeys,
                icon = Icons.Rounded.Settings,
                onClick = {
                    onDismiss()
                    onOpenSettings()
                },
                darkOverlay = true
            )
        }
    ) {
        if (settings.apiKeys.none { it.enabled && it.key.isNotBlank() }) {
            LiquidGlassCard(
                cornerRadius = 14.dp,
                elevation = 2.dp,
                translucentDarkOverlay = true
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        strings.noApiKeyTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color(0xFFFCA5A5)
                    )
                    Text(
                        strings.noApiKeyBody,
                        style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFE2E8F0))
                    )
                }
            }
        }

        // 1. Live Chunked Transcribe
        LiquidGlassCard(
            cornerRadius = 16.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Subtitles, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(strings.transcribeShort, style = MaterialTheme.typography.titleSmall.copy(color = Color.White))
                    }
                    Text(
                        text = settings.modelPriorities.transcribeModels.firstOrNull().orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFCBD5E1),
                        maxLines = 1
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.directTranslateToggle,
                        style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFE2E8F0)),
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = uiState.isDirectTranslateTranscribe,
                        onCheckedChange = { onToggleDirectTranslate() }
                    )
                }
                Button(
                    onClick = {
                        onToggleTranscribe()
                        onDismiss()
                    },
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_transcribe_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isAiTranscribeActive) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                        }
                    )
                ) {
                    Text(
                        text = if (uiState.isAiTranscribeActive) strings.stopTranscribe else strings.startTranscribe,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // 2. Live Chunked Dubbing
        LiquidGlassCard(
            cornerRadius = 16.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(strings.liveDubShort, style = MaterialTheme.typography.titleSmall.copy(color = Color.White))
                    }
                    Text(
                        text = settings.modelPriorities.liveTranslateModels.firstOrNull().orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFCBD5E1),
                        maxLines = 1
                    )
                }
                Button(
                    onClick = {
                        onToggleLiveDub()
                        onDismiss()
                    },
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_livedub_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isAiLiveDubActive) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.85f)
                        }
                    )
                ) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (uiState.isAiLiveDubActive) strings.stopLiveDub else strings.startLiveDub,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.12f))

        // 3. Translate Subtitles
        LiquidGlassCard(
            cornerRadius = 16.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(strings.translateSubtitlesTitle, style = MaterialTheme.typography.titleSmall.copy(color = Color.White))
                    }
                    Text(
                        text = settings.modelPriorities.subtitleTranslateModels.firstOrNull().orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFCBD5E1),
                        maxLines = 1
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quickLanguages.forEach { lang ->
                        LiquidGlassPill(
                            text = lang,
                            onClick = { targetLanguage = lang },
                            isActive = targetLanguage == lang,
                            darkOverlay = true
                        )
                    }
                }

                OutlinedTextField(
                    value = targetLanguage,
                    onValueChange = { targetLanguage = it },
                    label = { Text(strings.targetLanguageLabel) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedLabelColor = MaterialTheme.colorScheme.primary,
                        unfocusedLabelColor = Color(0xFFCBD5E1),
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.30f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = { onTranslateColloquial(targetLanguage) },
                    enabled = !uiState.isTranslatingSubtitles,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_translate_subtitles_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                    )
                ) {
                    if (uiState.isTranslatingSubtitles) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.translating, maxLines = 1, softWrap = false)
                    } else {
                        Text(strings.translateNow, maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        if (uiState.aiLastMeta != null) {
            Text(
                text = strings.lastSuccessMeta(uiState.aiLastMeta.modelUsed, uiState.aiLastMeta.keyLabelUsed),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
