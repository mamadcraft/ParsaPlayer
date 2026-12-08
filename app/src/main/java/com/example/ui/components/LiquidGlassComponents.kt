package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Liquid-glass + soft-neumorphic card with translucent frosted fill, specular edge bevel,
 * and ambient elevation.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    elevation: Dp = 10.dp,
    translucentDarkOverlay: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = translucentDarkOverlay || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val shape = RoundedCornerShape(cornerRadius)
    val primary = MaterialTheme.colorScheme.primary

    val bgBrush = when {
        translucentDarkOverlay -> Brush.linearGradient(
            listOf(
                Color(0xFF1A263D).copy(alpha = 0.44f),
                Color(0xFF0A101E).copy(alpha = 0.34f)
            )
        )
        isDark -> Brush.linearGradient(
            listOf(
                Color(0xFF1A2336).copy(alpha = 0.72f),
                Color(0xFF0E1422).copy(alpha = 0.60f)
            )
        )
        else -> Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.88f),
                Color(0xFFF1F5F9).copy(alpha = 0.74f)
            )
        )
    }

    val borderBrush = when {
        translucentDarkOverlay -> Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.36f),
                Color.White.copy(alpha = 0.08f),
                primary.copy(alpha = 0.28f)
            )
        )
        isDark -> Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.26f),
                Color.White.copy(alpha = 0.06f),
                primary.copy(alpha = 0.18f)
            )
        )
        else -> Brush.linearGradient(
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
                ambientColor = primary.copy(alpha = if (translucentDarkOverlay) 0.22f else 0.18f),
                spotColor = Color.Black.copy(alpha = if (translucentDarkOverlay) 0.28f else 0.35f)
            )
            .clip(shape)
            .background(bgBrush)
            .border(width = 1.dp, brush = borderBrush, shape = shape)
            .then(clickableMod),
        content = content
    )
}

/**
 * Translucent Liquid-Glass + Soft-Neumorphic circular icon button.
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
    val secondary = MaterialTheme.colorScheme.secondary

    val fillBrush = when {
        isActive && darkOverlay -> Brush.linearGradient(
            listOf(primary.copy(alpha = 0.72f), secondary.copy(alpha = 0.60f))
        )
        isActive -> Brush.linearGradient(listOf(primary, secondary))
        darkOverlay -> Brush.linearGradient(
            listOf(Color(0x5225344E), Color(0x3D0B1220))
        )
        isDark -> Brush.linearGradient(listOf(Color(0xB81E293B), Color(0xAD0F172A)))
        else -> Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE2E8F0)))
    }

    val rimBrush = if (isActive) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.58f), Color.White.copy(alpha = 0.16f)))
    } else if (isDark) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.36f), Color.Black.copy(alpha = 0.28f)))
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
                elevation = if (isActive) 10.dp else 5.dp,
                shape = CircleShape,
                ambientColor = if (isActive) primary.copy(alpha = 0.45f) else Color.Black.copy(alpha = 0.22f),
                spotColor = if (isActive) primary.copy(alpha = 0.40f) else Color.Black.copy(alpha = 0.28f)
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
 * Translucent single-line Liquid-Glass + Neumorphic pill button.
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
    val secondary = MaterialTheme.colorScheme.secondary

    val bgBrush = when {
        isActive && darkOverlay -> Brush.horizontalGradient(
            listOf(primary.copy(alpha = 0.74f), secondary.copy(alpha = 0.62f))
        )
        isActive -> Brush.horizontalGradient(listOf(primary, secondary))
        darkOverlay -> Brush.horizontalGradient(
            listOf(Color(0x4D24334C), Color(0x380D1526))
        )
        isDark -> Brush.horizontalGradient(listOf(Color(0xAD1E293B), Color(0xA30F172A)))
        else -> Brush.horizontalGradient(listOf(Color(0xF0FFFFFF), Color(0xE0E2E8F0)))
    }

    val rimBrush = if (isActive) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.50f), Color.White.copy(alpha = 0.14f)))
    } else if (isDark) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.34f), Color.Black.copy(alpha = 0.22f)))
    } else {
        Brush.linearGradient(listOf(Color.White, Color(0xFFCBD5E1)))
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
                ambientColor = if (isActive) primary.copy(alpha = 0.38f) else Color.Black.copy(alpha = 0.20f)
            )
            .clip(CircleShape)
            .background(bgBrush)
            .border(1.dp, rimBrush, CircleShape)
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

/**
 * Slim video timeline seekbar with a 3.5dp glass track, buffered fill,
 * active gradient progress, and a clean circular thumb dot.
 */
