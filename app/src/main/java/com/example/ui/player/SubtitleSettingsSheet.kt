package com.example.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.EmbeddedTrackOption
import com.example.data.model.SubtitleFontOption
import com.example.data.model.SubtitleSourceType
import com.example.data.model.SubtitleStyleConfig
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubtitleSettingsSheet(
    uiState: PlayerUiState,
    subtitleStyle: SubtitleStyleConfig,
    onDismiss: () -> Unit,
    onSelectSource: (SubtitleSourceType) -> Unit,
    onSelectEmbeddedTrack: (EmbeddedTrackOption) -> Unit,
    onPickExternalSubtitle: () -> Unit,
    onClearAiCache: () -> Unit,
    onUpdateStyle: (SubtitleStyleConfig) -> Unit,
    onNudgeOffsetMs: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onTapSyncSawSub: () -> Unit,
    onTapSyncHeardSpeech: () -> Unit
) {
    val strings = LocalAppStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val textColorChoices = listOf(
        0xFFFFFFFF.toInt(),
        0xFFFDE047.toInt(),
        0xFF38BDF8.toInt(),
        0xFF4ADE80.toInt(),
        0xFFFB7185.toInt(),
        0xFFFDBA74.toInt()
    )
    val strokeColorChoices = listOf(
        0xFF000000.toInt(),
        0xFF1E293B.toInt(),
        0xFF7F1D1D.toInt(),
        0xFFFFFFFF.toInt(),
        0x00000000
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Subtitles, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(strings.subtitlesHeader, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onPickExternalSubtitle,
                    shape = CircleShape,
                    modifier = Modifier.testTag("pick_external_subtitle_button")
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.importFile, maxLines = 1, softWrap = false)
                }
            }

            // Source switcher
            Text(strings.activeSource, style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = uiState.subtitleSource == SubtitleSourceType.OFF,
                    onClick = { onSelectSource(SubtitleSourceType.OFF) },
                    label = { Text(strings.off, maxLines = 1, softWrap = false) }
                )
                if (uiState.embeddedSubtitleTracks.isNotEmpty()) {
                    FilterChip(
                        selected = uiState.subtitleSource == SubtitleSourceType.EMBEDDED,
                        onClick = { onSelectSource(SubtitleSourceType.EMBEDDED) },
                        label = { Text("${strings.embeddedSub} (${uiState.embeddedSubtitleTracks.size})", maxLines = 1, softWrap = false) }
                    )
                }
                if (uiState.externalCues.isNotEmpty()) {
                    FilterChip(
                        selected = uiState.subtitleSource == SubtitleSourceType.EXTERNAL,
                        onClick = { onSelectSource(SubtitleSourceType.EXTERNAL) },
                        label = { Text(uiState.externalSubTitleName ?: strings.externalSub, maxLines = 1, softWrap = false) }
                    )
                }
                if (uiState.aiTranscribedCues.isNotEmpty()) {
                    FilterChip(
                        selected = uiState.subtitleSource == SubtitleSourceType.AI_TRANSCRIBED,
                        onClick = { onSelectSource(SubtitleSourceType.AI_TRANSCRIBED) },
                        label = { Text("${strings.aiTranscript} (${uiState.aiTranscribedCues.size})", maxLines = 1, softWrap = false) }
                    )
                }
                if (uiState.aiTranslatedCues.isNotEmpty()) {
                    FilterChip(
                        selected = uiState.subtitleSource == SubtitleSourceType.AI_TRANSLATED,
                        onClick = { onSelectSource(SubtitleSourceType.AI_TRANSLATED) },
                        label = { Text("${strings.aiTranslated} (${uiState.aiTranslatedCues.size})", maxLines = 1, softWrap = false) }
                    )
                }
            }

            // Clear AI Cache / Rebuild Subtitles button when AI subtitles exist
            if (uiState.aiTranscribedCues.isNotEmpty() || uiState.aiTranslatedCues.isNotEmpty()) {
                OutlinedButton(
                    onClick = onClearAiCache,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("clear_ai_sub_cache_button")
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.clearAiCache, maxLines = 1, softWrap = false)
                }
            }

            // Embedded tracks
            if (uiState.embeddedSubtitleTracks.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.embeddedTracksTitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    uiState.embeddedSubtitleTracks.forEach { track ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectEmbeddedTrack(track) },
                            color = if (track.isSelected && uiState.subtitleSource == SubtitleSourceType.EMBEDDED) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(track.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (track.isSelected && uiState.subtitleSource == SubtitleSourceType.EMBEDDED) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            // Sync +/- 50ms & Tap-to-Sync (clean single-line stacked or spacious buttons)
            Text(strings.syncTitle, style = MaterialTheme.typography.titleMedium)

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { onNudgeOffsetMs(-50L) },
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface)
                                .testTag("sub_sync_minus_50")
                        ) {
                            Icon(Icons.Rounded.Remove, contentDescription = "-50ms")
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "${if (uiState.subtitleOffsetMs >= 0) "+" else ""}${uiState.subtitleOffsetMs} ms",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = MaterialTheme.colorScheme.primary
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = if (uiState.subtitleOffsetMs >= 0) strings.subLaterHint else strings.subEarlierHint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            IconButton(
                                onClick = { onNudgeOffsetMs(+50L) },
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surface)
                                    .testTag("sub_sync_plus_50")
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "+50ms")
                            }
                            IconButton(
                                onClick = onResetOffset,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surface)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Reset")
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onTapSyncSawSub,
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tap_sync_saw_sub"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (uiState.tapSyncSawMs != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.secondary
                                }
                            )
                        ) {
                            Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.tapSyncSaw, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }

                        Button(
                            onClick = onTapSyncHeardSpeech,
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tap_sync_heard_speech"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (uiState.tapSyncHeardMs != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.secondary
                                }
                            )
                        ) {
                            Icon(Icons.Rounded.Hearing, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.tapSyncHeard, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    if (!uiState.tapSyncMessage.isNullOrBlank()) {
                        Text(
                            text = uiState.tapSyncMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            HorizontalDivider()

            // Style Customization
            Text(strings.styleTitle, style = MaterialTheme.typography.titleMedium)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF101827))
                    .padding(vertical = 18.dp),
                contentAlignment = Alignment.Center
            ) {
                StyledSubtitleOverlay(
                    text = strings.previewSample,
                    style = subtitleStyle
                )
            }

            Text(strings.fontFamily, style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SubtitleFontOption.entries.forEach { fontOpt ->
                    FilterChip(
                        selected = subtitleStyle.fontOption == fontOpt,
                        onClick = { onUpdateStyle(subtitleStyle.copy(fontOption = fontOpt)) },
                        label = { Text(fontOpt.displayName, maxLines = 1, softWrap = false) }
                    )
                }
            }

            Text(strings.textColor, style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                textColorChoices.forEach { argb ->
                    val selected = subtitleStyle.textColorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.Gray,
                                shape = CircleShape
                            )
                            .clickable { onUpdateStyle(subtitleStyle.copy(textColorArgb = argb)) }
                    )
                }
            }

            Text(strings.strokeColor, style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                strokeColorChoices.forEach { argb ->
                    val selected = subtitleStyle.strokeColorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (argb == 0) Color.Transparent else Color(argb))
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.Gray,
                                shape = CircleShape
                            )
                            .clickable { onUpdateStyle(subtitleStyle.copy(strokeColorArgb = argb)) },
                        contentAlignment = Alignment.Center
                    ) {
                        if (argb == 0) {
                            Text("×", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(strings.fontSize, style = MaterialTheme.typography.labelLarge)
                    Text("${subtitleStyle.fontSizeSp.toInt()} sp", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = subtitleStyle.fontSizeSp,
                    onValueChange = { onUpdateStyle(subtitleStyle.copy(fontSizeSp = it)) },
                    valueRange = 14f..40f
                )
            }

            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(strings.strokeWidth, style = MaterialTheme.typography.labelLarge)
                    Text("${String.format("%.1f", subtitleStyle.strokeWidthDp)} dp", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = subtitleStyle.strokeWidthDp,
                    onValueChange = { onUpdateStyle(subtitleStyle.copy(strokeWidthDp = it)) },
                    valueRange = 0f..8f
                )
            }

            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(strings.bgOpacity, style = MaterialTheme.typography.labelLarge)
                    Text("${(subtitleStyle.backgroundOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                Slider(
                    value = subtitleStyle.backgroundOpacity,
                    onValueChange = { onUpdateStyle(subtitleStyle.copy(backgroundOpacity = it)) },
                    valueRange = 0f..0.85f
                )
            }
        }
    }
}
