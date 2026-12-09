package com.example.ui.player

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.example.data.ai.AiConcurrencyScheduler
import com.example.data.ai.AiExecutionMeta
import com.example.data.ai.AudioChunkExtractor
import com.example.data.ai.EngineRateTracker
import com.example.data.ai.EngineSlot
import com.example.data.ai.GeminiFailoverClient
import com.example.data.ai.PoolTelemetry
import com.example.data.ai.SlotAcquireResult
import com.example.data.local.ParsaDatabase
import com.example.data.local.RecentVideoRepository
import com.example.data.local.SettingsRepository
import com.example.data.model.AppSettings
import com.example.data.model.AspectRatioMode
import com.example.data.model.EmbeddedTrackOption
import com.example.data.model.RenderedSubtitleLayer
import com.example.data.model.SubtitleCue
import com.example.data.model.SubtitleLayerType
import com.example.data.model.SubtitleSourceType
import com.example.data.subtitle.SubtitleExporter
import com.example.data.subtitle.SubtitleParser
import com.example.pip.PipPlaybackBridge
import com.example.pip.PipPlaybackData
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.stringsFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class TimedEmbeddedCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class PlayerUiState(
    val videoUri: String = "",
    val videoTitle: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val resumedFromMs: Long? = null,
    val playbackSpeed: Float = 1.0f,
    val isLongPress2x: Boolean = false,
    val volumePercent: Int = 100,
    val isMuted: Boolean = false,
    val brightnessPercent: Int = 60,
    val aspectRatioMode: AspectRatioMode = AspectRatioMode.FIT,
    val isLocked: Boolean = false,
    val isControlsVisible: Boolean = true,
    val playerError: String? = null,
    val audioTracks: List<EmbeddedTrackOption> = emptyList(),
    val embeddedSubtitleTracks: List<EmbeddedTrackOption> = emptyList(),
    val enabledSubtitleLayers: List<SubtitleLayerType> = emptyList(),
    val externalSubTitleName: String? = null,
    val externalCues: List<SubtitleCue> = emptyList(),
    val aiTranscribedCues: List<SubtitleCue> = emptyList(),
    val aiTranslatedCues: List<SubtitleCue> = emptyList(),
    val renderedSubtitleLayers: List<RenderedSubtitleLayer> = emptyList(),
    val subtitleOffsetMs: Long = 0L,
    val tapSyncSawMs: Long? = null,
    val tapSyncHeardMs: Long? = null,
    val tapSyncMessage: String? = null,
    val isAiTranscribeActive: Boolean = false,
    val isDirectTranslateTranscribe: Boolean = false,
    val isAiPausedForLoading: Boolean = false,
    val aiLoadingStatus: String? = null,
    val aiLastMeta: AiExecutionMeta? = null,
    val aiErrorMessage: String? = null,
    val isTranslatingSubtitles: Boolean = false,
    val aiSessionPoolTelemetry: PoolTelemetry = PoolTelemetry(),
    val downloadFeedbackMessage: String? = null
)

