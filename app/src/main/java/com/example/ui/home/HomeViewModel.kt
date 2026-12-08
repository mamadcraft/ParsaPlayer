package com.example.ui.home

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.ParsaDatabase
import com.example.data.local.RecentVideoEntity
import com.example.data.local.RecentVideoRepository
import com.example.data.media.DeviceVideoItem
import com.example.data.media.DeviceVideoScanner
import com.example.data.media.VideoFolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val hasPermission: Boolean = false,
    val isScanning: Boolean = false,
    val folders: List<VideoFolder> = emptyList(),
    val selectedFolderId: String? = null,
    val searchQuery: String = ""
) {
    val allVideos: List<DeviceVideoItem>
        get() = folders.flatMap { it.videos }

    val selectedFolder: VideoFolder?
        get() = folders.find { it.bucketId == selectedFolderId }
}

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val repository = RecentVideoRepository(ParsaDatabase.getInstance(appContext).recentVideoDao())

    val recentVideos: StateFlow<List<RecentVideoEntity>> = repository.recentVideos
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _uiState = MutableStateFlow(
        HomeUiState(hasPermission = DeviceVideoScanner.hasVideoPermission(appContext))
    )
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        if (_uiState.value.hasPermission) {
            refreshDeviceVideos()
        }
    }

    fun onPermissionResult(granted: Boolean) {
        val actual = granted || DeviceVideoScanner.hasVideoPermission(appContext)
        _uiState.update { it.copy(hasPermission = actual) }
        if (actual) {
            refreshDeviceVideos()
        }
    }

    fun refreshDeviceVideos() {
        val permitted = DeviceVideoScanner.hasVideoPermission(appContext)
        _uiState.update { it.copy(hasPermission = permitted) }
        if (!permitted) return

        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true) }
            val scanned = DeviceVideoScanner.scanDeviceVideos(appContext)
            _uiState.update {
                it.copy(
                    isScanning = false,
                    folders = scanned
                )
            }
        }
    }

    fun selectFolder(bucketId: String?) {
        _uiState.update { it.copy(selectedFolderId = bucketId) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun persistUriPermissionAndRecord(uri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val title = resolveFileName(uri) ?: uri.lastPathSegment ?: "Video"
        viewModelScope.launch {
            repository.recordOpenedVideo(uri.toString(), title)
        }
    }

    fun recordStreamUrl(url: String) {
        val clean = url.trim()
        if (clean.isBlank()) return
        val title = Uri.parse(clean).lastPathSegment?.takeIf { it.isNotBlank() } ?: "Stream"
        viewModelScope.launch {
            repository.recordOpenedVideo(clean, title)
        }
    }

    fun deleteRecentVideo(uriString: String) {
        viewModelScope.launch {
            repository.deleteVideo(uriString)
        }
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
