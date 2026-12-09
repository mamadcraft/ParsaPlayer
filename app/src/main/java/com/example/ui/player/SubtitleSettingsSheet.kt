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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.example.data.model.SubtitleLayerType
import com.example.data.model.SubtitleStyleConfig
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.LiquidGlassPill
import com.example.ui.components.NeumorphicIconOrb
import com.example.ui.components.PartialGlassOverlayPanel
import com.example.ui.components.SlimGlassSlider
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun SubtitleSettingsSheet(
    visible: Boolean,
    uiState: PlayerUiState,
    subtitleStyle: SubtitleStyleConfig,
    onDismiss: () -> Unit,
    onToggleLayer: (SubtitleLayerType) -> Unit,
    onMoveLayer: (SubtitleLayerType, Int) -> Unit,
    onClearLayers: () -> Unit,
    onSelectEmbeddedTrack: (EmbeddedTrackOption) -> Unit,
    onPickExternalSubtitle: () -> Unit,
    onClearAiCache: () -> Unit,
    onDownloadSrt: () -> Unit,
    onUpdateStyle: (SubtitleStyleConfig) -> Unit,
    onNudgeOffsetMs: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onTapSyncSawSub: () -> Unit,
    onTapSyncHeardSpeech: () -> Unit
) {
    val strings = LocalAppStrings.current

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

    fun labelForLayer(layer: SubtitleLayerType): String = when (layer) {
        SubtitleLayerType.EMBEDDED -> strings.embeddedSub
        SubtitleLayerType.EXTERNAL -> uiState.externalSubTitleName ?: strings.externalSub
        SubtitleLayerType.AI_TRANSCRIBED -> strings.aiTranscript
        SubtitleLayerType.AI_TRANSLATED -> strings.aiTranslated
    }

    PartialGlassOverlayPanel(
        visible = visible,
        title = strings.subtitlesHeader,
        icon = Icons.Rounded.Subtitles,
        onDismiss = onDismiss,
        headerAction = {
            LiquidGlassPill(
                text = strings.importFile,
                icon = Icons.Rounded.FolderOpen,
                onClick = onPickExternalSubtitle,
                darkOverlay = true,
                modifier = Modifier.testTag("pick_external_subtitle_button")
            )
        }
    ) {
        // Multi-layer source toggles
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = strings.activeSource,
                style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFFE2E8F0))
            )
            Text(
                text = strings.tapSourceHint,
                style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFF94A3B8))
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiquidGlassPill(
                text = strings.off,
                onClick = onClearLayers,
                isActive = uiState.enabledSubtitleLayers.isEmpty(),
                darkOverlay = true,
                modifier = Modifier.testTag("subtitle_layer_off_pill")
            )
            if (uiState.embeddedSubtitleTracks.isNotEmpty()) {
                LiquidGlassPill(
                    text = "${strings.embeddedSub} (${uiState.embeddedSubtitleTracks.size})",
                    onClick = { onToggleLayer(SubtitleLayerType.EMBEDDED) },
                    isActive = SubtitleLayerType.EMBEDDED in uiState.enabledSubtitleLayers,
                    darkOverlay = true,
                    modifier = Modifier.testTag("subtitle_layer_embedded_pill")
                )
            }
            if (uiState.externalCues.isNotEmpty()) {
                LiquidGlassPill(
                    text = uiState.externalSubTitleName ?: strings.externalSub,
                    onClick = { onToggleLayer(SubtitleLayerType.EXTERNAL) },
                    isActive = SubtitleLayerType.EXTERNAL in uiState.enabledSubtitleLayers,
                    darkOverlay = true,
                    modifier = Modifier.testTag("subtitle_layer_external_pill")
                )
            }
            if (uiState.aiTranscribedCues.isNotEmpty()) {
                LiquidGlassPill(
                    text = "${strings.aiTranscript} (${uiState.aiTranscribedCues.size})",
                    onClick = { onToggleLayer(SubtitleLayerType.AI_TRANSCRIBED) },
                    isActive = SubtitleLayerType.AI_TRANSCRIBED in uiState.enabledSubtitleLayers,
                    darkOverlay = true,
                    modifier = Modifier.testTag("subtitle_layer_ai_tr_pill")
                )
            }
            if (uiState.aiTranslatedCues.isNotEmpty()) {
                LiquidGlassPill(
                    text = "${strings.aiTranslated} (${uiState.aiTranslatedCues.size})",
                    onClick = { onToggleLayer(SubtitleLayerType.AI_TRANSLATED) },
                    isActive = SubtitleLayerType.AI_TRANSLATED in uiState.enabledSubtitleLayers,
                    darkOverlay = true,
                    modifier = Modifier.testTag("subtitle_layer_ai_tl_pill")
                )
            }
        }

        // Top -> Bottom display ordering for active simultaneous layers
        if (uiState.enabledSubtitleLayers.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = strings.activeLayersTitle,
                    style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFFE2E8F0))
                )
                uiState.enabledSubtitleLayers.forEachIndexed { idx, layer ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                            .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${idx + 1}. ${labelForLayer(layer)}",
                            style = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onMoveLayer(layer, -1) },
                                enabled = idx > 0,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("move_layer_up_${layer.name}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = strings.layerPositionUp,
                                    tint = if (idx > 0) Color.White else Color.White.copy(alpha = 0.25f)
                                )
                            }
                            IconButton(
                                onClick = { onMoveLayer(layer, +1) },
                                enabled = idx < uiState.enabledSubtitleLayers.lastIndex,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("move_layer_down_${layer.name}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDownward,
                                    contentDescription = strings.layerPositionDown,
                                    tint = if (idx < uiState.enabledSubtitleLayers.lastIndex) {
                                        Color.White
                                    } else {
                                        Color.White.copy(alpha = 0.25f)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        val hasExportableCues = uiState.aiTranscribedCues.isNotEmpty() ||
            uiState.aiTranslatedCues.isNotEmpty() ||
            uiState.externalCues.isNotEmpty()
        if (hasExportableCues || uiState.aiTranscribedCues.isNotEmpty() || uiState.aiTranslatedCues.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasExportableCues) {
                    LiquidGlassPill(
                        text = strings.downloadSrtLabel,
                        icon = Icons.Rounded.Download,
                        onClick = onDownloadSrt,
                        isActive = true,
                        darkOverlay = true,
                        modifier = Modifier.testTag("download_player_srt_button")
                    )
                }
                if (uiState.aiTranscribedCues.isNotEmpty() || uiState.aiTranslatedCues.isNotEmpty()) {
                    LiquidGlassPill(
                        text = strings.clearAiCache,
                        icon = Icons.Rounded.DeleteSweep,
                        onClick = onClearAiCache,
                        darkOverlay = true,
                        modifier = Modifier.testTag("clear_ai_sub_cache_button")
                    )
                }
            }
        }

        // Embedded tracks
        if (uiState.embeddedSubtitleTracks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = strings.embeddedTracksTitle,
                    style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFFE2E8F0))
                )
                uiState.embeddedSubtitleTracks.forEach { track ->
                    val selected = track.isSelected && SubtitleLayerType.EMBEDDED in uiState.enabledSubtitleLayers
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (selected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                } else {
                                    Color.White.copy(alpha = 0.08f)
                                }
                            )
                            .border(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.16f),
                                RoundedCornerShape(14.dp)
                            )
                            .clickable { onSelectEmbeddedTrack(track) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = track.label,
                            style = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (selected) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.12f))

        // Sync +/- 50ms & Tap-to-Sync
        Text(
            text = strings.syncTitle,
            style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFFE2E8F0))
        )

        LiquidGlassCard(
            cornerRadius = 18.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NeumorphicIconOrb(
                        icon = Icons.Rounded.Remove,
                        contentDescription = "-50ms",
                        onClick = { onNudgeOffsetMs(-50L) },
                        size = 40.dp,
                        iconSize = 20.dp,
                        darkOverlay = true,
                        modifier = Modifier.testTag("sub_sync_minus_50")
                    )

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${if (uiState.subtitleOffsetMs >= 0) "+" else ""}${uiState.subtitleOffsetMs} ms",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = if (uiState.subtitleOffsetMs >= 0) strings.subLaterHint else strings.subEarlierHint,
                            style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFCBD5E1)),
                            maxLines = 1
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.Add,
                            contentDescription = "+50ms",
                            onClick = { onNudgeOffsetMs(+50L) },
                            size = 40.dp,
                            iconSize = 20.dp,
                            darkOverlay = true,
                            modifier = Modifier.testTag("sub_sync_plus_50")
                        )
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "Reset",
                            onClick = onResetOffset,
                            size = 40.dp,
                            iconSize = 20.dp,
                            darkOverlay = true
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LiquidGlassPill(
                        text = strings.tapSyncSaw,
                        icon = Icons.Rounded.Visibility,
                        onClick = onTapSyncSawSub,
                        isActive = uiState.tapSyncSawMs != null,
                        darkOverlay = true,
                        modifier = Modifier.testTag("tap_sync_saw_sub")
                    )
                    LiquidGlassPill(
                        text = strings.tapSyncHeard,
                        icon = Icons.Rounded.Hearing,
                        onClick = onTapSyncHeardSpeech,
                        isActive = uiState.tapSyncHeardMs != null,
                        darkOverlay = true,
                        modifier = Modifier.testTag("tap_sync_heard_speech")
                    )
                }

                if (!uiState.tapSyncMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.tapSyncMessage,
                        style = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.12f))

        // Style Customization
        Text(
            text = strings.styleTitle,
            style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFFE2E8F0))
        )

        if (uiState.renderedSubtitleLayers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.25f))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                StyledSubtitleOverlay(
                    text = strings.previewSample,
                    style = subtitleStyle
                )
            }
        }

        Text(strings.fontFamily, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SubtitleFontOption.entries.forEach { fontOpt ->
                LiquidGlassPill(
                    text = fontOpt.displayName,
                    onClick = { onUpdateStyle(subtitleStyle.copy(fontOption = fontOpt)) },
                    isActive = subtitleStyle.fontOption == fontOpt,
                    darkOverlay = true
                )
            }
        }

        Text(strings.textColor, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            textColorChoices.forEach { argb ->
                val selected = subtitleStyle.textColorArgb == argb
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.45f),
                            shape = CircleShape
                        )
                        .clickable { onUpdateStyle(subtitleStyle.copy(textColorArgb = argb)) }
                )
            }
        }

        Text(strings.strokeColor, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            strokeColorChoices.forEach { argb ->
                val selected = subtitleStyle.strokeColorArgb == argb
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (argb == 0) Color.Transparent else Color(argb))
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.45f),
                            shape = CircleShape
                        )
                        .clickable { onUpdateStyle(subtitleStyle.copy(strokeColorArgb = argb)) },
                    contentAlignment = Alignment.Center
                ) {
                    if (argb == 0) {
                        Text("×", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(strings.fontSize, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
                Text("${subtitleStyle.fontSizeSp.toInt()} sp", style = MaterialTheme.typography.labelSmall.copy(color = Color.White))
            }
            SlimGlassSlider(
                value = subtitleStyle.fontSizeSp,
                onValueChange = { onUpdateStyle(subtitleStyle.copy(fontSizeSp = it)) },
                valueRange = 14f..40f
            )
        }

        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(strings.strokeWidth, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
                Text("${String.format("%.1f", subtitleStyle.strokeWidthDp)} dp", style = MaterialTheme.typography.labelSmall.copy(color = Color.White))
            }
            SlimGlassSlider(
                value = subtitleStyle.strokeWidthDp,
                onValueChange = { onUpdateStyle(subtitleStyle.copy(strokeWidthDp = it)) },
                valueRange = 0f..8f
            )
        }

        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(strings.bgOpacity, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
                Text("${(subtitleStyle.backgroundOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall.copy(color = Color.White))
            }
            SlimGlassSlider(
                value = subtitleStyle.backgroundOpacity,
                onValueChange = { onUpdateStyle(subtitleStyle.copy(backgroundOpacity = it)) },
                valueRange = 0f..0.85f
            )
        }

        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(strings.subtitleBottomMargin, style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFCBD5E1)))
                Text("${subtitleStyle.bottomPaddingDp.toInt()} dp", style = MaterialTheme.typography.labelSmall.copy(color = Color.White))
            }
            SlimGlassSlider(
                value = subtitleStyle.bottomPaddingDp,
                onValueChange = { onUpdateStyle(subtitleStyle.copy(bottomPaddingDp = it)) },
                valueRange = 8f..160f
            )
        }
    }
}
