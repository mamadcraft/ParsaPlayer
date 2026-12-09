package com.example.ui.player

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import com.example.data.model.AspectRatioMode
import com.example.data.model.SubtitleStyleConfig
import com.example.pip.FloatingPipService
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.LiquidGlassPill
import com.example.ui.components.NeumorphicIconOrb
import com.example.ui.components.SlimGlassSlider
import com.example.ui.components.SlimVideoSeekBar
import com.example.ui.i18n.LocalAppStrings
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DragGestureAxis {
    NONE,
    HORIZONTAL_SEEK,
    LEFT_BRIGHTNESS,
    RIGHT_VOLUME
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    videoUri: String,
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onUpdateSubtitleStyle: (SubtitleStyleConfig) -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val strings = LocalAppStrings.current
    val uiLayoutDirection = LocalLayoutDirection.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var showSubtitleSheet by remember { mutableStateOf(false) }
    var showAudioSpeedSheet by remember { mutableStateOf(false) }
    var showAiSheet by remember { mutableStateOf(false) }
    var showVolumeBar by remember { mutableStateOf(false) }
    var showPipPermissionDialog by remember { mutableStateOf(false) }
    var isEnteringPip by remember { mutableStateOf(false) }

    var activeDragAxis by remember { mutableStateOf(DragGestureAxis.NONE) }
    var dragPreviewSeekMs by remember { mutableLongStateOf(0L) }
    var dragDeltaSeekMs by remember { mutableLongStateOf(0L) }
    var dragStartVolume by remember { mutableIntStateOf(100) }
    var dragStartBrightness by remember { mutableIntStateOf(60) }
    var accumulatedDragX by remember { mutableFloatStateOf(0f) }
    var accumulatedDragY by remember { mutableFloatStateOf(0f) }
    var doubleTapFeedbackText by remember { mutableStateOf<String?>(null) }
    var containerSize by remember { mutableStateOf(IntSize(1, 1)) }
    var videoAspectRatio by remember { mutableFloatStateOf(16f / 9f) }

    fun launchFloatingPipNow() {
        val payload = viewModel.prepareForFloatingPip() ?: return
        if (payload.videoUri.isBlank()) return
        isEnteringPip = true
        val svcIntent = Intent(context, FloatingPipService::class.java).apply {
            action = FloatingPipService.ACTION_START
        }
        ContextCompat.startForegroundService(context, svcIntent)
        activity?.moveTaskToBack(true)
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(context)) {
            showPipPermissionDialog = false
            launchFloatingPipNow()
        }
    }

    val subtitlePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.loadExternalSubtitle(it) }
    }

    DisposableEffect(viewModel.exoPlayer) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val par = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                    videoAspectRatio = (videoSize.width * par) / videoSize.height.toFloat()
                }
            }
        }
        viewModel.exoPlayer.addListener(listener)
        onDispose { viewModel.exoPlayer.removeListener(listener) }
    }

    LaunchedEffect(videoUri) {
        context.stopService(Intent(context, FloatingPipService::class.java))
        viewModel.loadVideo(videoUri)
    }

    // Stop playback cleanly when navigating out of PlayerScreen or backgrounding app (unless entering PiP)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isEnteringPip = false
                    context.stopService(Intent(context, FloatingPipService::class.java))
                    viewModel.resumeFromFloatingPipIfAny(videoUri)
                }
                Lifecycle.Event.ON_STOP -> {
                    if (!isEnteringPip) {
                        viewModel.pauseAndPersistPlayback()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (!isEnteringPip && activity?.isChangingConfigurations != true) {
                viewModel.exitVideoSession()
            } else if (!isEnteringPip) {
                viewModel.pauseAndPersistPlayback()
            }
        }
    }

    // Auto-dismiss compact resume popup after 6 seconds
    LaunchedEffect(uiState.resumedFromMs) {
        if (uiState.resumedFromMs != null) {
            delay(6000L)
            viewModel.dismissResumePopup()
        }
    }

    LaunchedEffect(Unit) {
        val sysBrightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.6f)
        viewModel.setBrightnessPercent((sysBrightness * 100f).roundToInt().coerceIn(5, 100))
    }

    LaunchedEffect(uiState.brightnessPercent) {
        activity?.window?.let { win ->
            val lp = win.attributes
            lp.screenBrightness = (uiState.brightnessPercent / 100f).coerceIn(0.01f, 1.0f)
            win.attributes = lp
        }
    }

    DisposableEffect(activity) {
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            window?.let { win ->
                val lp = win.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                win.attributes = lp
            }
        }
    }

    LaunchedEffect(uiState.isControlsVisible, uiState.isPlaying, activeDragAxis) {
        if (uiState.isControlsVisible && uiState.isPlaying && activeDragAxis == DragGestureAxis.NONE &&
            !showSubtitleSheet && !showAudioSpeedSheet && !showAiSheet
        ) {
            delay(4200L)
            viewModel.setControlsVisible(false)
        }
    }

    LaunchedEffect(doubleTapFeedbackText) {
        if (doubleTapFeedbackText != null) {
            delay(850L)
            doubleTapFeedbackText = null
        }
    }

    BackHandler {
        if (uiState.isLocked) {
            viewModel.toggleLock()
        } else {
            viewModel.exitVideoSession()
            onBack()
        }
    }

    // Force physical LTR coordinate direction inside Player HUD for spatial transport, seekbar, and opposite-side gestures
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { containerSize = it }
                .pointerInput(uiState.isLocked, uiState.durationMs) {
                    detectTapGestures(
                        onTap = { viewModel.toggleControlsVisible() },
                        onDoubleTap = { offset ->
                            if (uiState.isLocked) return@detectTapGestures
                            val isRightSide = offset.x > containerSize.width / 2f
                            if (isRightSide) {
                                viewModel.seekBy(15_000L)
                                doubleTapFeedbackText = "+15s ⏩"
                            } else {
                                viewModel.seekBy(-15_000L)
                                doubleTapFeedbackText = "⏪ -15s"
                            }
                        },
                        onLongPress = {
                            if (!uiState.isLocked) viewModel.setLongPress2x(true)
                        },
                        onPress = {
                            tryAwaitRelease()
                            if (uiState.isLongPress2x) viewModel.setLongPress2x(false)
                        }
                    )
                }
                .pointerInput(uiState.isLocked, uiState.durationMs) {
                    if (uiState.isLocked) return@pointerInput
                    detectDragGestures(
                        onDragStart = {
                            activeDragAxis = DragGestureAxis.NONE
                            accumulatedDragX = 0f
                            accumulatedDragY = 0f
                            dragPreviewSeekMs = uiState.currentPositionMs
                            dragDeltaSeekMs = 0L
                            dragStartVolume = uiState.volumePercent
                            dragStartBrightness = uiState.brightnessPercent
                        },
                        onDragEnd = {
                            if (activeDragAxis == DragGestureAxis.HORIZONTAL_SEEK) {
                                viewModel.seekTo(dragPreviewSeekMs)
                            }
                            activeDragAxis = DragGestureAxis.NONE
                        },
                        onDragCancel = { activeDragAxis = DragGestureAxis.NONE },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accumulatedDragX += dragAmount.x
                            accumulatedDragY += dragAmount.y

                            if (activeDragAxis == DragGestureAxis.NONE) {
                                if (abs(accumulatedDragX) > 22f || abs(accumulatedDragY) > 22f) {
                                    activeDragAxis = if (abs(accumulatedDragX) > abs(accumulatedDragY)) {
                                        DragGestureAxis.HORIZONTAL_SEEK
                                    } else {
                                        if (change.position.x < containerSize.width / 2f) {
                                            DragGestureAxis.LEFT_BRIGHTNESS
                                        } else {
                                            DragGestureAxis.RIGHT_VOLUME
                                        }
                                    }
                                }
                            }

                            when (activeDragAxis) {
                                DragGestureAxis.HORIZONTAL_SEEK -> {
                                    val widthPx = containerSize.width.coerceAtLeast(1).toFloat()
                                    val deltaMs = ((accumulatedDragX / widthPx) * 90_000f).toLong()
                                    val target = (uiState.currentPositionMs + deltaMs)
                                        .coerceIn(0L, uiState.durationMs.coerceAtLeast(0L))
                                    dragDeltaSeekMs = target - uiState.currentPositionMs
                                    dragPreviewSeekMs = target
                                }
                                DragGestureAxis.RIGHT_VOLUME -> {
                                    val heightPx = containerSize.height.coerceAtLeast(1).toFloat()
                                    val deltaPct = ((-accumulatedDragY / (heightPx * 0.65f)) * 200f).roundToInt()
                                    viewModel.setVolumePercent(dragStartVolume + deltaPct)
                                }
                                DragGestureAxis.LEFT_BRIGHTNESS -> {
                                    val heightPx = containerSize.height.coerceAtLeast(1).toFloat()
                                    val deltaPct = ((-accumulatedDragY / (heightPx * 0.65f)) * 100f).roundToInt()
                                    viewModel.setBrightnessPercent(dragStartBrightness + deltaPct)
                                }
                                DragGestureAxis.NONE -> Unit
                            }
                        }
                    )
                }
        ) {
            // 1. Video Surface
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                val surfaceModifier = when (uiState.aspectRatioMode) {
                    AspectRatioMode.FIT -> Modifier
                        .fillMaxSize()
                        .aspectRatio(videoAspectRatio.coerceIn(0.2f, 4f), matchHeightConstraintsFirst = maxWidth / maxHeight > videoAspectRatio)
                    AspectRatioMode.FILL -> {
                        val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else 16f / 9f
                        if (containerRatio > videoAspectRatio) {
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(videoAspectRatio.coerceIn(0.2f, 4f), matchHeightConstraintsFirst = false)
                        } else {
                            Modifier
                                .fillMaxHeight()
                                .aspectRatio(videoAspectRatio.coerceIn(0.2f, 4f), matchHeightConstraintsFirst = true)
                        }
                    }
                    AspectRatioMode.STRETCH -> Modifier.fillMaxSize()
                    AspectRatioMode.RATIO_16_9 -> Modifier
                        .fillMaxSize()
                        .aspectRatio(16f / 9f, matchHeightConstraintsFirst = maxWidth / maxHeight > (16f / 9f))
                    AspectRatioMode.RATIO_4_3 -> Modifier
                        .fillMaxSize()
                        .aspectRatio(4f / 3f, matchHeightConstraintsFirst = maxWidth / maxHeight > (4f / 3f))
                }

                PlayerSurface(
                    player = viewModel.exoPlayer,
                    surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                    modifier = surfaceModifier
                )
            }

            val anyPanelOpen = showSubtitleSheet || showAudioSpeedSheet || showAiSheet
            val controlsShownOnScreen = uiState.isControlsVisible && !uiState.isLocked && !anyPanelOpen

            // 2. Subtitles (inherit user's language LayoutDirection for clean RTL/LTR punctuation)
            CompositionLocalProvider(LocalLayoutDirection provides uiLayoutDirection) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(
                            bottom = if (controlsShownOnScreen) {
                                maxOf(144f, settings.subtitleStyle.bottomPaddingDp).dp
                            } else {
                                settings.subtitleStyle.bottomPaddingDp.dp
                            }
                        )
                ) {
                    MultiLayerSubtitleOverlay(
                        layers = uiState.renderedSubtitleLayers,
                        style = settings.subtitleStyle
                    )
                }
            }

            // 3. Opposite-Side Vertical HUDs (Physical Left/Right guaranteed even in Force RTL)
            OppositeSideVerticalHud(
                visible = activeDragAxis == DragGestureAxis.LEFT_BRIGHTNESS,
                isVolume = false,
                percent = uiState.brightnessPercent,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 28.dp)
            )

            OppositeSideVerticalHud(
                visible = activeDragAxis == DragGestureAxis.RIGHT_VOLUME,
                isVolume = true,
                percent = uiState.volumePercent,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 28.dp)
            )

            // 4. Horizontal Seek Preview
            HorizontalSeekPreviewHud(
                visible = activeDragAxis == DragGestureAxis.HORIZONTAL_SEEK,
                targetMs = dragPreviewSeekMs,
                deltaMs = dragDeltaSeekMs,
                durationMs = uiState.durationMs,
                modifier = Modifier.align(Alignment.Center)
            )

            // 5. Long-press 2x badge (subtle translucent glass positioned safely below top bar)
            AnimatedVisibility(
                visible = uiState.isLongPress2x,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(
                        WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                            .union(WindowInsets.statusBars)
                    )
                    .padding(top = if (controlsShownOnScreen) 74.dp else 18.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0x4D090F1D))
                        .border(1.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = strings.speed2xBadge,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = Color.White.copy(alpha = 0.9f),
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // 6. Double-tap feedback
            AnimatedVisibility(
                visible = doubleTapFeedbackText != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = 110.dp)
            ) {
                LiquidGlassCard(
                    cornerRadius = 99.dp,
                    elevation = 8.dp,
                    translucentDarkOverlay = true
                ) {
                    Text(
                        text = doubleTapFeedbackText.orEmpty(),
                        style = MaterialTheme.typography.titleMedium.copy(color = Color.White),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    )
                }
            }

            // 7. Buffering & AI Loading
            if (uiState.isBuffering && !uiState.isAiPausedForLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            CompositionLocalProvider(LocalLayoutDirection provides uiLayoutDirection) {
                AiChunkLoadingOverlay(
                    visible = uiState.isAiPausedForLoading,
                    statusText = uiState.aiLoadingStatus,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp)
                )

                // Compact Dismissible Resume Popup
                ResumePlaybackToast(
                    resumedFromMs = uiState.resumedFromMs,
                    onStartOver = viewModel::restartFromBeginning,
                    onDismiss = viewModel::dismissResumePopup,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(
                            WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                                .union(WindowInsets.statusBars)
                        )
                        .padding(top = 66.dp)
                )
            }

            // 8. Lock Mode Pill
            AnimatedVisibility(
                visible = uiState.isLocked && uiState.isControlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 28.dp)
            ) {
                LiquidGlassPill(
                    text = strings.unlockHint,
                    icon = Icons.Rounded.LockOpen,
                    onClick = { viewModel.toggleLock() },
                    darkOverlay = true,
                    modifier = Modifier.testTag("unlock_player_button")
                )
            }

            // 9. Full Player Controls (hidden gracefully when partial panels are open so video stays unobstructed)
            val topCutoutInsets = WindowInsets.displayCutout
                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                .union(WindowInsets.statusBars)
            val bottomCutoutInsets = WindowInsets.navigationBars
                .union(WindowInsets.displayCutout.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))

            AnimatedVisibility(
                visible = controlsShownOnScreen,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val isCompactTopBar = maxWidth < 560.dp

                    val triggerRotate: () -> Unit = {
                        activity?.let { act ->
                            val isLandscape = act.resources.configuration.orientation ==
                                android.content.res.Configuration.ORIENTATION_LANDSCAPE
                            act.requestedOrientation = if (isLandscape) {
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }
                        }
                    }

                    val triggerPip: () -> Unit = {
                        if (Settings.canDrawOverlays(context)) {
                            launchFloatingPipNow()
                        } else {
                            showPipPermissionDialog = true
                        }
                    }

                    // Top Translucent Glass Bar (padded cleanly away from display cutout / hole punch)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(listOf(Color(0x7005080F), Color.Transparent))
                            )
                            .windowInsetsPadding(topCutoutInsets)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NeumorphicIconOrb(
                                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = strings.back,
                                onClick = {
                                    viewModel.exitVideoSession()
                                    onBack()
                                },
                                size = 40.dp,
                                iconSize = 20.dp,
                                darkOverlay = true,
                                modifier = Modifier
                                    .requiredSize(40.dp)
                                    .testTag("player_back_button")
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 4.dp)
                            ) {
                                Text(
                                    text = uiState.videoTitle,
                                    style = MaterialTheme.typography.titleMedium.copy(color = Color.White),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (uiState.isAiTranscribeActive) {
                                    Text(
                                        text = strings.transcribeActive,
                                        style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.primary),
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LiquidGlassPill(
                                text = "AI",
                                icon = Icons.Rounded.AutoAwesome,
                                onClick = { showAiSheet = true },
                                isActive = uiState.isAiTranscribeActive,
                                darkOverlay = true,
                                modifier = Modifier.testTag("open_ai_sheet_button")
                            )
                            if (!isCompactTopBar) {
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.PictureInPictureAlt,
                                    contentDescription = strings.pipButtonLabel,
                                    onClick = triggerPip,
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(38.dp).testTag("pip_mode_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.Subtitles,
                                    contentDescription = strings.subtitlesHeader,
                                    onClick = { showSubtitleSheet = true },
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(38.dp).testTag("open_subtitles_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.Audiotrack,
                                    contentDescription = strings.audioTracks,
                                    onClick = { showAudioSpeedSheet = true },
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(38.dp).testTag("open_audio_sheet_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.AspectRatio,
                                    contentDescription = strings.aspectFit,
                                    onClick = { viewModel.cycleAspectRatio() },
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(38.dp).testTag("aspect_ratio_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.ScreenRotation,
                                    contentDescription = "Rotate",
                                    onClick = triggerRotate,
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(38.dp).testTag("rotate_screen_button")
                                )
                            }
                            NeumorphicIconOrb(
                                icon = Icons.Rounded.Lock,
                                contentDescription = strings.lockScreen,
                                onClick = { viewModel.toggleLock() },
                                size = 40.dp,
                                iconSize = 19.dp,
                                darkOverlay = true,
                                modifier = Modifier
                                    .requiredSize(40.dp)
                                    .testTag("lock_player_button")
                            )
                        }
                    }

                    // Aspect badge if changed
                    if (uiState.aspectRatioMode != AspectRatioMode.FIT) {
                        val aspectLabel = when (uiState.aspectRatioMode) {
                            AspectRatioMode.FIT -> strings.aspectFit
                            AspectRatioMode.FILL -> strings.aspectFill
                            AspectRatioMode.STRETCH -> strings.aspectStretch
                            AspectRatioMode.RATIO_16_9 -> "16:9"
                            AspectRatioMode.RATIO_4_3 -> "4:3"
                        }
                        LiquidGlassCard(
                            cornerRadius = 99.dp,
                            elevation = 6.dp,
                            translucentDarkOverlay = true,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .windowInsetsPadding(topCutoutInsets)
                                .padding(top = 64.dp)
                        ) {
                            Text(
                                text = aspectLabel,
                                style = MaterialTheme.typography.labelSmall.copy(color = Color.White),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // Center Neumorphic Transport Controls (Always LTR physical layout, translucent glass play/pause)
                    if (!uiState.isAiPausedForLoading) {
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(28.dp)
                        ) {
                            NeumorphicIconOrb(
                                icon = Icons.Rounded.FastRewind,
                                contentDescription = "-15s",
                                onClick = { viewModel.seekBy(-15_000L) },
                                size = 54.dp,
                                iconSize = 26.dp,
                                darkOverlay = true,
                                modifier = Modifier.testTag("rewind_15s_button")
                            )

                            NeumorphicIconOrb(
                                icon = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (uiState.isPlaying) "Pause" else strings.play,
                                onClick = { viewModel.togglePlayPause() },
                                size = 70.dp,
                                iconSize = 36.dp,
                                isActive = false,
                                darkOverlay = true,
                                modifier = Modifier.testTag("play_pause_button")
                            )

                            NeumorphicIconOrb(
                                icon = Icons.Rounded.FastForward,
                                contentDescription = "+15s",
                                onClick = { viewModel.seekBy(15_000L) },
                                size = 54.dp,
                                iconSize = 26.dp,
                                darkOverlay = true,
                                modifier = Modifier.testTag("forward_15s_button")
                            )
                        }
                    }

                    // Bottom Translucent Glass Control Deck
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(listOf(Color.Transparent, Color(0x8A05080F)))
                            )
                            .windowInsetsPadding(bottomCutoutInsets)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AnimatedVisibility(visible = showVolumeBar) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0x52121B2E))
                                    .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                IconButton(
                                    onClick = { viewModel.toggleMute() },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isMuted || uiState.volumePercent == 0) {
                                            Icons.AutoMirrored.Rounded.VolumeOff
                                        } else {
                                            Icons.AutoMirrored.Rounded.VolumeUp
                                        },
                                        contentDescription = strings.volumeBoostLabel,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                SlimGlassSlider(
                                    value = uiState.volumePercent.toFloat(),
                                    onValueChange = { viewModel.setVolumePercent(it.toInt()) },
                                    valueRange = 0f..200f,
                                    activeColor = if (uiState.volumePercent > 100) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${uiState.volumePercent}%",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = if (uiState.volumePercent > 100) Color(0xFFFBBF24) else Color.White
                                    ),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = formatTime(uiState.currentPositionMs),
                                style = MaterialTheme.typography.labelSmall.copy(color = Color.White),
                                maxLines = 1,
                                softWrap = false
                            )

                            SlimVideoSeekBar(
                                valueMs = uiState.currentPositionMs,
                                durationMs = uiState.durationMs,
                                bufferedMs = uiState.bufferedPositionMs,
                                onSeek = { viewModel.seekTo(it) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("player_seek_slider")
                            )

                            Text(
                                text = formatTime(uiState.durationMs),
                                style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFCBD5E1)),
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LiquidGlassPill(
                                text = "${uiState.volumePercent}%",
                                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                                onClick = { showVolumeBar = !showVolumeBar },
                                isActive = showVolumeBar,
                                darkOverlay = true
                            )

                            val speedPresets = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                            val speedText = if (uiState.playbackSpeed % 1.0f == 0f) {
                                "${uiState.playbackSpeed.toInt()}.0x"
                            } else {
                                "${String.format("%.2f", uiState.playbackSpeed).trimEnd('0').trimEnd('.')}x"
                            }
                            LiquidGlassPill(
                                text = speedText,
                                icon = Icons.Rounded.Speed,
                                onClick = {
                                    val curIdx = speedPresets.indexOfFirst { abs(it - uiState.playbackSpeed) < 0.05f }
                                    val nextSpeed = if (curIdx >= 0) {
                                        speedPresets[(curIdx + 1) % speedPresets.size]
                                    } else {
                                        speedPresets.firstOrNull { it > uiState.playbackSpeed } ?: 1.0f
                                    }
                                    viewModel.setPlaybackSpeed(nextSpeed)
                                },
                                isActive = abs(uiState.playbackSpeed - 1.0f) >= 0.05f,
                                darkOverlay = true,
                                modifier = Modifier.testTag("speed_cycle_button")
                            )

                            if (isCompactTopBar) {
                                LiquidGlassPill(
                                    text = strings.subtitlesHeader,
                                    icon = Icons.Rounded.Subtitles,
                                    onClick = { showSubtitleSheet = true },
                                    isActive = uiState.enabledSubtitleLayers.isNotEmpty(),
                                    darkOverlay = true,
                                    modifier = Modifier.testTag("open_subtitles_button")
                                )
                                LiquidGlassPill(
                                    text = strings.audioTracks,
                                    icon = Icons.Rounded.Audiotrack,
                                    onClick = { showAudioSpeedSheet = true },
                                    darkOverlay = true,
                                    modifier = Modifier.testTag("open_audio_sheet_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.PictureInPictureAlt,
                                    contentDescription = strings.pipButtonLabel,
                                    onClick = triggerPip,
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(36.dp).testTag("pip_mode_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.AspectRatio,
                                    contentDescription = strings.aspectFit,
                                    onClick = { viewModel.cycleAspectRatio() },
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(36.dp).testTag("aspect_ratio_button")
                                )
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.ScreenRotation,
                                    contentDescription = "Rotate",
                                    onClick = triggerRotate,
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    darkOverlay = true,
                                    modifier = Modifier.requiredSize(36.dp).testTag("rotate_screen_button")
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Non-blocking Translucent Glass Partial Panels & Notice Popup
    CompositionLocalProvider(LocalLayoutDirection provides uiLayoutDirection) {
        SubtitleSettingsSheet(
            visible = showSubtitleSheet,
            uiState = uiState,
            subtitleStyle = settings.subtitleStyle,
            onDismiss = { showSubtitleSheet = false },
            onToggleLayer = viewModel::toggleSubtitleLayer,
            onMoveLayer = viewModel::moveSubtitleLayer,
            onClearLayers = viewModel::clearSubtitleLayers,
            onSelectEmbeddedTrack = viewModel::selectEmbeddedSubtitleTrack,
            onPickExternalSubtitle = { subtitlePickerLauncher.launch(arrayOf("*/*")) },
            onClearAiCache = { viewModel.clearAiSubtitleCache(restartTranscribe = true) },
            onDownloadSrt = viewModel::downloadSessionSubtitles,
            onUpdateStyle = onUpdateSubtitleStyle,
            onNudgeOffsetMs = viewModel::nudgeSubtitleOffset,
            onResetOffset = viewModel::resetSubtitleOffset,
            onTapSyncSawSub = viewModel::markTapSyncSawSubtitle,
            onTapSyncHeardSpeech = viewModel::markTapSyncHeardSpeech
        )

        AudioAndSpeedSheet(
            visible = showAudioSpeedSheet,
            uiState = uiState,
            onDismiss = { showAudioSpeedSheet = false },
            onVolumePercentChange = viewModel::setVolumePercent,
            onToggleMute = viewModel::toggleMute,
            onSelectAudioTrack = viewModel::selectAudioTrack,
            onSpeedChange = viewModel::setPlaybackSpeed
        )

        AiControlsSheet(
            visible = showAiSheet,
            uiState = uiState,
            settings = settings,
            onDismiss = { showAiSheet = false },
            onToggleTranscribe = viewModel::toggleAiTranscribe,
            onToggleDirectTranslate = viewModel::toggleDirectTranslateTranscribe,
            onTranslateColloquial = { lang -> viewModel.translateTranscriptColloquial(lang) },
            onDownloadSrt = viewModel::downloadSessionSubtitles,
            onOpenSettings = onOpenSettings
        )

        if (showPipPermissionDialog) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                LiquidGlassCard(
                    cornerRadius = 24.dp,
                    elevation = 16.dp,
                    translucentDarkOverlay = true,
                    modifier = Modifier.widthIn(max = 400.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.PictureInPictureAlt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = strings.pipPermissionTitle,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }
                        Text(
                            text = strings.pipPermissionBody,
                            style = MaterialTheme.typography.bodyMedium.copy(color = Color(0xFFE2E8F0))
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LiquidGlassPill(
                                text = strings.cancel,
                                onClick = { showPipPermissionDialog = false },
                                darkOverlay = true
                            )
                            Box(Modifier.size(8.dp))
                            LiquidGlassPill(
                                text = strings.grantOverlayPermission,
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    overlayPermissionLauncher.launch(intent)
                                },
                                isActive = true,
                                darkOverlay = true
                            )
                        }
                    }
                }
            }
        }

        val activeError = uiState.aiErrorMessage ?: uiState.playerError ?: uiState.downloadFeedbackMessage
        if (activeError != null) {
            val isErrorNotice = uiState.aiErrorMessage != null || uiState.playerError != null
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                LiquidGlassCard(
                    cornerRadius = 24.dp,
                    elevation = 16.dp,
                    translucentDarkOverlay = true,
                    modifier = Modifier.widthIn(max = 420.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                if (isErrorNotice) Icons.Rounded.WarningAmber else Icons.Rounded.Subtitles,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = strings.attention,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }

                        Text(
                            text = activeError,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFFE2E8F0)
                            )
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (uiState.aiErrorMessage != null) {
                                LiquidGlassPill(
                                    text = strings.goToSettings,
                                    onClick = {
                                        viewModel.clearAiError()
                                        onOpenSettings()
                                    },
                                    darkOverlay = true
                                )
                                Box(Modifier.size(8.dp))
                            }
                            LiquidGlassPill(
                                text = strings.ok,
                                onClick = {
                                    viewModel.clearAiError()
                                    viewModel.clearDownloadFeedback()
                                },
                                isActive = true,
                                darkOverlay = true
                            )
                        }
                    }
                }
            }
        }
    }
}
