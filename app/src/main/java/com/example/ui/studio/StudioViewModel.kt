package com.example.ui.studio

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ai.PoolTelemetry
import com.example.data.local.StudioJob
import com.example.data.media.DeviceVideoItem
import com.example.data.media.DeviceVideoScanner
import com.example.data.model.AppSettings
import com.example.data.subtitle.SubtitleExporter
import com.example.studio.StudioCoordinator
import com.example.ui.i18n.stringsFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StudioUiState(
    val selectedVideoUri: String = "",
    val selectedVideoTitle: String = "",
    val translateEnabled: Boolean = true,
    val targetLanguageDraft: String = "",
    val deviceVideos: List<DeviceVideoItem> = emptyList(),
    val isCreatingJob: Boolean = false,
    val statusBannerMessage: String? = null
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val coordinator = StudioCoordinator.getInstance(appContext)

    val jobs: StateFlow<List<StudioJob>> = coordinator.jobsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val settings: StateFlow<AppSettings> = coordinator.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AppSettings()
        )

    val telemetry: StateFlow<PoolTelemetry> = coordinator.telemetry

    private val _uiState = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settings.collect { loaded ->
                if (_uiState.value.targetLanguageDraft.isBlank()) {
                    _uiState.update { it.copy(targetLanguageDraft = loaded.defaultTargetLanguage) }
                }
            }
        }
        refreshDeviceVideos()
    }

    fun refreshDeviceVideos() {
        if (!DeviceVideoScanner.hasVideoPermission(appContext)) return
        viewModelScope.launch {
            val folders = DeviceVideoScanner.scanDeviceVideos(appContext)
            _uiState.update { it.copy(deviceVideos = folders.flatMap { f -> f.videos }) }
        }
    }

    fun selectVideoFromUri(uri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val title = resolveFileName(uri) ?: uri.lastPathSegment ?: "Video"
        _uiState.update {
            it.copy(
                selectedVideoUri = uri.toString(),
                selectedVideoTitle = title,
                statusBannerMessage = null
            )
        }
    }

    fun selectVideoFromDevice(item: DeviceVideoItem) {
        _uiState.update {
            it.copy(
                selectedVideoUri = item.uri.toString(),
                selectedVideoTitle = item.displayName,
                statusBannerMessage = null
            )
        }
    }

    fun setTranslateEnabled(enabled: Boolean) {
        _uiState.update { it.copy(translateEnabled = enabled) }
    }

    fun setTargetLanguage(lang: String) {
        _uiState.update { it.copy(targetLanguageDraft = lang) }
    }

    fun startBatchJob() {
        val state = _uiState.value
        if (state.selectedVideoUri.isBlank() || state.isCreatingJob) return

        val curSettings = settings.value
        val strings = stringsFor(curSettings.uiLanguage)
        if (curSettings.apiKeys.none { it.enabled && it.key.isNotBlank() }) {
            _uiState.update { it.copy(statusBannerMessage = strings.noEnabledApiKey) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isCreatingJob = true, statusBannerMessage = null) }
            runCatching {
                coordinator.createAndStartJob(
                    videoUri = state.selectedVideoUri,
                    videoTitle = state.selectedVideoTitle.ifBlank { "Video" },
                    translateEnabled = state.translateEnabled,
                    targetLanguage = state.targetLanguageDraft.ifBlank { curSettings.defaultTargetLanguage }
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBannerMessage = err.localizedMessage ?: "Error")
                }
            }
            _uiState.update { it.copy(isCreatingJob = false) }
        }
    }

    fun resumeJob(jobId: String) {
        val strings = stringsFor(settings.value.uiLanguage)
        if (settings.value.apiKeys.none { it.enabled && it.key.isNotBlank() }) {
            _uiState.update { it.copy(statusBannerMessage = strings.noEnabledApiKey) }
            return
        }
        coordinator.startOrResumeJob(jobId)
    }

    fun pauseJob(jobId: String) {
        coordinator.pauseJob(jobId)
    }

    fun cancelJob(jobId: String) {
        coordinator.cancelJob(jobId)
    }

    fun deleteJob(jobId: String) {
        coordinator.deleteJob(jobId)
    }

    fun downloadOriginalSubtitles(job: StudioJob) {
        val strings = stringsFor(settings.value.uiLanguage)
        if (job.transcribedCues.isEmpty()) {
            _uiState.update { it.copy(statusBannerMessage = strings.studioNoCuesYet) }
            return
        }
        viewModelScope.launch {
            val res = SubtitleExporter.saveSingleTrackToDownloads(
                context = appContext,
                videoTitle = job.videoTitle,
                cues = job.transcribedCues,
                fileSuffix = "original"
            )
            res.onSuccess { fileName ->
                _uiState.update {
                    it.copy(statusBannerMessage = strings.studioSavedToDownloads(fileName))
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBannerMessage = err.localizedMessage ?: "Save failed")
                }
            }
        }
    }

    fun downloadTranslatedSubtitles(job: StudioJob) {
        val strings = stringsFor(settings.value.uiLanguage)
        if (job.translatedCues.isEmpty()) {
            _uiState.update { it.copy(statusBannerMessage = strings.studioNoCuesYet) }
            return
        }
        viewModelScope.launch {
            val res = SubtitleExporter.saveSingleTrackToDownloads(
                context = appContext,
                videoTitle = job.videoTitle,
                cues = job.translatedCues,
                fileSuffix = "translated"
            )
            res.onSuccess { fileName ->
                _uiState.update {
                    it.copy(statusBannerMessage = strings.studioSavedToDownloads(fileName))
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBannerMessage = err.localizedMessage ?: "Save failed")
                }
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    private fun resolveFileName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