@Composable
fun SlimVideoSeekBar(
    valueMs: Long,
    durationMs: Long,
    bufferedMs: Long = 0L,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val safeDuration = durationMs.coerceAtLeast(1L)

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }

    val progressFraction = if (isDragging) {
        dragFraction
    } else {
        (valueMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    }
    val bufferedFraction = (bufferedMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .height(34.dp)
            .onSizeChanged { barWidthPx = it.width.coerceAtLeast(1).toFloat() }
            .pointerInput(safeDuration) {
                detectTapGestures { offset ->
                    val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                    onSeek((frac * safeDuration).toLong())
                }
            }
            .pointerInput(safeDuration) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        dragFraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        onSeek((dragFraction * safeDuration).toLong())
                        isDragging = false
                    },
                    onDragCancel = { isDragging = false },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        onSeek((dragFraction * safeDuration).toLong())
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
        ) {
            val trackHeight = 3.5.dp.toPx()
            val centerY = size.height / 2f
            val trackTop = centerY - trackHeight / 2f
            val cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)

            // Inactive background track
            drawRoundRect(
                color = Color.White.copy(alpha = 0.24f),
                topLeft = Offset(0f, trackTop),
                size = Size(size.width, trackHeight),
                cornerRadius = cornerRadius
            )

            // Buffered progress track
            if (bufferedFraction > 0f) {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.36f),
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width * bufferedFraction, trackHeight),
                    cornerRadius = cornerRadius
                )
            }

            // Active progress track
            val activeWidth = size.width * progressFraction
            if (activeWidth > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(primary, secondary)),
                    topLeft = Offset(0f, trackTop),
                    size = Size(activeWidth, trackHeight),
                    cornerRadius = cornerRadius
                )
            }

            // Circular thumb dot (no vertical line!)
            val thumbRadius = if (isDragging) 8.dp.toPx() else 6.5.dp.toPx()
            val thumbX = activeWidth.coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
            val thumbCenter = Offset(thumbX, centerY)

            // Outer soft glow halo
            drawCircle(
                color = primary.copy(alpha = if (isDragging) 0.38f else 0.26f),
                radius = thumbRadius * 1.65f,
                center = thumbCenter
            )
            // Outer accent ring
            drawCircle(
                color = primary,
                radius = thumbRadius,
                center = thumbCenter
            )
            // Crisp specular core
            drawCircle(
                color = Color.White,
                radius = thumbRadius * 0.56f,
                center = thumbCenter
            )
        }
    }
}

/**
 * Slim glass continuous slider for volume, speed, and subtitle styling controls.
 */
