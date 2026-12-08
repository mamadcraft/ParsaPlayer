package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Liquid-glass card with multi-stop translucent surface, specular top highlight border,
 * and soft ambient shadow.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    elevation: Dp = 10.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val shape = RoundedCornerShape(cornerRadius)

    val bgBrush = if (isDark) {
        Brush.linearGradient(
            listOf(
                Color(0xFF1A2336).copy(alpha = 0.78f),
                Color(0xFF0E1422).copy(alpha = 0.68f)
            )
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.88f),
                Color(0xFFF1F5F9).copy(alpha = 0.75f)
            )
        )
    }

    val borderBrush = if (isDark) {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.24f),
                Color.White.copy(alpha = 0.05f),
                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
            )
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.95f),
                Color(0xFFCBD5E1).copy(alpha = 0.55f)
            )
        )
    }

    val clickableMod = if (onClick != null) {
        Modifier.clickable(onClick = onClick)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                spotColor = Color.Black.copy(alpha = 0.35f)
            )
            .clip(shape)
            .background(bgBrush)
            .border(width = 1.dp, brush = borderBrush, shape = shape)
            .then(clickableMod),
        content = content
    )
}

/**
 * Soft-neumorphic circular icon button with depth shadow, subtle highlight rim,
 * and optional active accent glow.
 */
@Composable
fun NeumorphicIconOrb(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    iconSize: Dp = 22.dp,
    isActive: Boolean = false,
    darkOverlay: Boolean = false
) {
    val isDark = darkOverlay || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val primary = MaterialTheme.colorScheme.primary

    val fillBrush = when {
        isActive -> Brush.linearGradient(listOf(primary, MaterialTheme.colorScheme.secondary))
        isDark -> Brush.linearGradient(listOf(Color(0xCC1E293B), Color(0xCC0F172A)))
        else -> Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0)))
    }

    val rimBrush = if (isActive) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.1f)))
    } else if (isDark) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.35f)))
    } else {
        Brush.linearGradient(listOf(Color.White, Color(0xFFCBD5E1)))
    }

    val tint = when {
        isActive -> MaterialTheme.colorScheme.onPrimary
        isDark -> Color.White
        else -> Color(0xFF0F172A)
    }

    Box(
        modifier = modifier
            .size(size)
            .shadow(
                elevation = if (isActive) 12.dp else 6.dp,
                shape = CircleShape,
                ambientColor = if (isActive) primary.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.3f),
                spotColor = if (isActive) primary.copy(alpha = 0.45f) else Color.Black.copy(alpha = 0.35f)
            )
            .clip(CircleShape)
            .background(fillBrush)
            .border(1.dp, rimBrush, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Single-line Liquid-Glass pill button with icon and text that never wraps awkwardly.
 */
@Composable
fun LiquidGlassPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    isActive: Boolean = false,
    darkOverlay: Boolean = false
) {
    val isDark = darkOverlay || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val primary = MaterialTheme.colorScheme.primary

    val bgBrush = when {
        isActive -> Brush.horizontalGradient(listOf(primary, MaterialTheme.colorScheme.secondary))
        isDark -> Brush.horizontalGradient(listOf(Color(0xB81E293B), Color(0xB80F172A)))
        else -> Brush.horizontalGradient(listOf(Color(0xF0FFFFFF), Color(0xE0E2E8F0)))
    }

    val rimColor = if (isActive) {
        Color.White.copy(alpha = 0.38f)
    } else if (isDark) {
        Color.White.copy(alpha = 0.18f)
    } else {
        Color(0xFFCBD5E1)
    }

    val contentColor = when {
        isActive -> MaterialTheme.colorScheme.onPrimary
        isDark -> Color.White
        else -> Color(0xFF0F172A)
    }

    Row(
        modifier = modifier
            .shadow(
                elevation = if (isActive) 8.dp else 4.dp,
                shape = CircleShape,
                ambientColor = if (isActive) primary.copy(alpha = 0.4f) else Color.Black.copy(alpha = 0.25f)
            )
            .clip(CircleShape)
            .background(bgBrush)
            .border(1.dp, rimColor, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isActive) contentColor else primary,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                color = contentColor,
                fontWeight = FontWeight.SemiBold
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
