package com.example.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.RenderedSubtitleLayer
import com.example.data.model.SubtitleFontOption
import com.example.data.model.SubtitleStyleConfig
import com.example.ui.components.LiquidGlassPill
import com.example.ui.components.outerSoftShadow
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.PlayfairDisplayFontFamily
import com.example.ui.theme.PlusJakartaSansFontFamily
import com.example.ui.theme.VazirmatnFontFamily

@Composable
fun MultiLayerSubtitleOverlay(
    layers: List<RenderedSubtitleLayer>,
    style: SubtitleStyleConfig,
    modifier: Modifier = Modifier
) {
    if (layers.isEmpty()) return
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        layers.forEach { layer ->
            StyledSubtitleOverlay(
                text = layer.text,
                style = style
            )
        }
    }
}

@Composable
fun StyledSubtitleOverlay(
    text: String,
    style: SubtitleStyleConfig,
    modifier: Modifier = Modifier
) {
    if (text.isBlank()) return

    val fontFamily = when (style.fontOption) {
        SubtitleFontOption.VAZIRMATN -> VazirmatnFontFamily
        SubtitleFontOption.PLUS_JAKARTA -> PlusJakartaSansFontFamily
        SubtitleFontOption.JETBRAINS_MONO -> JetBrainsMonoFontFamily
        SubtitleFontOption.PLAYFAIR -> PlayfairDisplayFontFamily
    }

    val baseStyle = TextStyle(
        fontFamily = fontFamily,
        fontSize = style.fontSizeSp.sp,
        lineHeight = (style.fontSizeSp * 1.38f).sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center
    )

    Box(
        modifier = modifier
            .padding(horizontal = 24.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = style.backgroundOpacity))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        if (style.strokeWidthDp > 0.1f && style.strokeColor.alpha > 0f) {
            Text(
                text = text,
                style = baseStyle.copy(
                    color = style.strokeColor,
                    drawStyle = Stroke(
                        width = style.strokeWidthDp * 2.2f,
                        join = StrokeJoin.Round
                    )
                ),
                textAlign = TextAlign.Center
            )
        }
        Text(
            text = text,
            style = baseStyle.copy(color = style.textColor),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun OppositeSideVerticalHud(
    visible: Boolean,
    isVolume: Boolean,
    percent: Int,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(initialScale = 0.9f),
        exit = fadeOut() + scaleOut(targetScale = 0.9f),
        modifier = modifier
    ) {
        val maxVal = if (isVolume) 200f else 100f
        val fraction = (percent / maxVal).coerceIn(0f, 1f)
        val isBoosted = isVolume && percent > 100
        val accentColor = if (isBoosted) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary

        Column(
            modifier = Modifier
                .outerSoftShadow(cornerRadius = 24.dp, shadowColor = accentColor.copy(alpha = 0.25f), spread = 6.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.verticalGradient(listOf(Color(0x661C2940), Color(0x4D0A101C)))
                )
                .border(
                    1.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.08f))),
                    RoundedCornerShape(24.dp)
                )
                .padding(horizontal = 14.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = when {
                    isVolume && percent == 0 -> Icons.AutoMirrored.Rounded.VolumeOff
                    isVolume -> Icons.AutoMirrored.Rounded.VolumeUp
                    else -> Icons.Rounded.Brightness6
                },
                contentDescription = if (isVolume) strings.volumeBoostLabel else "Brightness",
                tint = accentColor,
                modifier = Modifier.size(22.dp)
            )

            Box(
                modifier = Modifier
                    .width(8.dp)
                    .height(128.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f)),
                contentAlignment = Alignment.BottomCenter
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(fraction)
                        .clip(CircleShape)
                        .background(accentColor)
                )
            }

            Text(
                text = "$percent%",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (isBoosted) Color(0xFFFBBF24) else Color.White,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun HorizontalSeekPreviewHud(
    visible: Boolean,
    targetMs: Long,
    deltaMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(initialScale = 0.92f),
        exit = fadeOut() + scaleOut(targetScale = 0.92f),
        modifier = modifier
    ) {
        val sign = if (deltaMs >= 0) "+" else "-"
        val absDeltaSec = kotlin.math.abs(deltaMs) / 1000L
        Column(
            modifier = Modifier
                .outerSoftShadow(cornerRadius = 20.dp, shadowColor = Color.Black.copy(alpha = 0.30f), spread = 6.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.verticalGradient(listOf(Color(0x6E1B273C), Color(0x52090F1B)))
                )
                .border(
                    1.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.10f))),
                    RoundedCornerShape(20.dp)
                )
                .padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (deltaMs >= 0) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "${formatTime(targetMs)} / ${formatTime(durationMs)}",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        color = Color.White
                    ),
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = strings.secondsDelta(sign, absDeltaSec),
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun AiChunkLoadingOverlay(
    visible: Boolean,
    statusText: String?,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    AnimatedVisibility(
        visible = visible && !statusText.isNullOrBlank(),
        enter = fadeIn() + scaleIn(initialScale = 0.92f),
        exit = fadeOut() + scaleOut(targetScale = 0.92f),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .outerSoftShadow(cornerRadius = 22.dp, shadowColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f), spread = 6.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.linearGradient(listOf(Color(0x731C283F), Color(0x590B111E)))
                )
                .border(
                    1.dp,
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.38f),
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        )
                    ),
                    RoundedCornerShape(22.dp)
                )
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = strings.aiTranscribeHeader,
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = statusText.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFCBD5E1)),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
fun ResumePlaybackToast(
    resumedFromMs: Long?,
    onStartOver: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    AnimatedVisibility(
        visible = resumedFromMs != null,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .outerSoftShadow(cornerRadius = 99.dp, shadowColor = Color.Black.copy(alpha = 0.28f), spread = 5.dp)
                .clip(CircleShape)
                .background(
                    Brush.horizontalGradient(listOf(Color(0x6E1B273D), Color(0x540B111E)))
                )
                .border(
                    1.dp,
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.10f))),
                    CircleShape
                )
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = strings.resumedFrom(formatTime(resumedFromMs ?: 0L)),
                style = MaterialTheme.typography.labelLarge.copy(color = Color.White),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )

            LiquidGlassPill(
                text = strings.startOver,
                icon = Icons.Rounded.RestartAlt,
                onClick = onStartOver,
                isActive = true,
                darkOverlay = true
            )

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = strings.cancel,
                    tint = Color(0xFFCBD5E1),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