@Composable
fun SlimGlassSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = MaterialTheme.colorScheme.primary
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    var barWidthPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }

    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .height(32.dp)
            .onSizeChanged { barWidthPx = it.width.coerceAtLeast(1).toFloat() }
            .pointerInput(valueRange) {
                detectTapGestures { offset ->
                    val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                    onValueChange(valueRange.start + frac * span)
                }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        val frac = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        onValueChange(valueRange.start + frac * span)
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val frac = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        onValueChange(valueRange.start + frac * span)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp)
        ) {
            val trackH = 3.5.dp.toPx()
            val cy = size.height / 2f
            val top = cy - trackH / 2f
            val r = CornerRadius(trackH / 2f, trackH / 2f)

            drawRoundRect(
                color = Color.White.copy(alpha = 0.22f),
                topLeft = Offset(0f, top),
                size = Size(size.width, trackH),
                cornerRadius = r
            )

            val activeW = size.width * fraction
            if (activeW > 0f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(0f, top),
                    size = Size(activeW, trackH),
                    cornerRadius = r
                )
            }

            val thumbRadius = if (isDragging) 7.5.dp.toPx() else 6.dp.toPx()
            val tx = activeW.coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
            drawCircle(
                color = activeColor.copy(alpha = 0.30f),
                radius = thumbRadius * 1.5f,
                center = Offset(tx, cy)
            )
            drawCircle(
                color = activeColor,
                radius = thumbRadius,
                center = Offset(tx, cy)
            )
            drawCircle(
                color = Color.White,
                radius = thumbRadius * 0.5f,
                center = Offset(tx, cy)
            )
        }
    }
}

/**
 * Non-blocking Liquid Glass + Neumorphic partial overlay panel:
 * - Portrait: occupies bottom ~44% of screen
 * - Landscape: occupies side ~42% of screen
 * Never dims or blocks the visible video area.
 */
@Composable
fun PartialGlassOverlayPanel(
    visible: Boolean,
    title: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    headerAction: @Composable (RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (visible) {
        BackHandler(onBack = onDismiss)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        val primary = MaterialTheme.colorScheme.primary
        val panelWidth = (maxWidth * 0.43f).coerceIn(290.dp, 390.dp)
        val panelMaxHeight = (maxHeight * 0.45f).coerceAtLeast(250.dp)

        // Transparent tap-outside catcher so the video remains 100% bright & visible
        if (visible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        val shape = if (isLandscape) {
            RoundedCornerShape(topStart = 26.dp, bottomStart = 26.dp)
        } else {
            RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
        }

        val glassBg = Brush.linearGradient(
            listOf(
                Color(0xFF141E30).copy(alpha = 0.56f),
                Color(0xFF0A101D).copy(alpha = 0.44f)
            )
        )
        val glassBorder = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.36f),
                Color.White.copy(alpha = 0.10f),
                primary.copy(alpha = 0.28f)
            )
        )

        AnimatedVisibility(
            visible = visible,
            enter = if (isLandscape) {
                fadeIn() + slideInHorizontally { it }
            } else {
                fadeIn() + slideInVertically { it }
            },
            exit = if (isLandscape) {
                fadeOut() + slideOutHorizontally { it }
            } else {
                fadeOut() + slideOutVertically { it }
            },
            modifier = Modifier.align(if (isLandscape) Alignment.CenterEnd else Alignment.BottomCenter)
        ) {
            Column(
                modifier = (if (isLandscape) {
                    Modifier
                        .width(panelWidth)
                        .fillMaxHeight()
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = panelMaxHeight)
                })
                    .shadow(
                        elevation = 16.dp,
                        shape = shape,
                        ambientColor = primary.copy(alpha = 0.25f),
                        spotColor = Color.Black.copy(alpha = 0.40f)
                    )
                    .clip(shape)
                    .background(glassBg)
                    .border(1.dp, glassBorder, shape)
                    // Consume taps inside the panel so they don't bubble to dismiss catcher
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .then(if (isLandscape) Modifier.statusBarsPadding().navigationBarsPadding() else Modifier.navigationBarsPadding())
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                if (!isLandscape) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(38.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.36f))
                    )
                    Spacer(Modifier.height(8.dp))
                }

                // Compact glass header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        headerAction?.invoke(this)
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Close",
                            onClick = onDismiss,
                            size = 34.dp,
                            iconSize = 18.dp,
                            darkOverlay = true
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content
                )
            }
        }
    }
}