@OptIn(UnstableApi::class)
class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepo = SettingsRepository(appContext)
    private val videoRepo = RecentVideoRepository(ParsaDatabase.getInstance(appContext).recentVideoDao())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val currentStrings: AppStrings
        get() = stringsFor(_settings.value.uiLanguage)

    private var loudnessEnhancer: LoudnessEnhancer? = null
    private val embeddedCueHistory = mutableListOf<TimedEmbeddedCue>()
    private var currentLiveEmbeddedText = ""

    // Session-only in-memory AI coverage cache (cleared only on explicit rebuild or exiting video)
    private val transcribedRanges = mutableListOf<LongRange>()
    private val translatedRanges = mutableListOf<LongRange>()
    private val inFlightWindows = mutableMapOf<LongRange, Job>()
    private var sessionRateTracker = EngineRateTracker()

    @Volatile
    private var userPausedManually = false
    private var aiWorkerJob: Job? = null
    private var progressSaverJob: Job? = null

    private val geminiClient = GeminiFailoverClient { keyId, status, err ->
        viewModelScope.launch {
            val currentKeys = _settings.value.apiKeys
            val updated = currentKeys.map { entry ->
                if (entry.id == keyId) entry.copy(lastStatus = status, lastError = err) else entry
            }
            settingsRepo.saveApiKeys(updated)
        }
    }

    private val trackSelector = DefaultTrackSelector(appContext)

    val exoPlayer: ExoPlayer = run {
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)

        ExoPlayer.Builder(appContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(appContext, extractorsFactory)
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    init {
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { loaded ->
                _settings.value = loaded
            }
        }

        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        _uiState.update {
            it.copy(volumePercent = ((curVol.toFloat() / maxVol) * 100f).roundToInt().coerceIn(0, 100))
        }

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _uiState.update { it.copy(isPlaying = isPlaying) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _uiState.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = exoPlayer.duration.coerceAtLeast(0L)
                    )
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachLoudnessEnhancer(audioSessionId)
            }

            override fun onTracksChanged(tracks: Tracks) {
                parseTracks(tracks)
            }

            override fun onCues(cueGroup: CueGroup) {
                val joined = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                currentLiveEmbeddedText = joined
                if (joined.isNotEmpty()) {
                    val pos = exoPlayer.currentPosition
                    embeddedCueHistory.add(TimedEmbeddedCue(pos, pos + 4500L, joined))
                    if (embeddedCueHistory.size > 300) {
                        embeddedCueHistory.removeAt(0)
                    }
                }
                refreshActiveSubtitle()
            }

            override fun onPlayerError(error: PlaybackException) {
                _uiState.update {
                    it.copy(
                        playerError = "${currentStrings.playbackErrorPrefix}: ${error.localizedMessage ?: error.errorCodeName}"
                    )
                }
            }
        })

        attachLoudnessEnhancer(exoPlayer.audioSessionId)
        startTickerLoop()
    }

    private fun attachLoudnessEnhancer(audioSessionId: Int) {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return
        runCatching {
            loudnessEnhancer?.release()
            loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                val boostPercent = (_uiState.value.volumePercent - 100).coerceIn(0, 100)
                setTargetGain(boostPercent * 18)
                enabled = boostPercent > 0
            }
        }
    }

    fun loadVideo(uriString: String) {
        if (uriString.isBlank()) return
        if (_uiState.value.videoUri == uriString && exoPlayer.mediaItemCount > 0) {
            resumeFromFloatingPipIfAny(uriString)
            return
        }

        val uri = Uri.parse(uriString)
        val title = resolveDisplayName(uri) ?: uri.lastPathSegment ?: "Video"

        stopAiModes()
        clearSessionAiCache()
        userPausedManually = false
        embeddedCueHistory.clear()
        currentLiveEmbeddedText = ""

        _uiState.update {
            PlayerUiState(
                videoUri = uriString,
                videoTitle = title,
                volumePercent = it.volumePercent,
                brightnessPercent = it.brightnessPercent,
                aspectRatioMode = it.aspectRatioMode
            )
        }

        viewModelScope.launch {
            val existingBeforeOpen = videoRepo.getVideo(uriString)
            videoRepo.recordOpenedVideo(uriString, title)
            val saved = existingBeforeOpen ?: videoRepo.getVideo(uriString)

            val shouldResume = saved != null &&
                saved.lastPositionMs > 3000L &&
                (saved.durationMs == 0L || saved.lastPositionMs < saved.durationMs - 5000L)

            _uiState.update { state ->
                state.copy(
                    aiTranscribedCues = emptyList(),
                    aiTranslatedCues = emptyList(),
                    subtitleOffsetMs = saved?.subtitleOffsetMs ?: 0L,
                    resumedFromMs = if (shouldResume) saved.lastPositionMs else null
                )
            }

            val pipPos = PipPlaybackBridge.consumeReturnPosition(uriString)
            val startSeek = pipPos ?: if (shouldResume && saved != null) saved.lastPositionMs else null

            exoPlayer.setMediaItem(MediaItem.fromUri(uri))
            exoPlayer.prepare()
            if (startSeek != null && startSeek > 0L) {
                exoPlayer.seekTo(startSeek)
            }
            exoPlayer.playWhenReady = true
        }
    }

    fun exitVideoSession() {
        pauseAndPersistPlayback()
        clearSessionAiCache()
        _uiState.update {
            it.copy(
                videoUri = "",
                aiTranscribedCues = emptyList(),
                aiTranslatedCues = emptyList(),
                renderedSubtitleLayers = emptyList()
            )
        }
    }

    private fun clearSessionAiCache() {
        synchronized(transcribedRanges) { transcribedRanges.clear() }
        synchronized(translatedRanges) { translatedRanges.clear() }
        synchronized(inFlightWindows) {
            inFlightWindows.values.forEach { it.cancel() }
            inFlightWindows.clear()
        }
        sessionRateTracker = EngineRateTracker()
    }

    fun resumeFromFloatingPipIfAny(uriString: String = _uiState.value.videoUri) {
        if (uriString.isBlank()) return
        val pipPos = PipPlaybackBridge.consumeReturnPosition(uriString) ?: return
        userPausedManually = false
        exoPlayer.seekTo(pipPos.coerceAtLeast(0L))
        exoPlayer.playWhenReady = true
        exoPlayer.play()
        _uiState.update { it.copy(currentPositionMs = pipPos, resumedFromMs = null) }
        refreshActiveSubtitle()
    }

    fun dismissResumePopup() {
        _uiState.update { it.copy(resumedFromMs = null) }
    }

    fun restartFromBeginning() {
        userPausedManually = false
        exoPlayer.seekTo(0L)
        exoPlayer.playWhenReady = true
        exoPlayer.play()
        _uiState.update { it.copy(currentPositionMs = 0L, resumedFromMs = null) }
        refreshActiveSubtitle()
    }

    private fun startTickerLoop() {
        viewModelScope.launch {
            var ticks = 0
            while (isActive) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration.coerceAtLeast(0L)
                val buf = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                _uiState.update {
                    it.copy(
                        currentPositionMs = pos,
                        durationMs = dur,
                        bufferedPositionMs = buf
                    )
                }
                refreshActiveSubtitle()

                val state = _uiState.value
                ticks++
                if (ticks % 8 == 0 && state.videoUri.isNotBlank() && dur > 0L) {
                    progressSaverJob?.cancel()
                    progressSaverJob = viewModelScope.launch {
                        videoRepo.updateProgress(state.videoUri, pos, dur)
                    }
                }
                delay(250L)
            }
        }
    }

    private fun parseTracks(tracks: Tracks) {
        val audios = mutableListOf<EmbeddedTrackOption>()
        val subs = mutableListOf<EmbeddedTrackOption>()

        tracks.groups.forEachIndexed { groupIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val label = listOfNotNull(
                            fmt.label,
                            fmt.language?.uppercase()
                        ).joinToString(" • ").ifBlank { "Audio ${audios.size + 1}" }
                        audios.add(
                            EmbeddedTrackOption(
                                groupIndex = groupIdx,
                                trackIndex = i,
                                label = label,
                                language = fmt.language,
                                isSelected = group.isTrackSelected(i)
                            )
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val label = listOfNotNull(
                            fmt.label,
                            fmt.language?.uppercase()
                        ).joinToString(" • ").ifBlank { "Track ${subs.size + 1}" }
                        subs.add(
                            EmbeddedTrackOption(
                                groupIndex = groupIdx,
                                trackIndex = i,
                                label = label,
                                language = fmt.language,
                                isSelected = group.isTrackSelected(i)
                            )
                        )
                    }
                }
            }
        }

        _uiState.update { state ->
            val selectedEmbedded = subs.any { it.isSelected }
            val nextLayers = if (state.enabledSubtitleLayers.isEmpty() && selectedEmbedded &&
                state.externalCues.isEmpty() && state.aiTranscribedCues.isEmpty() && state.aiTranslatedCues.isEmpty()
            ) {
                listOf(SubtitleLayerType.EMBEDDED)
            } else {
                state.enabledSubtitleLayers
            }
            state.copy(
                audioTracks = audios,
                embeddedSubtitleTracks = subs,
                enabledSubtitleLayers = nextLayers
            )
        }
    }

    fun selectAudioTrack(option: EmbeddedTrackOption) {
        val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(
                androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
            )
            .build()
    }

    fun selectEmbeddedSubtitleTrack(option: EmbeddedTrackOption) {
        val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(
                androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
            )
            .build()
        _uiState.update { state ->
            val layers = if (SubtitleLayerType.EMBEDDED in state.enabledSubtitleLayers) {
                state.enabledSubtitleLayers
            } else {
                state.enabledSubtitleLayers + SubtitleLayerType.EMBEDDED
            }
            state.copy(enabledSubtitleLayers = layers)
        }
        refreshActiveSubtitle()
    }

    fun toggleSubtitleLayer(layer: SubtitleLayerType) {
        val current = _uiState.value.enabledSubtitleLayers
        val enabling = layer !in current
        if (layer == SubtitleLayerType.EMBEDDED) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabling)
                .build()
        }
        val nextLayers = if (enabling) current + layer else current - layer
        _uiState.update { it.copy(enabledSubtitleLayers = nextLayers) }
        refreshActiveSubtitle()
    }

    fun moveSubtitleLayer(layer: SubtitleLayerType, delta: Int) {
        val current = _uiState.value.enabledSubtitleLayers.toMutableList()
        val idx = current.indexOf(layer)
        val target = idx + delta
        if (idx !in current.indices || target !in current.indices) return
        val item = current.removeAt(idx)
        current.add(target, item)
        _uiState.update { it.copy(enabledSubtitleLayers = current) }
        refreshActiveSubtitle()
    }

    fun clearSubtitleLayers() {
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        _uiState.update { it.copy(enabledSubtitleLayers = emptyList(), renderedSubtitleLayers = emptyList()) }
    }

    fun loadExternalSubtitle(uri: Uri) {
        viewModelScope.launch {
            val fileName = resolveDisplayName(uri)
            val cues = SubtitleParser.parseFromUri(appContext, uri, fileName)
            if (cues.isNotEmpty()) {
                _uiState.update { state ->
                    val nextLayers = if (SubtitleLayerType.EXTERNAL in state.enabledSubtitleLayers) {
                        state.enabledSubtitleLayers
                    } else {
                        state.enabledSubtitleLayers + SubtitleLayerType.EXTERNAL
                    }
                    state.copy(
                        externalCues = cues,
                        externalSubTitleName = fileName ?: currentStrings.externalSub,
                        enabledSubtitleLayers = nextLayers
                    )
                }
                refreshActiveSubtitle()
            } else {
                _uiState.update {
                    it.copy(aiErrorMessage = currentStrings.unsupportedSubtitleFile)
                }
            }
        }
    }

    fun clearAiSubtitleCache(restartTranscribe: Boolean = false) {
        stopAiModes()
        clearSessionAiCache()
        _uiState.update { state ->
            state.copy(
                aiTranscribedCues = emptyList(),
                aiTranslatedCues = emptyList(),
                enabledSubtitleLayers = state.enabledSubtitleLayers.filterNot {
                    it == SubtitleLayerType.AI_TRANSCRIBED || it == SubtitleLayerType.AI_TRANSLATED
                },
                renderedSubtitleLayers = emptyList()
            )
        }
        refreshActiveSubtitle()
        if (restartTranscribe) {
            toggleAiTranscribe()
        }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying || exoPlayer.playWhenReady || _uiState.value.isAiPausedForLoading) {
            if (_uiState.value.isAiPausedForLoading && !userPausedManually) {
                userPausedManually = true
                exoPlayer.playWhenReady = false
                exoPlayer.pause()
            } else if (exoPlayer.isPlaying || exoPlayer.playWhenReady) {
                userPausedManually = true
                exoPlayer.playWhenReady = false
                exoPlayer.pause()
            } else {
                userPausedManually = false
                if (exoPlayer.playbackState == Player.STATE_ENDED) {
                    exoPlayer.seekTo(0)
                }
                if (!_uiState.value.isAiPausedForLoading) {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }
            }
        } else {
            userPausedManually = false
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(0)
            }
            if (!_uiState.value.isAiPausedForLoading) {
                exoPlayer.playWhenReady = true
                exoPlayer.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceIn(0L, _uiState.value.durationMs.coerceAtLeast(0L))
        exoPlayer.seekTo(clamped)
        _uiState.update { it.copy(currentPositionMs = clamped) }
        refreshActiveSubtitle()
    }

    fun seekBy(deltaMs: Long) {
        seekTo(exoPlayer.currentPosition + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 3.0f)
        _uiState.update { it.copy(playbackSpeed = clamped) }
        if (!_uiState.value.isLongPress2x) {
            exoPlayer.setPlaybackSpeed(clamped)
        }
    }

    fun setLongPress2x(active: Boolean) {
        if (_uiState.value.isLocked) return
        _uiState.update { it.copy(isLongPress2x = active) }
        exoPlayer.setPlaybackSpeed(if (active) 2.0f else _uiState.value.playbackSpeed)
    }

    fun setVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(0, 200)
        _uiState.update { it.copy(volumePercent = clamped, isMuted = clamped == 0) }

        val maxStream = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val systemRatio = (clamped.coerceAtMost(100) / 100f)
        val targetStreamVol = (systemRatio * maxStream).roundToInt().coerceIn(0, maxStream)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStreamVol, 0)
        }
        applyEffectiveVolume()
    }

    fun toggleMute() {
        val newMuted = !_uiState.value.isMuted
        _uiState.update { it.copy(isMuted = newMuted) }
        applyEffectiveVolume()
    }

    private fun applyEffectiveVolume() {
        val state = _uiState.value
        if (state.isMuted || state.volumePercent == 0) {
            exoPlayer.volume = 0f
            runCatching { loudnessEnhancer?.enabled = false }
            return
        }
        exoPlayer.volume = 1.0f
        val boost = (state.volumePercent - 100).coerceIn(0, 100)
        runCatching {
            loudnessEnhancer?.setTargetGain(boost * 18)
            loudnessEnhancer?.enabled = boost > 0
        }
    }

    fun setBrightnessPercent(percent: Int) {
        _uiState.update { it.copy(brightnessPercent = percent.coerceIn(1, 100)) }
    }

    fun cycleAspectRatio() {
        _uiState.update { it.copy(aspectRatioMode = it.aspectRatioMode.next()) }
    }

    fun toggleLock() {
        _uiState.update { it.copy(isLocked = !it.isLocked, isControlsVisible = it.isLocked) }
    }

    fun setControlsVisible(visible: Boolean) {
        _uiState.update { it.copy(isControlsVisible = visible) }
    }

    fun toggleControlsVisible() {
        _uiState.update { it.copy(isControlsVisible = !it.isControlsVisible) }
    }

    fun nudgeSubtitleOffset(deltaMs: Long) {
        val updated = (_uiState.value.subtitleOffsetMs + deltaMs).coerceIn(-60_000L, 60_000L)
        _uiState.update { it.copy(subtitleOffsetMs = updated) }
        refreshActiveSubtitle()
        val uri = _uiState.value.videoUri
        if (uri.isNotBlank()) {
            viewModelScope.launch { videoRepo.updateSubtitleOffset(uri, updated) }
        }
    }

    fun resetSubtitleOffset() {
        _uiState.update {
            it.copy(
                subtitleOffsetMs = 0L,
                tapSyncSawMs = null,
                tapSyncHeardMs = null,
                tapSyncMessage = null
            )
        }
        refreshActiveSubtitle()
        val uri = _uiState.value.videoUri
        if (uri.isNotBlank()) {
            viewModelScope.launch { videoRepo.updateSubtitleOffset(uri, 0L) }
        }
    }

    fun markTapSyncSawSubtitle() {
        val nowPos = exoPlayer.currentPosition
        val currentHeard = _uiState.value.tapSyncHeardMs
        if (currentHeard != null) {
            applyTapSyncDelta(currentHeard - nowPos)
        } else {
            _uiState.update {
                it.copy(
                    tapSyncSawMs = nowPos,
                    tapSyncMessage = currentStrings.tapSyncSawWaiting
                )
            }
        }
    }

    fun markTapSyncHeardSpeech() {
        val nowPos = exoPlayer.currentPosition
        val currentSaw = _uiState.value.tapSyncSawMs
        if (currentSaw != null) {
            applyTapSyncDelta(nowPos - currentSaw)
        } else {
            _uiState.update {
                it.copy(
                    tapSyncHeardMs = nowPos,
                    tapSyncMessage = currentStrings.tapSyncHeardWaiting
                )
            }
        }
    }

    private fun applyTapSyncDelta(deltaMs: Long) {
        val snapped = ((deltaMs / 50.0).roundToLong() * 50L)
        val newOffset = (_uiState.value.subtitleOffsetMs + snapped).coerceIn(-60_000L, 60_000L)
        val deltaStr = "${if (snapped >= 0) "+" else ""}$snapped ms"
        val totalStr = "${if (newOffset >= 0) "+" else ""}$newOffset ms"
        _uiState.update {
            it.copy(
                subtitleOffsetMs = newOffset,
                tapSyncSawMs = null,
                tapSyncHeardMs = null,
                tapSyncMessage = currentStrings.tapSyncDone(deltaStr, totalStr)
            )
        }
        refreshActiveSubtitle()
        val uri = _uiState.value.videoUri
        if (uri.isNotBlank()) {
            viewModelScope.launch { videoRepo.updateSubtitleOffset(uri, newOffset) }
        }
    }

    private fun refreshActiveSubtitle() {
        val state = _uiState.value
        val pos = state.currentPositionMs
        val offset = state.subtitleOffsetMs

        val layers = state.enabledSubtitleLayers.mapNotNull { layerType ->
            val text = when (layerType) {
                SubtitleLayerType.EMBEDDED -> {
                    if (offset == 0L) {
                        currentLiveEmbeddedText
                    } else {
                        val targetPos = pos - offset
                        embeddedCueHistory.lastOrNull { targetPos in it.startMs..it.endMs }?.text
                            ?: currentLiveEmbeddedText
                    }
                }
                SubtitleLayerType.EXTERNAL -> findActiveCue(state.externalCues, pos, offset)?.text.orEmpty()
                SubtitleLayerType.AI_TRANSCRIBED -> findActiveCue(state.aiTranscribedCues, pos, offset)?.text.orEmpty()
                SubtitleLayerType.AI_TRANSLATED -> findActiveCue(state.aiTranslatedCues, pos, offset)?.text.orEmpty()
            }.trim()
            if (text.isNotEmpty()) RenderedSubtitleLayer(layerType, text) else null
        }

        if (layers != state.renderedSubtitleLayers) {
            _uiState.update { it.copy(renderedSubtitleLayers = layers) }
        }
    }

    private fun findActiveCue(cues: List<SubtitleCue>, positionMs: Long, offsetMs: Long): SubtitleCue? {
        val effectivePos = positionMs - offsetMs
        return cues.lastOrNull { effectivePos in it.startMs..it.endMs }
    }

    fun toggleDirectTranslateTranscribe() {
        val wasActive = _uiState.value.isAiTranscribeActive
        val nextDirect = !_uiState.value.isDirectTranslateTranscribe
        if (!wasActive) {
            _uiState.update { it.copy(isDirectTranslateTranscribe = nextDirect) }
            return
        }
        // Keep already transcribed session cues intact; if enabling direct translate, worker translates uncovered windows!
        stopAiModes()
        _uiState.update { state ->
            val nextLayers = buildList {
                addAll(state.enabledSubtitleLayers)
                if (nextDirect && SubtitleLayerType.AI_TRANSLATED !in this) {
                    add(SubtitleLayerType.AI_TRANSLATED)
                } else if (!nextDirect && SubtitleLayerType.AI_TRANSCRIBED !in this) {
                    add(SubtitleLayerType.AI_TRANSCRIBED)
                }
            }
            state.copy(
                isDirectTranslateTranscribe = nextDirect,
                isAiTranscribeActive = true,
                aiErrorMessage = null,
                enabledSubtitleLayers = nextLayers
            )
        }
        startAiChunkMonitor()
    }

    fun pauseAndPersistPlayback() {
        userPausedManually = true
        stopAiModes()
        if (_uiState.value.isLongPress2x) {
            _uiState.update { it.copy(isLongPress2x = false) }
            exoPlayer.setPlaybackSpeed(_uiState.value.playbackSpeed)
        }
        exoPlayer.playWhenReady = false
        exoPlayer.pause()

        val uri = _uiState.value.videoUri
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.coerceAtLeast(_uiState.value.durationMs).coerceAtLeast(0L)
        if (uri.isNotBlank() && dur > 0L) {
            viewModelScope.launch {
                videoRepo.updateProgress(uri, pos, dur)
            }
        }
    }

    fun prepareForFloatingPip(): PipPlaybackData? {
        val state = _uiState.value
        if (state.videoUri.isBlank()) return null

        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.coerceAtLeast(state.durationMs).coerceAtLeast(0L)
        stopAiModes()
        if (state.isLongPress2x) {
            _uiState.update { it.copy(isLongPress2x = false) }
            exoPlayer.setPlaybackSpeed(state.playbackSpeed)
        }
        exoPlayer.playWhenReady = false
        exoPlayer.pause()

        if (dur > 0L) {
            viewModelScope.launch {
                videoRepo.updateProgress(state.videoUri, pos, dur)
            }
        }

        val primaryLayer = state.enabledSubtitleLayers.firstOrNull()
        val cues = when (primaryLayer) {
            SubtitleLayerType.EXTERNAL -> state.externalCues
            SubtitleLayerType.AI_TRANSCRIBED -> state.aiTranscribedCues
            SubtitleLayerType.AI_TRANSLATED -> state.aiTranslatedCues
            SubtitleLayerType.EMBEDDED -> embeddedCueHistory.mapIndexed { idx, c ->
                SubtitleCue(id = "emb_$idx", startMs = c.startMs, endMs = c.endMs, text = c.text)
            }
            null -> emptyList()
        }

        val payload = PipPlaybackData(
            videoUri = state.videoUri,
            videoTitle = state.videoTitle,
            positionMs = pos,
            playbackSpeed = state.playbackSpeed,
            subtitleSource = primaryLayer?.toLegacySource() ?: SubtitleSourceType.OFF,
            subtitleCues = cues,
            subtitleOffsetMs = state.subtitleOffsetMs,
            subtitleStyle = _settings.value.subtitleStyle
        )
        PipPlaybackBridge.pendingLaunch = payload
        return payload
    }

    fun toggleAiTranscribe() {
        if (_uiState.value.isAiTranscribeActive) {
            stopAiModes()
            return
        }
        if (_settings.value.apiKeys.none { it.enabled && it.key.isNotBlank() }) {
            _uiState.update { it.copy(aiErrorMessage = currentStrings.noEnabledApiKey) }
            return
        }
        stopAiModes()
        val targetLayer = if (_uiState.value.isDirectTranslateTranscribe) {
            SubtitleLayerType.AI_TRANSLATED
        } else {
            SubtitleLayerType.AI_TRANSCRIBED
        }
        _uiState.update { state ->
            val layers = if (targetLayer in state.enabledSubtitleLayers) {
                state.enabledSubtitleLayers
            } else {
                state.enabledSubtitleLayers + targetLayer
            }
            state.copy(
                isAiTranscribeActive = true,
                aiErrorMessage = null,
                enabledSubtitleLayers = layers
            )
        }
        startAiChunkMonitor()
    }

    fun stopAiModes() {
        aiWorkerJob?.cancel()
        aiWorkerJob = null
        synchronized(inFlightWindows) {
            inFlightWindows.values.forEach { it.cancel() }
            inFlightWindows.clear()
        }
        _uiState.update {
            it.copy(
                isAiTranscribeActive = false,
                isAiPausedForLoading = false,
                aiLoadingStatus = null
            )
        }
    }

    /**
     * Concurrent 5-minute lookahead worker:
     * - First uncovered segment under playhead = 15s (fast startup/seek unblocking).
     * - All subsequent uncovered segments up to +5 minutes ahead = 60s each.
     * - Dispatches concurrently across ALL enabled API keys x top 2 models, respecting 3 starts/min per slot
     *   and auto-retrying any engine error after a 15s slot cooldown.
     * - Preserves session cache cleanly across seeks and toggles until video exit.
     */
    private fun startAiChunkMonitor() {
        aiWorkerJob?.cancel()
        aiWorkerJob = viewModelScope.launch {
            var shouldResumePlaybackWhenCurrentReady = false
            var lastWaitingRange: LongRange? = null

            while (isActive) {
                val state = _uiState.value
                val uriStr = state.videoUri
                if (uriStr.isBlank()) break
                val dur = state.durationMs.takeIf { it > 0L } ?: (10 * 60_000L)
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L).coerceAtMost(dur)
                val isDirect = state.isDirectTranslateTranscribe
                val coveredList = if (isDirect) translatedRanges else transcribedRanges

                val coveredCopy = synchronized(coveredList) { coveredList.toList() }
                val inFlightCopy = synchronized(inFlightWindows) { inFlightWindows.keys.toList() }
                val combinedKnown = coveredCopy + inFlightCopy

                val posCovered = coveredCopy.any { pos in it.first until it.last }

                if (!posCovered && pos < dur - 500L) {
                    if (!state.isAiPausedForLoading && !userPausedManually) {
                        shouldResumePlaybackWhenCurrentReady = exoPlayer.isPlaying || exoPlayer.playWhenReady || lastWaitingRange == null
                        exoPlayer.pause()
                    }
                    val matchingInFlight = inFlightCopy.firstOrNull { pos in it.first until it.last }
                    val t1 = formatTime(matchingInFlight?.first ?: pos)
                    val t2 = formatTime(matchingInFlight?.last ?: minOf(pos + INITIAL_BURST_MS, dur))
                    lastWaitingRange = matchingInFlight
                    _uiState.update {
                        it.copy(
                            isAiPausedForLoading = !userPausedManually,
                            aiLoadingStatus = currentStrings.loadingTranscribe(t1, t2)
                        )
                    }
                } else {
                    if (state.isAiPausedForLoading) {
                        _uiState.update { it.copy(isAiPausedForLoading = false, aiLoadingStatus = null) }
                        if (!userPausedManually && shouldResumePlaybackWhenCurrentReady) {
                            exoPlayer.playWhenReady = true
                            exoPlayer.play()
                        }
                        shouldResumePlaybackWhenCurrentReady = false
                    }
                }

                // Plan all uncovered windows up to 5 minutes ahead of current position
                val windowsToLaunch = planLookaheadWindows(
                    currentPosMs = pos,
                    durationMs = dur,
                    knownRanges = combinedKnown,
                    lookaheadMs = LOOKAHEAD_WINDOW_MS,
                    firstChunkMs = INITIAL_BURST_MS,
                    batchChunkMs = BATCH_CHUNK_MS,
                    isStartupForCurrentPos = !posCovered
                )

                val uri = Uri.parse(uriStr)
                for (window in windowsToLaunch) {
                    val alreadyTracked = synchronized(inFlightWindows) {
                        inFlightWindows.containsKey(window) || inFlightWindows.keys.any {
                            window.first in it.first until it.last
                        }
                    }
                    if (alreadyTracked) continue

                    val windowJob = launch(Dispatchers.IO) {
                        executeLookaheadWindowWithAutoRetry(
                            uri = uri,
                            window = window,
                            requireTranslation = isDirect
                        )
                    }
                    synchronized(inFlightWindows) {
                        inFlightWindows[window] = windowJob
                    }
                    windowJob.invokeOnCompletion {
                        synchronized(inFlightWindows) { inFlightWindows.remove(window) }
                    }
                }

                updatePoolTelemetrySnapshot()
                delay(320L)
            }
        }
    }

    private suspend fun executeLookaheadWindowWithAutoRetry(
        uri: Uri,
        window: LongRange,
        requireTranslation: Boolean
    ) {
        val windowStart = window.first
        val windowDur = (window.last - window.first).coerceAtLeast(1_000L)
        val alreadyTranscribed = synchronized(transcribedRanges) {
            transcribedRanges.any { windowStart in it.first until it.last }
        }

        // Step A: Transcribe if not already cached in session
        var windowOriginalCues: List<SubtitleCue> = if (alreadyTranscribed) {
            _uiState.value.aiTranscribedCues.filter { it.startMs in windowStart until window.last }
        } else {
            val pcmRes = AudioChunkExtractor.extractPcm16kMono(appContext, uri, windowStart, windowDur)
            if (pcmRes.isFailure) {
                val msg = pcmRes.exceptionOrNull()?.localizedMessage ?: currentStrings.noAudioTrack
                if (windowStart > 0L && "no audio data" in msg.lowercase()) {
                    mergeRange(transcribedRanges, window)
                    if (requireTranslation) mergeRange(translatedRanges, window)
                    return
                }
                _uiState.update { it.copy(aiErrorMessage = msg) }
                return
            }

            val pcmBytes = pcmRes.getOrThrow()
            var compressedPayloadCache: com.example.data.ai.AudioPayload? = null

            val sttResult = runSingleItemUntilSuccess(
                slotsProvider = {
                    AiConcurrencyScheduler.buildEngineSlots(
                        apiKeys = _settings.value.apiKeys,
                        configuredModels = _settings.value.modelPriorities.transcribeModels
                    )
                }
            ) { slot ->
                geminiClient.transcribeChunkOnEngine(
                    pcm16kBytes = pcmBytes,
                    compressedRestAudioProvider = {
                        compressedPayloadCache ?: AudioChunkExtractor.compressPcmToFastRestAudio(appContext, pcmBytes)
                            .also { compressedPayloadCache = it }
                    },
                    chunkStartMs = windowStart,
                    chunkDurationMs = windowDur,
                    apiKeyEntry = slot.apiKeyEntry,
                    model = slot.model,
                    directTranslateLanguage = null
                )
            }

            mergeRange(transcribedRanges, window)
            if (sttResult.cues.isNotEmpty()) {
                val mergedTranscript = (_uiState.value.aiTranscribedCues + sttResult.cues)
                    .distinctBy { "${it.startMs}_${it.text}" }
                    .sortedBy { it.startMs }
                _uiState.update {
                    it.copy(
                        aiTranscribedCues = mergedTranscript,
                        aiLastMeta = sttResult.meta,
                        aiErrorMessage = null
                    )
                }
                refreshActiveSubtitle()
            } else {
                _uiState.update { it.copy(aiLastMeta = sttResult.meta, aiErrorMessage = null) }
            }
            sttResult.cues
        }

        // Step B: Translate window cues if 1-pass direct translate is enabled
        if (requireTranslation) {
            val alreadyTranslated = synchronized(translatedRanges) {
                translatedRanges.any { windowStart in it.first until it.last }
            }
            if (!alreadyTranslated) {
                if (windowOriginalCues.isEmpty()) {
                    mergeRange(translatedRanges, window)
                    return
                }
                val targetLang = _settings.value.defaultTargetLanguage
                val tlResult = runSingleItemUntilSuccess(
                    slotsProvider = {
                        AiConcurrencyScheduler.buildEngineSlots(
                            apiKeys = _settings.value.apiKeys,
                            configuredModels = _settings.value.modelPriorities.subtitleTranslateModels
                        )
                    }
                ) { slot ->
                    geminiClient.translateBatchOnEngine(
                        cues = windowOriginalCues,
                        targetLanguage = targetLang,
                        apiKeyEntry = slot.apiKeyEntry,
                        model = slot.model
                    )
                }

                mergeRange(translatedRanges, window)
                val mergedTranslated = (_uiState.value.aiTranslatedCues + tlResult.cues)
                    .distinctBy { "${it.startMs}_${it.text}" }
                    .sortedBy { it.startMs }
                _uiState.update {
                    it.copy(
                        aiTranslatedCues = mergedTranslated,
                        aiLastMeta = tlResult.meta,
                        aiErrorMessage = null
                    )
                }
                refreshActiveSubtitle()
            }
        }
    }

    private suspend fun <R> runSingleItemUntilSuccess(
        slotsProvider: () -> List<EngineSlot>,
        block: suspend (EngineSlot) -> Result<R>
    ): R {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val slots = slotsProvider()
            if (slots.isEmpty()) {
                _uiState.update { it.copy(aiErrorMessage = currentStrings.noEnabledApiKey) }
                delay(1500L)
                continue
            }
            when (val acq = sessionRateTracker.tryAcquire(slots)) {
                is SlotAcquireResult.Acquired -> {
                    updatePoolTelemetrySnapshot(slots = slots)
                    try {
                        val res = block(acq.slot)
                        if (res.isSuccess) {
                            sessionRateTracker.releaseSuccess(acq.slot)
                            updatePoolTelemetrySnapshot(slots = slots, lastSuccess = _uiState.value.aiLastMeta)
                            return res.getOrThrow()
                        } else {
                            sessionRateTracker.releaseError(acq.slot)
                            val err = res.exceptionOrNull()?.localizedMessage ?: "Engine error"
                            updatePoolTelemetrySnapshot(slots = slots, lastError = err)
                        }
                    } catch (ce: CancellationException) {
                        sessionRateTracker.releaseSuccess(acq.slot)
                        throw ce
                    } catch (ex: Exception) {
                        sessionRateTracker.releaseError(acq.slot)
                        updatePoolTelemetrySnapshot(
                            slots = slots,
                            lastError = ex.localizedMessage ?: "Network error"
                        )
                    }
                }
                is SlotAcquireResult.Wait -> {
                    updatePoolTelemetrySnapshot(slots = slots)
                    delay(minOf(acq.delayMs, 800L))
                }
            }
        }
        throw CancellationException("AI worker cancelled")
    }

    private fun updatePoolTelemetrySnapshot(
        slots: List<EngineSlot> = AiConcurrencyScheduler.buildEngineSlots(
            _settings.value.apiKeys,
            _settings.value.modelPriorities.transcribeModels
        ),
        lastSuccess: AiExecutionMeta? = _uiState.value.aiLastMeta,
        lastError: String? = _uiState.value.aiSessionPoolTelemetry.lastError
    ) {
        val snap = sessionRateTracker.snapshotTelemetry(
            slots = slots,
            lastSuccessMeta = lastSuccess,
            lastError = lastError
        )
        _uiState.update { it.copy(aiSessionPoolTelemetry = snap) }
    }

    private fun mergeRange(ranges: MutableList<LongRange>, newRange: LongRange, mergeGapMs: Long = 500L) {
        synchronized(ranges) {
            val sorted = buildList {
                addAll(ranges)
                add(newRange)
            }.sortedBy { it.first }
            val result = mutableListOf<LongRange>()
            for (r in sorted) {
                val last = result.lastOrNull()
                if (last != null && r.first <= last.last + mergeGapMs) {
                    result[result.lastIndex] = last.first..maxOf(last.last, r.last)
                } else {
                    result.add(r)
                }
            }
            ranges.clear()
            ranges.addAll(result)
        }
    }

    fun translateTranscriptColloquial(targetLanguage: String = _settings.value.defaultTargetLanguage) {
        val state = _uiState.value
        val sourceCues = when {
            state.aiTranscribedCues.isNotEmpty() -> state.aiTranscribedCues
            state.externalCues.isNotEmpty() -> state.externalCues
            else -> emptyList()
        }

        if (sourceCues.isEmpty()) {
            _uiState.update {
                it.copy(aiErrorMessage = currentStrings.noSubtitlesToTranslate)
            }
            return
        }

        val startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTranslatingSubtitles = true,
                    aiErrorMessage = null
                )
            }
            val res = geminiClient.translateSubtitlesColloquial(
                cues = sourceCues,
                targetLanguage = targetLanguage,
                settings = _settings.value,
                startFromPositionMs = startPosMs,
                onPartialTranslated = { partialCues, meta ->
                    _uiState.update { s ->
                        val nextLayers = if (SubtitleLayerType.AI_TRANSLATED in s.enabledSubtitleLayers) {
                            s.enabledSubtitleLayers
                        } else {
                            s.enabledSubtitleLayers + SubtitleLayerType.AI_TRANSLATED
                        }
                        s.copy(
                            aiTranslatedCues = partialCues,
                            aiLastMeta = meta,
                            enabledSubtitleLayers = nextLayers
                        )
                    }
                    refreshActiveSubtitle()
                }
            )
            if (res.isSuccess) {
                val result = res.getOrThrow()
                _uiState.update { s ->
                    val nextLayers = if (SubtitleLayerType.AI_TRANSLATED in s.enabledSubtitleLayers) {
                        s.enabledSubtitleLayers
                    } else {
                        s.enabledSubtitleLayers + SubtitleLayerType.AI_TRANSLATED
                    }
                    s.copy(
                        isTranslatingSubtitles = false,
                        aiTranslatedCues = result.cues,
                        aiLastMeta = result.meta,
                        enabledSubtitleLayers = nextLayers
                    )
                }
                refreshActiveSubtitle()
            } else {
                _uiState.update {
                    it.copy(
                        isTranslatingSubtitles = false,
                        aiErrorMessage = res.exceptionOrNull()?.localizedMessage ?: currentStrings.noEnabledApiKey
                    )
                }
            }
        }
    }

    fun downloadSessionSubtitles() {
        val state = _uiState.value
        val original = state.aiTranscribedCues.ifEmpty { state.externalCues }
        val translated = state.aiTranslatedCues
        if (original.isEmpty() && translated.isEmpty()) {
            _uiState.update { it.copy(downloadFeedbackMessage = currentStrings.studioNoCuesYet) }
            return
        }
        viewModelScope.launch {
            val res = SubtitleExporter.saveSubtitlesToDownloads(
                context = appContext,
                videoTitle = state.videoTitle.ifBlank { "ParsaPlayer_Video" },
                transcriptCues = original,
                translatedCues = translated
            )
            res.onSuccess { files ->
                _uiState.update {
                    it.copy(downloadFeedbackMessage = currentStrings.studioSavedToDownloads(files.joinToString(", ")))
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(downloadFeedbackMessage = err.localizedMessage ?: "Export failed")
                }
            }
        }
    }

    fun clearDownloadFeedback() {
        _uiState.update { it.copy(downloadFeedbackMessage = null) }
    }

    fun clearAiError() {
        _uiState.update { it.copy(aiErrorMessage = null, playerError = null) }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    override fun onCleared() {
        val state = _uiState.value
        if (state.videoUri.isNotBlank() && state.durationMs > 0L) {
            kotlinx.coroutines.runBlocking {
                videoRepo.updateProgress(state.videoUri, exoPlayer.currentPosition, state.durationMs)
            }
        }
        runCatching { loudnessEnhancer?.release() }
        exoPlayer.release()
        super.onCleared()
    }

    internal companion object {
        const val INITIAL_BURST_MS = 15_000L
        const val BATCH_CHUNK_MS = 60_000L
        const val LOOKAHEAD_WINDOW_MS = 300_000L

        /**
         * Plans uncovered time windows from [currentPosMs] up to min(durationMs, currentPosMs + lookaheadMs).
         * First uncovered window under the playhead is capped at [firstChunkMs] (15s),
         * while all subsequent uncovered windows are [batchChunkMs] (60s) each.
         */
        fun planLookaheadWindows(
            currentPosMs: Long,
            durationMs: Long,
            knownRanges: List<LongRange>,
            lookaheadMs: Long = LOOKAHEAD_WINDOW_MS,
            firstChunkMs: Long = INITIAL_BURST_MS,
            batchChunkMs: Long = BATCH_CHUNK_MS,
            isStartupForCurrentPos: Boolean = true
        ): List<LongRange> {
            if (durationMs <= 0L || currentPosMs >= durationMs) return emptyList()
            val sortedKnown = knownRanges.sortedBy { it.first }
            val horizon = minOf(durationMs, currentPosMs + lookaheadMs)
            val result = mutableListOf<LongRange>()
            var cursor = currentPosMs.coerceAtLeast(0L)
            var useInitialBurst = isStartupForCurrentPos

            while (cursor < horizon) {
                val covering = sortedKnown.firstOrNull { cursor in it.first until it.last }
                if (covering != null) {
                    cursor = covering.last
                    useInitialBurst = false
                    continue
                }
                val nextKnownStart = sortedKnown
                    .firstOrNull { it.first > cursor }
                    ?.first ?: Long.MAX_VALUE
                val sliceLen = if (useInitialBurst) firstChunkMs else batchChunkMs
                useInitialBurst = false
                val chunkEnd = minOf(cursor + sliceLen, nextKnownStart, horizon)
                if (chunkEnd - cursor >= 1_000L) {
                    result.add(cursor..chunkEnd)
                }
                cursor = chunkEnd
            }
            return result
        }
    }
}

fun formatTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) {
        String.format("%d:%02d:%02d", h, m, s)
    } else {
        String.format("%02d:%02d", m, s)
    }
}
