package com.example.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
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
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.LiquidGlassPill
import com.example.ui.components.NeumorphicIconOrb
import com.example.ui.components.PartialGlassOverlayPanel
import com.example.ui.components.SlimGlassSlider
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun AudioAndSpeedSheet(
    visible: Boolean,
    uiState: PlayerUiState,
    onDismiss: () -> Unit,
    onVolumePercentChange: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onSelectAudioTrack: (EmbeddedTrackOption) -> Unit,
    onSpeedChange: (Float) -> Unit
) {
    val strings = LocalAppStrings.current
    val speedPresets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    PartialGlassOverlayPanel(
        visible = visible,
        title = strings.audioTracks,
        icon = Icons.Rounded.Audiotrack,
        onDismiss = onDismiss
    ) {
        // 1. Embedded Audio Tracks Selector (prominent at the top)
        LiquidGlassCard(
            cornerRadius = 18.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Rounded.Audiotrack,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = strings.audioTracks,
                            style = MaterialTheme.typography.titleSmall.copy(color = Color.White, fontWeight = FontWeight.SemiBold)
                        )
                    }
                    Text(
                        text = "${uiState.audioTracks.size.coerceAtLeast(1)}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = JetBrainsMonoFontFamily
                        )
                    )
                }

                if (uiState.audioTracks.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Track 1",
                            style = MaterialTheme.typography.bodyMedium.copy(color = Color(0xFFE2E8F0)),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                } else {
                    uiState.audioTracks.forEach { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (track.isSelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                    } else {
                                        Color.White.copy(alpha = 0.08f)
                                    }
                                )
                                .border(
                                    1.dp,
                                    if (track.isSelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                    } else {
                                        Color.White.copy(alpha = 0.14f)
                                    },
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable { onSelectAudioTrack(track) }
                                .testTag("audio_track_option_${track.trackIndex}")
                                .padding(horizontal = 12.dp, vertical = 10.dp),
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
                            if (track.isSelected) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }

        // 2. Volume & 200% Boost
        LiquidGlassCard(
            cornerRadius = 18.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NeumorphicIconOrb(
                            icon = if (uiState.isMuted || uiState.volumePercent == 0) {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            },
                            contentDescription = strings.muted,
                            onClick = onToggleMute,
                            size = 36.dp,
                            iconSize = 18.dp,
                            isActive = uiState.isMuted,
                            darkOverlay = true
                        )
                        Text(
                            text = strings.volumeBarTitle,
                            style = MaterialTheme.typography.titleSmall.copy(color = Color.White)
                        )
                    }
                    Text(
                        text = if (uiState.isMuted) strings.muted else "${uiState.volumePercent}%",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            color = if (uiState.volumePercent > 100) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }

                SlimGlassSlider(
                    value = uiState.volumePercent.toFloat(),
                    onValueChange = { onVolumePercentChange(it.toInt()) },
                    valueRange = 0f..200f,
                    activeColor = if (uiState.volumePercent > 100) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary
                )

                if (uiState.volumePercent > 100) {
                    Text(
                        text = strings.boostActive,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFFBBF24)
                    )
                }
            }
        }

        // 3. Playback Speed
        LiquidGlassCard(
            cornerRadius = 18.dp,
            elevation = 4.dp,
            translucentDarkOverlay = true
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.playbackSpeed, style = MaterialTheme.typography.titleSmall.copy(color = Color.White))
                    }
                    Text(
                        text = "${String.format("%.2f", uiState.playbackSpeed)}x",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    speedPresets.forEach { spd ->
                        LiquidGlassPill(
                            text = "${spd}x",
                            onClick = { onSpeedChange(spd) },
                            isActive = kotlin.math.abs(uiState.playbackSpeed - spd) < 0.05f,
                            darkOverlay = true
                        )
                    }
                }

                SlimGlassSlider(
                    value = uiState.playbackSpeed,
                    onValueChange = onSpeedChange,
                    valueRange = 0.25f..3.0f
                )
            }
        }
    }
}
