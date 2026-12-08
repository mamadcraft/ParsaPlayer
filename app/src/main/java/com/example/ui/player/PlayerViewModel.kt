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
import com.example.data.ai.AiExecutionMeta
import com.example.data.ai.AudioChunkExtractor
import com.example.data.ai.GeminiFailoverClient
import com.example.data.local.ParsaDatabase
import com.example.data.local.RecentVideoRepository
import com.example.data.local.SettingsRepository
import com.example.data.model.AppSettings
import com.example.data.model.AspectRatioMode
import com.example.data.model.EmbeddedTrackOption
import com.example.data.model.SubtitleCue
import com.example.data.model.SubtitleSourceType
import com.example.data.subtitle.SubtitleParser
import com.example.pip.PipPlaybackBridge
import com.example.pip.PipPlaybackData
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.stringsFor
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
    val subtitleSource: SubtitleSourceType = SubtitleSourceType.OFF,
    val externalSubTitleName: String? = null,
    val externalCues: List<SubtitleCue> = emptyList(),
    val aiTranscribedCues: List<SubtitleCue> = emptyList(),
    val aiTranslatedCues: List<SubtitleCue> = emptyList(),
    val activeSubtitleText: String = "",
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
    val isTranslatingSubtitles: Boolean = false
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

    private val transcribedRanges = mutableListOf<LongRange>()
    private val translatedRanges = mutableListOf<LongRange>()
    private val transcribingRanges = mutableListOf<LongRange>()
    private val inFlightJobs = mutableMapOf<LongRange, Job>()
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
        _uiState.update { it.copy(volumePercent = ((curVol.toFloat() / maxVol) * 100f).roundToInt().coerceIn(0, 100)) }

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
        userPausedManually = false
        embeddedCueHistory.clear()
        synchronized(transcribedRanges) { transcribedRanges.clear() }
        synchronized(translatedRanges) { translatedRanges.clear() }
        synchronized(transcribingRanges) { transcribingRanges.clear() }
        synchronized(inFlightJobs) {
            inFlightJobs.values.forEach { it.cancel() }
            inFlightJobs.clear()
        }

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
            val nextSource = if (state.subtitleSource == SubtitleSourceType.OFF && selectedEmbedded && state.externalCues.isEmpty() && state.aiTranscribedCues.isEmpty()) {
                SubtitleSourceType.EMBEDDED
            } else {
                state.subtitleSource
            }
            state.copy(
                audioTracks = audios,
                embeddedSubtitleTracks = subs,
                subtitleSource = nextSource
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
        _uiState.update { it.copy(subtitleSource = SubtitleSourceType.EMBEDDED) }
    }

    fun setSubtitleSource(source: SubtitleSourceType) {
        if (source == SubtitleSourceType.OFF) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        } else if (source == SubtitleSourceType.EMBEDDED) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
        }
        _uiState.update { it.copy(subtitleSource = source) }
        refreshActiveSubtitle()
    }

    fun loadExternalSubtitle(uri: Uri) {
        viewModelScope.launch {
            val fileName = resolveDisplayName(uri)
            val cues = SubtitleParser.parseFromUri(appContext, uri, fileName)
            if (cues.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        externalCues = cues,
                        externalSubTitleName = fileName ?: currentStrings.externalSub,
                        subtitleSource = SubtitleSourceType.EXTERNAL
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
        synchronized(transcribedRanges) { transcribedRanges.clear() }
        synchronized(translatedRanges) { translatedRanges.clear() }
        synchronized(transcribingRanges) { transcribingRanges.clear() }
        _uiState.update { state ->
            val fallbackSource = if (state.subtitleSource == SubtitleSourceType.AI_TRANSCRIBED ||
                state.subtitleSource == SubtitleSourceType.AI_TRANSLATED
            ) {
                SubtitleSourceType.OFF
            } else {
                state.subtitleSource
            }
            state.copy(
                aiTranscribedCues = emptyList(),
                aiTranslatedCues = emptyList(),
                subtitleSource = fallbackSource,
                activeSubtitleText = ""
            )
        }
        if (restartTranscribe) {
            toggleAiTranscribe()
        }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying || exoPlayer.playWhenReady) {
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

        val text = when (state.subtitleSource) {
            SubtitleSourceType.OFF -> ""
            SubtitleSourceType.EMBEDDED -> {
                if (offset == 0L) {
                    currentLiveEmbeddedText
                } else {
                    val targetPos = pos - offset
                    embeddedCueHistory.lastOrNull { targetPos in it.startMs..it.endMs }?.text
                        ?: currentLiveEmbeddedText
                }
            }
            SubtitleSourceType.EXTERNAL -> findActiveCue(state.externalCues, pos, offset)?.text.orEmpty()
            SubtitleSourceType.AI_TRANSCRIBED -> findActiveCue(state.aiTranscribedCues, pos, offset)?.text.orEmpty()
            SubtitleSourceType.AI_TRANSLATED -> findActiveCue(state.aiTranslatedCues, pos, offset)?.text.orEmpty()
        }

        if (text != state.activeSubtitleText) {
            _uiState.update { it.copy(activeSubtitleText = text) }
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
        stopAiModes()
        synchronized(transcribedRanges) { transcribedRanges.clear() }
        synchronized(translatedRanges) { translatedRanges.clear() }
        synchronized(transcribingRanges) { transcribingRanges.clear() }
        val targetSource = if (nextDirect) {
            SubtitleSourceType.AI_TRANSLATED
        } else {
            SubtitleSourceType.AI_TRANSCRIBED
        }
        _uiState.update {
            it.copy(
                isDirectTranslateTranscribe = nextDirect,
                isAiTranscribeActive = true,
                aiTranscribedCues = emptyList(),
                aiTranslatedCues = emptyList(),
                activeSubtitleText = "",
                aiErrorMessage = null,
                subtitleSource = targetSource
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

        val cues = when (state.subtitleSource) {
            SubtitleSourceType.EXTERNAL -> state.externalCues
            SubtitleSourceType.AI_TRANSCRIBED -> state.aiTranscribedCues
            SubtitleSourceType.AI_TRANSLATED -> state.aiTranslatedCues
            SubtitleSourceType.EMBEDDED -> embeddedCueHistory.mapIndexed { idx, c ->
                SubtitleCue(id = "emb_$idx", startMs = c.startMs, endMs = c.endMs, text = c.text)
            }
            SubtitleSourceType.OFF -> emptyList()
        }

        val payload = PipPlaybackData(
            videoUri = state.videoUri,
            videoTitle = state.videoTitle,
            positionMs = pos,
            playbackSpeed = state.playbackSpeed,
            subtitleSource = state.subtitleSource,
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
        stopAiModes()
        synchronized(transcribedRanges) { transcribedRanges.clear() }
        synchronized(translatedRanges) { translatedRanges.clear() }
        synchronized(transcribingRanges) { transcribingRanges.clear() }
        val targetSource = if (_uiState.value.isDirectTranslateTranscribe) {
            SubtitleSourceType.AI_TRANSLATED
        } else {
            SubtitleSourceType.AI_TRANSCRIBED
        }
        _uiState.update {
            it.copy(
                isAiTranscribeActive = true,
                aiTranscribedCues = emptyList(),
                aiTranslatedCues = emptyList(),
                activeSubtitleText = "",
                aiErrorMessage = null,
                subtitleSource = targetSource
            )
        }
        startAiChunkMonitor()
    }

    fun stopAiModes() {
        aiWorkerJob?.cancel()
        aiWorkerJob = null
        synchronized(inFlightJobs) {
            inFlightJobs.values.forEach { it.cancel() }
            inFlightJobs.clear()
        }
        synchronized(transcribingRanges) { transcribingRanges.clear() }
        _uiState.update {
            it.copy(
                isAiTranscribeActive = false,
                isAiPausedForLoading = false,
                aiLoadingStatus = null
            )
        }
    }

    private fun startAiChunkMonitor() {
        aiWorkerJob?.cancel()
        aiWorkerJob = viewModelScope.launch {
            val isDirectTranslate = _uiState.value.isDirectTranslateTranscribe
            val coveredRanges = if (isDirectTranslate) translatedRanges else transcribedRanges
            val standardChunkMs = (_settings.value.aiChunkDurationSec * 1000L).coerceIn(6_000L, 14_000L)
            val firstBurstChunkMs = if (isDirectTranslate) {
                DIRECT_TRANSLATE_INITIAL_BURST_MS
            } else {
                minOf(8_000L, standardChunkMs)
            }
            val nextBatchChunkMs = if (isDirectTranslate) {
                DIRECT_TRANSLATE_BATCH_MS
            } else {
                standardChunkMs
            }
            val prefetchLeadMs = if (isDirectTranslate) {
                45_000L
            } else {
                (standardChunkMs * 0.75).toLong()
            }
            var isFirstChunk = true

            while (isActive) {
                if (userPausedManually) {
                    if (_uiState.value.isAiPausedForLoading) {
                        _uiState.update { it.copy(isAiPausedForLoading = false, aiLoadingStatus = null) }
                    }
                    delay(320L)
                    continue
                }

                val state = _uiState.value
                val uriStr = state.videoUri
                if (uriStr.isBlank()) break
                val dur = state.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)

                val activeRange = synchronized(coveredRanges) {
                    coveredRanges.firstOrNull { pos in it.first until it.last }
                }

                if (activeRange == null) {
                    val pendingRangeJob = synchronized(inFlightJobs) {
                        inFlightJobs.entries.firstOrNull { pos in it.key.first until it.key.last }
                    }

                    val wasFirstChunk = isFirstChunk
                    val targetLen = firstBurstChunkMs
                    isFirstChunk = false
                    val chunkStart = pos
                    val chunkEnd = pendingRangeJob?.key?.last ?: computeNextChunkEnd(chunkStart, targetLen, coveredRanges, dur)
                    val chunkDuration = (chunkEnd - chunkStart).coerceAtLeast(1_500L)

                    val shouldResumeAfterLoad = !userPausedManually && (exoPlayer.isPlaying || exoPlayer.playWhenReady || wasFirstChunk)
                    exoPlayer.pause()

                    val t1 = formatTime(pendingRangeJob?.key?.first ?: chunkStart)
                    val t2 = formatTime((pendingRangeJob?.key?.last ?: (chunkStart + chunkDuration)))
                    _uiState.update {
                        it.copy(
                            isAiPausedForLoading = true,
                            aiLoadingStatus = currentStrings.loadingTranscribe(t1, t2),
                            aiErrorMessage = null
                        )
                    }

                    val success = if (pendingRangeJob != null) {
                        pendingRangeJob.value.join()
                        synchronized(coveredRanges) {
                            coveredRanges.any { pos in it.first until it.last }
                        }
                    } else if (isDirectTranslate) {
                        processDirectTranslateWindow(Uri.parse(uriStr), chunkStart, chunkDuration)
                    } else {
                        processChunk(Uri.parse(uriStr), chunkStart, chunkDuration)
                    }

                    _uiState.update {
                        it.copy(
                            isAiPausedForLoading = false,
                            aiLoadingStatus = null
                        )
                    }

                    if (!success) {
                        stopAiModes()
                        break
                    }
                    if (!userPausedManually && shouldResumeAfterLoad) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                } else {
                    val nextStart = activeRange.last
                    val remainingInRange = activeRange.last - pos
                    val hasMoreVideo = dur == Long.MAX_VALUE || nextStart < dur - 500L
                    val alreadyCompleted = synchronized(coveredRanges) {
                        coveredRanges.any { nextStart in it.first until it.last }
                    }
                    val alreadyInFlight = synchronized(transcribingRanges) {
                        transcribingRanges.any { nextStart in it.first until it.last }
                    }
                    if (hasMoreVideo &&
                        remainingInRange <= prefetchLeadMs &&
                        !alreadyCompleted &&
                        !alreadyInFlight
                    ) {
                        val nextEnd = computeNextChunkEnd(nextStart, nextBatchChunkMs, coveredRanges, dur)
                        val nextDur = (nextEnd - nextStart).coerceAtLeast(1_500L)
                        val nextRange = nextStart..(nextStart + nextDur)
                        val job = launch {
                            if (isDirectTranslate) {
                                processDirectTranslateWindow(Uri.parse(uriStr), nextStart, nextDur)
                            } else {
                                processChunk(Uri.parse(uriStr), nextStart, nextDur)
                            }
                        }
                        synchronized(inFlightJobs) {
                            inFlightJobs[nextRange] = job
                        }
                        job.invokeOnCompletion {
                            synchronized(inFlightJobs) { inFlightJobs.remove(nextRange) }
                        }
                    }
                }
                delay(320L)
            }
        }
    }

    private fun computeNextChunkEnd(
        startMs: Long,
        chunkMs: Long,
        completed: List<LongRange>,
        durationMs: Long
    ): Long {
        val nextCoveredStart = synchronized(completed) {
            completed.mapNotNull { r -> if (r.first > startMs) r.first else null }.minOrNull()
        } ?: Long.MAX_VALUE
        val rawEnd = minOf(startMs + chunkMs, nextCoveredStart, durationMs)
        return rawEnd.coerceAtLeast((startMs + 1_500L).coerceAtMost(durationMs))
    }

    private fun mergeRange(ranges: MutableList<LongRange>, newRange: LongRange, mergeGapMs: Long = 500L) {
        synchronized(ranges) {
            val sorted = buildList<LongRange> {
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

    /**
     * 1-Pass Translate pipeline:
     * 1. Transcribes the entire window (15s on startup/seek, 60s on subsequent batches) in clean <=20s STT slices
     *    WITHOUT sending per-chunk translation API calls.
     * 2. Sends ALL transcribed cues from the full window in ONE single batch call to the translation model
     *    (e.g. gemini-3.5-flash-lite), dramatically reducing translation RPM usage.
     */
    private suspend fun processDirectTranslateWindow(
        uri: Uri,
        windowStartMs: Long,
        windowDurationMs: Long
    ): Boolean {
        val targetRange = windowStartMs..(windowStartMs + windowDurationMs)
        val skip = synchronized(translatedRanges) {
            translatedRanges.any { windowStartMs in it.first until it.last }
        } || synchronized(transcribingRanges) {
            transcribingRanges.any { windowStartMs in it.first until it.last }
        }
        if (skip) return true

        synchronized(transcribingRanges) { transcribingRanges.add(targetRange) }

        try {
            val curSettings = _settings.value
            val subChunks = buildWindowSubChunks(windowStartMs, windowDurationMs)
            var lastSttMeta: AiExecutionMeta? = null

            for ((idx, subRange) in subChunks.withIndex()) {
                val subStart = subRange.first
                val subDur = (subRange.last - subRange.first).coerceAtLeast(500L)

                val alreadyTranscribed = synchronized(transcribedRanges) {
                    transcribedRanges.any { subStart in it.first until it.last }
                }
                if (alreadyTranscribed) continue

                val pcmRes = AudioChunkExtractor.extractPcm16kMono(appContext, uri, subStart, subDur)
                if (pcmRes.isFailure) {
                    val errMsg = pcmRes.exceptionOrNull()?.localizedMessage ?: currentStrings.noAudioTrack
                    if (idx > 0 && "no audio data" in errMsg.lowercase()) {
                        // Reached EOF near tail of stream; proceed to translate collected cues
                        break
                    }
                    _uiState.update { it.copy(aiErrorMessage = errMsg) }
                    return false
                }

                val pcmBytes = pcmRes.getOrThrow()
                val sttRes = geminiClient.transcribeAudioChunk(
                    pcm16kBytes = pcmBytes,
                    compressedRestAudioProvider = { AudioChunkExtractor.compressPcmToFastRestAudio(appContext, pcmBytes) },
                    chunkStartMs = subStart,
                    chunkDurationMs = subDur,
                    settings = curSettings,
                    directTranslateLanguage = null
                )
                if (sttRes.isFailure) {
                    _uiState.update {
                        it.copy(aiErrorMessage = sttRes.exceptionOrNull()?.localizedMessage ?: currentStrings.noEnabledApiKey)
                    }
                    return false
                }

                val sttResult = sttRes.getOrThrow()
                lastSttMeta = sttResult.meta
                mergeRange(transcribedRanges, subRange)
                if (sttResult.cues.isNotEmpty()) {
                    val mergedTranscript = (_uiState.value.aiTranscribedCues + sttResult.cues)
                        .distinctBy { "${it.startMs}_${it.text}" }
                        .sortedBy { it.startMs }
                    _uiState.update {
                        it.copy(
                            aiTranscribedCues = mergedTranscript,
                            aiLastMeta = sttResult.meta
                        )
                    }
                }
            }

            val windowEndMs = windowStartMs + windowDurationMs
            val cuesToTranslate = _uiState.value.aiTranscribedCues
                .filter { it.startMs in windowStartMs until windowEndMs }

            if (cuesToTranslate.isNotEmpty()) {
                val tlRes = geminiClient.translateCueBatch(
                    cues = cuesToTranslate,
                    targetLanguage = curSettings.defaultTargetLanguage,
                    settings = curSettings
                )
                if (tlRes.isFailure) {
                    _uiState.update {
                        it.copy(aiErrorMessage = tlRes.exceptionOrNull()?.localizedMessage ?: currentStrings.noEnabledApiKey)
                    }
                    return false
                }
                val tlResult = tlRes.getOrThrow()
                val mergedTranslated = (_uiState.value.aiTranslatedCues + tlResult.cues)
                    .distinctBy { "${it.startMs}_${it.text}" }
                    .sortedBy { it.startMs }
                val combinedMeta = if (lastSttMeta != null) {
                    AiExecutionMeta(
                        modelUsed = "${lastSttMeta!!.modelUsed} → ${tlResult.meta.modelUsed}",
                        keyLabelUsed = tlResult.meta.keyLabelUsed
                    )
                } else {
                    tlResult.meta
                }
                _uiState.update {
                    it.copy(
                        aiTranslatedCues = mergedTranslated,
                        aiLastMeta = combinedMeta,
                        subtitleSource = SubtitleSourceType.AI_TRANSLATED
                    )
                }
                refreshActiveSubtitle()
            }

            mergeRange(translatedRanges, targetRange)
            return true
        } finally {
            synchronized(transcribingRanges) { transcribingRanges.remove(targetRange) }
        }
    }

    private suspend fun processChunk(
        uri: Uri,
        chunkStartMs: Long,
        chunkDurationMs: Long
    ): Boolean {
        val targetRange = chunkStartMs..(chunkStartMs + chunkDurationMs)

        val skip = synchronized(transcribedRanges) {
            transcribedRanges.any { chunkStartMs in it.first until it.last }
        } || synchronized(transcribingRanges) {
            transcribingRanges.any { chunkStartMs in it.first until it.last }
        }
        if (skip) return true

        synchronized(transcribingRanges) { transcribingRanges.add(targetRange) }

        try {
            val pcmRes = AudioChunkExtractor.extractPcm16kMono(appContext, uri, chunkStartMs, chunkDurationMs)
            if (pcmRes.isFailure) {
                _uiState.update {
                    it.copy(aiErrorMessage = pcmRes.exceptionOrNull()?.localizedMessage ?: currentStrings.noAudioTrack)
                }
                return false
            }
            val pcmBytes = pcmRes.getOrThrow()
            val curSettings = _settings.value
            val directLang = if (_uiState.value.isDirectTranslateTranscribe) {
                curSettings.defaultTargetLanguage
            } else {
                null
            }
            val res = geminiClient.transcribeAudioChunk(
                pcm16kBytes = pcmBytes,
                compressedRestAudioProvider = { AudioChunkExtractor.compressPcmToFastRestAudio(appContext, pcmBytes) },
                chunkStartMs = chunkStartMs,
                chunkDurationMs = chunkDurationMs,
                settings = curSettings,
                directTranslateLanguage = directLang
            )
            if (res.isFailure) {
                _uiState.update {
                    it.copy(aiErrorMessage = res.exceptionOrNull()?.localizedMessage ?: currentStrings.noEnabledApiKey)
                }
                return false
            }
            val result = res.getOrThrow()
            mergeRange(transcribedRanges, targetRange)
            if (directLang != null) {
                val merged = (_uiState.value.aiTranslatedCues + result.cues)
                    .distinctBy { "${it.startMs}_${it.text}" }
                    .sortedBy { it.startMs }
                _uiState.update {
                    it.copy(
                        aiTranslatedCues = merged,
                        aiLastMeta = result.meta,
                        subtitleSource = SubtitleSourceType.AI_TRANSLATED
                    )
                }
            } else {
                val merged = (_uiState.value.aiTranscribedCues + result.cues)
                    .distinctBy { "${it.startMs}_${it.text}" }
                    .sortedBy { it.startMs }
                _uiState.update {
                    it.copy(
                        aiTranscribedCues = merged,
                        aiLastMeta = result.meta,
                        subtitleSource = SubtitleSourceType.AI_TRANSCRIBED
                    )
                }
            }
            refreshActiveSubtitle()
            return true
        } finally {
            synchronized(transcribingRanges) { transcribingRanges.remove(targetRange) }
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
                    _uiState.update {
                        it.copy(
                            aiTranslatedCues = partialCues,
                            aiLastMeta = meta,
                            subtitleSource = SubtitleSourceType.AI_TRANSLATED
                        )
                    }
                    refreshActiveSubtitle()
                }
            )
            if (res.isSuccess) {
                val result = res.getOrThrow()
                _uiState.update {
                    it.copy(
                        isTranslatingSubtitles = false,
                        aiTranslatedCues = result.cues,
                        aiLastMeta = result.meta,
                        subtitleSource = SubtitleSourceType.AI_TRANSLATED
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
        const val DIRECT_TRANSLATE_INITIAL_BURST_MS = 15_000L
        const val DIRECT_TRANSLATE_BATCH_MS = 60_000L
        const val DIRECT_TRANSLATE_STT_SUBCHUNK_MS = 20_000L

        fun buildWindowSubChunks(
            windowStartMs: Long,
            windowDurationMs: Long,
            subChunkMaxMs: Long = DIRECT_TRANSLATE_STT_SUBCHUNK_MS
        ): List<LongRange> {
            val result = mutableListOf<LongRange>()
            var cursor = windowStartMs
            val end = windowStartMs + windowDurationMs.coerceAtLeast(0L)
            while (cursor < end) {
                val sliceEnd = minOf(cursor + subChunkMaxMs, end)
                result.add(cursor..sliceEnd)
                cursor = sliceEnd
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
