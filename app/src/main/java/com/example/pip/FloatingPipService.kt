package com.example.pip

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import com.example.MainActivity
import com.example.R
import com.example.data.local.ParsaDatabase
import com.example.data.local.RecentVideoRepository
import com.example.data.model.SubtitleSourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class FloatingPipService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var videoRepo: RecentVideoRepository

    private var overlayRoot: FrameLayout? = null
    private var videoSurface: SurfaceView? = null
    private var subtitleView: TextView? = null
    private var controlsOverlay: FrameLayout? = null
    private var playPauseBtn: ImageView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var exoPlayer: ExoPlayer? = null
    private var activeData: PipPlaybackData? = null
    private var videoAspectRatio: Float = 16f / 9f
    private var embeddedCueText: String = ""
    private var tickerJob: Job? = null
    private var autoHideJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        videoRepo = RecentVideoRepository(ParsaDatabase.getInstance(applicationContext).recentVideoDao())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            saveCurrentProgressAsync()
            stopSelf()
            return START_NOT_STICKY
        }

        val data = PipPlaybackBridge.pendingLaunch ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        PipPlaybackBridge.pendingLaunch = null
        activeData = data

        startForegroundNotification(data.videoTitle)
        setupPlayerAndOverlay(data)
        return START_NOT_STICKY
    }

    private fun startForegroundNotification(title: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Floating PiP Player",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FloatingPipService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            101,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pip_play)
            .setContentTitle(title.ifBlank { "ParsaPlayer" })
            .setContentText("Floating PiP")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(contentPending)
            .addAction(R.drawable.ic_pip_close, "Close", stopPending)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPlayerAndOverlay(data: PipPlaybackData) {
        teardownOverlayAndPlayer()

        val dm = resources.displayMetrics
        val minSizeW = 176.dp()
        val maxSizeW = (dm.widthPixels * 0.94f).roundToInt().coerceAtLeast(minSizeW + 40)
        val minSizeH = 104.dp()
        val maxSizeH = (dm.heightPixels * 0.78f).roundToInt().coerceAtLeast(minSizeH + 40)

        val initW = (minOf(dm.widthPixels, dm.heightPixels) * 0.72f).roundToInt()
            .coerceIn(220.dp(), minOf(350.dp(), maxSizeW))
        val initH = (initW * 9f / 16f).roundToInt()
            .coerceIn(130.dp(), minOf(240.dp(), maxSizeH))

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            initW,
            initH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - initW) / 2
            y = 96.dp()
        }
        layoutParams = params

        val root = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18.dp().toFloat()
                setColor(Color.parseColor("#EE080D18"))
                setStroke(1.5f.dp(), Color.parseColor("#59FFFFFF"))
            }
            clipToOutline = true
        }
        overlayRoot = root

        val surface = SurfaceView(this)
        videoSurface = surface
        root.addView(
            surface,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        val style = data.subtitleStyle
        val subText = TextView(this).apply {
            gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_LOCALE
            setTextColor(style.textColorArgb)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (style.fontSizeSp * 0.66f).coerceIn(11f, 19f))
            setPadding(8.dp(), 3.dp(), 8.dp(), 3.dp())
            setShadowLayer(4f, 0f, 1f, style.strokeColorArgb)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8.dp().toFloat()
                val alphaByte = (style.backgroundOpacity.coerceIn(0f, 0.85f) * 255f).roundToInt()
                setColor(Color.argb(alphaByte, 0, 0, 0))
            }
            visibility = View.GONE
        }
        subtitleView = subText
        root.addView(
            subText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                marginStart = 12.dp()
                marginEnd = 12.dp()
                bottomMargin = 10.dp()
            }
        )

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#6B040812"))
            visibility = View.VISIBLE
        }
        controlsOverlay = scrim

        // Top row: Title + Expand + Close
        val topBar = LinearLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(10.dp(), 6.dp(), 6.dp(), 6.dp())
        }
        val titleTv = TextView(this).apply {
            text = data.videoTitle
            textDirection = View.TEXT_DIRECTION_LOCALE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        topBar.addView(
            titleTv,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val expandBtn = createIconButton(R.drawable.ic_pip_expand, 28.dp()) {
            expandBackToApp()
        }
        val closeBtn = createIconButton(R.drawable.ic_pip_close, 28.dp()) {
            saveCurrentProgressAsync()
            stopSelf()
        }
        topBar.addView(expandBtn, LinearLayout.LayoutParams(28.dp(), 28.dp()).apply { marginEnd = 4.dp() })
        topBar.addView(closeBtn, LinearLayout.LayoutParams(28.dp(), 28.dp()))

        scrim.addView(
            topBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // Center transport row: -15s (left), Play/Pause (center), +15s (right)
        val centerRow = LinearLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val rewindBtn = createIconButton(R.drawable.ic_pip_rewind, 34.dp()) {
            exoPlayer?.let { p ->
                p.seekTo((p.currentPosition - 15_000L).coerceAtLeast(0L))
            }
            scheduleAutoHideControls()
        }
        val playBtn = createIconButton(R.drawable.ic_pip_pause, 42.dp()) {
            exoPlayer?.let { p ->
                if (p.isPlaying) {
                    p.pause()
                } else {
                    if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                    p.play()
                }
            }
            scheduleAutoHideControls()
        }
        playPauseBtn = playBtn
        val forwardBtn = createIconButton(R.drawable.ic_pip_forward, 34.dp()) {
            exoPlayer?.let { p ->
                val dur = p.duration.coerceAtLeast(0L)
                val next = p.currentPosition + 15_000L
                p.seekTo(if (dur > 0L) next.coerceAtMost(dur) else next)
            }
            scheduleAutoHideControls()
        }

        centerRow.addView(rewindBtn, LinearLayout.LayoutParams(34.dp(), 34.dp()).apply { marginEnd = 12.dp() })
        centerRow.addView(playBtn, LinearLayout.LayoutParams(42.dp(), 42.dp()))
        centerRow.addView(forwardBtn, LinearLayout.LayoutParams(34.dp(), 34.dp()).apply { marginStart = 12.dp() })

        scrim.addView(
            centerRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        root.addView(
            scrim,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Always visible subtle bottom-right resize corner handle
        val resizeHandle = ImageView(this).apply {
            setImageResource(R.drawable.ic_pip_resize)
            setPadding(6.dp(), 6.dp(), 4.dp(), 4.dp())
            alpha = 0.85f
        }
        var resizeStartW = initW
        var resizeStartH = initH
        var resizeDownX = 0f
        var resizeDownY = 0f
        resizeHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeStartW = params.width
                    resizeStartH = params.height
                    resizeDownX = event.rawX
                    resizeDownY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dw = (event.rawX - resizeDownX).roundToInt()
                    val dh = (event.rawY - resizeDownY).roundToInt()
                    params.width = (resizeStartW + dw).coerceIn(minSizeW, maxSizeW)
                    params.height = (resizeStartH + dh).coerceIn(minSizeH, maxSizeH)
                    runCatching { windowManager.updateViewLayout(root, params) }
                    updateSurfaceLayout(root.width, root.height)
                    true
                }
                else -> false
            }
        }
        root.addView(
            resizeHandle,
            FrameLayout.LayoutParams(28.dp(), 28.dp(), Gravity.BOTTOM or Gravity.END)
        )

        root.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            updateSurfaceLayout(right - left, bottom - top)
        }

        // Pinch resize + Drag move + Tap toggle controls
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                params.width = (params.width * factor).roundToInt().coerceIn(minSizeW, maxSizeW)
                params.height = (params.height * factor).roundToInt().coerceIn(minSizeH, maxSizeH)
                runCatching { windowManager.updateViewLayout(root, params) }
                updateSurfaceLayout(root.width, root.height)
                return true
            }
        })

        var dragStartX = 0
        var dragStartY = 0
        var touchDownX = 0f
        var touchDownY = 0f
        var moved = false

        root.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (scaleDetector.isInProgress) {
                moved = true
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = params.x
                    dragStartY = params.y
                    touchDownX = event.rawX
                    touchDownY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchDownX).roundToInt()
                    val dy = (event.rawY - touchDownY).roundToInt()
                    if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) {
                        moved = true
                    }
                    if (moved) {
                        params.x = (dragStartX + dx).coerceIn(0, (dm.widthPixels - params.width).coerceAtLeast(0))
                        params.y = (dragStartY + dy).coerceIn(0, (dm.heightPixels - params.height).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleControlsVisibility()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(root, params)

        // Initialize ExoPlayer
        val renderersFactory = DefaultRenderersFactory(applicationContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)

        val player = ExoPlayer.Builder(applicationContext, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        exoPlayer = player

        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val par = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                    videoAspectRatio = (videoSize.width * par) / videoSize.height.toFloat()
                    updateSurfaceLayout(root.width, root.height)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playPauseBtn?.setImageResource(
                    if (isPlaying) R.drawable.ic_pip_pause else R.drawable.ic_pip_play
                )
                if (isPlaying) {
                    scheduleAutoHideControls()
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                embeddedCueText = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
            }
        })

        player.setVideoSurfaceView(surface)
        player.setMediaItem(MediaItem.fromUri(Uri.parse(data.videoUri)))
        player.prepare()
        if (data.positionMs > 0L) {
            player.seekTo(data.positionMs)
        }
        player.setPlaybackSpeed(data.playbackSpeed.coerceIn(0.25f, 3.0f))
        player.playWhenReady = true

        startSubtitleAndProgressTicker()
        scheduleAutoHideControls()
    }

    private fun updateSurfaceLayout(containerW: Int, containerH: Int) {
        val surface = videoSurface ?: return
        if (containerW <= 0 || containerH <= 0) return

        val ratio = videoAspectRatio.coerceIn(0.25f, 4f)
        val containerRatio = containerW.toFloat() / containerH.toFloat()
        val (targetW, targetH) = if (containerRatio > ratio) {
            (containerH * ratio).roundToInt() to containerH
        } else {
            containerW to (containerW / ratio).roundToInt()
        }

        val lp = surface.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW
            lp.height = targetH
            lp.gravity = Gravity.CENTER
            surface.layoutParams = lp
        }
    }

    private fun createIconButton(drawableRes: Int, sizePx: Int, onClick: () -> Unit): ImageView {
        return ImageView(this).apply {
            setImageResource(drawableRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (sizePx * 0.22f).roundToInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#661E293B"))
                setStroke(1.dp(), Color.parseColor("#4DFFFFFF"))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun toggleControlsVisibility() {
        val scrim = controlsOverlay ?: return
        if (scrim.visibility == View.VISIBLE) {
            scrim.visibility = View.GONE
            autoHideJob?.cancel()
        } else {
            scrim.visibility = View.VISIBLE
            scheduleAutoHideControls()
        }
    }

    private fun scheduleAutoHideControls() {
        autoHideJob?.cancel()
        autoHideJob = serviceScope.launch {
            delay(3200L)
            if (exoPlayer?.isPlaying == true) {
                controlsOverlay?.visibility = View.GONE
            }
        }
    }

    private fun startSubtitleAndProgressTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            var tick = 0
            while (isActive) {
                val player = exoPlayer
                val data = activeData
                val tv = subtitleView
                if (player != null && data != null && tv != null) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val activeText = when (data.subtitleSource) {
                        SubtitleSourceType.OFF -> ""
                        SubtitleSourceType.EMBEDDED -> {
                            val effective = pos - data.subtitleOffsetMs
                            data.subtitleCues.lastOrNull { effective in it.startMs..it.endMs }?.text
                                ?: embeddedCueText
                        }
                        SubtitleSourceType.EXTERNAL,
                        SubtitleSourceType.AI_TRANSCRIBED,
                        SubtitleSourceType.AI_TRANSLATED -> {
                            val effective = pos - data.subtitleOffsetMs
                            data.subtitleCues.lastOrNull { effective in it.startMs..it.endMs }?.text.orEmpty()
                        }
                    }

                    if (activeText.isBlank()) {
                        if (tv.visibility != View.GONE) tv.visibility = View.GONE
                    } else {
                        if (tv.text.toString() != activeText) tv.text = activeText
                        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
                    }

                    tick++
                    if (tick % 8 == 0 && player.duration > 0L) {
                        val dur = player.duration
                        launch(Dispatchers.IO) {
                            videoRepo.updateProgress(data.videoUri, pos, dur)
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    private fun expandBackToApp() {
        val data = activeData
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val dur = exoPlayer?.duration?.coerceAtLeast(0L) ?: 0L
        if (data != null) {
            PipPlaybackBridge.setReturnPosition(data.videoUri, pos)
            if (dur > 0L) {
                serviceScope.launch(Dispatchers.IO) {
                    videoRepo.updateProgress(data.videoUri, pos, dur)
                }
            }
            val openIntent = Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(Uri.parse(data.videoUri), "video/*")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(openIntent)
        }
        stopSelf()
    }

    private fun saveCurrentProgressAsync() {
        val data = activeData ?: return
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: return
        val dur = exoPlayer?.duration?.coerceAtLeast(0L) ?: return
        if (dur > 0L) {
            serviceScope.launch(Dispatchers.IO) {
                videoRepo.updateProgress(data.videoUri, pos, dur)
            }
        }
    }

    private fun teardownOverlayAndPlayer() {
        tickerJob?.cancel()
        autoHideJob?.cancel()
        overlayRoot?.let { root ->
            runCatching { windowManager.removeViewImmediate(root) }
        }
        overlayRoot = null
        videoSurface = null
        subtitleView = null
        controlsOverlay = null
        playPauseBtn = null
        exoPlayer?.release()
        exoPlayer = null
    }

    override fun onDestroy() {
        saveCurrentProgressAsync()
        teardownOverlayAndPlayer()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).roundToInt()
    private fun Float.dp(): Int = (this * resources.displayMetrics.density).roundToInt()

    companion object {
        const val ACTION_START = "com.example.pip.ACTION_START"
        const val ACTION_STOP = "com.example.pip.ACTION_STOP"
        private const val CHANNEL_ID = "parsa_pip_channel"
        private const val NOTIF_ID = 4091
    }
}
