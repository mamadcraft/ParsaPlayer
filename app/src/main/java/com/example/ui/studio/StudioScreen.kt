package com.example.ui.studio

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ai.PoolTelemetry
import com.example.data.local.StudioJob
import com.example.data.model.StudioJobStatus
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.NeumorphicIconOrb
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.player.formatTime
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(
    viewModel: StudioViewModel,
    onOpenSettings: () -> Unit,
    onNavigateHome: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()

    var showLibraryPicker by remember { mutableStateOf(false) }
    var pendingStopJob by remember { mutableStateOf<StudioJob?>(null) }
    var pendingDeleteJob by remember { mutableStateOf<StudioJob?>(null) }

    val needsNotifPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var hasNotifPermission by remember {
        mutableStateOf(
            !needsNotifPerm || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPermission = granted
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.selectVideoFromUri(it) }
    }

    val quickLanguages = listOf(
        strings.colloquialFaPreset,
        "English",
        "العربية",
        "Français",
        "Español"
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = strings.studioHeader,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    Box(modifier = Modifier.padding(end = 8.dp)) {
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.Settings,
                            contentDescription = strings.settings,
                            onClick = onOpenSettings,
                            size = 38.dp,
                            iconSize = 19.dp,
                            modifier = Modifier.testTag("studio_settings_button")
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        bottomBar = {
            ParsaMainBottomBar(
                currentTab = MainNavTab.STUDIO,
                onSelectLibrary = onNavigateHome,
                onSelectStudio = {}
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 700.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Notification Permission Card on Android 13+
                if (needsNotifPerm && !hasNotifPermission) {
                    item {
                        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.NotificationsActive,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = strings.studioNotificationPermissionHint,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                    shape = CircleShape,
                                    modifier = Modifier.testTag("studio_grant_notif_button")
                                ) {
                                    Text(strings.grantNotificationPermission, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                // Missing API key warning
                if (settings.apiKeys.none { it.enabled && it.key.isNotBlank() }) {
                    item {
                        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = strings.noApiKeyTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = strings.noApiKeyBody,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(onClick = onOpenSettings, shape = CircleShape) {
                                    Text(strings.settings, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                // Feedback / Save Banner
                if (!uiState.statusBannerMessage.isNullOrBlank()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = uiState.statusBannerMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = viewModel::dismissBanner) {
                                    Icon(Icons.Rounded.Close, contentDescription = strings.cancel)
                                }
                            }
                        }
                    }
                }

                // New Job Composer Card
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = strings.studioSubtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        documentPickerLauncher.launch(
                                            arrayOf("video/*", "application/x-mpegURL", "application/ogg")
                                        )
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("studio_pick_file_button")
                                ) {
                                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.pickVideoForStudio, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }

                                OutlinedButton(
                                    onClick = {
                                        viewModel.refreshDeviceVideos()
                                        showLibraryPicker = true
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("studio_pick_library_button")
                                ) {
                                    Icon(Icons.Rounded.VideoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.fromDeviceLibrary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            if (uiState.selectedVideoTitle.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Movie,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = uiState.selectedVideoTitle,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }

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
                                        Icons.Rounded.Translate,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = strings.studioTranslateSwitch,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
                                Switch(
                                    checked = uiState.translateEnabled,
                                    onCheckedChange = viewModel::setTranslateEnabled
                                )
                            }

                            if (uiState.translateEnabled) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    quickLanguages.forEach { lang ->
                                        FilterChip(
                                            selected = uiState.targetLanguageDraft == lang,
                                            onClick = { viewModel.setTargetLanguage(lang) },
                                            label = { Text(lang, maxLines = 1, softWrap = false) }
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = uiState.targetLanguageDraft,
                                    onValueChange = viewModel::setTargetLanguage,
                                    label = { Text(strings.targetLanguageLabel) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Button(
                                onClick = {
                                    if (needsNotifPerm && !hasNotifPermission) {
                                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    viewModel.startBatchJob()
                                },
                                enabled = uiState.selectedVideoUri.isNotBlank() && !uiState.isCreatingJob,
                                shape = CircleShape,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("studio_start_job_button")
                            ) {
                                if (uiState.isCreatingJob) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(strings.studioStartJob, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                // Studio Job History & Live Tasks
                items(jobs, key = { it.id }) { job ->
                    StudioJobCard(
                        job = job,
                        telemetry = if (job.status == StudioJobStatus.RUNNING) telemetry else null,
                        onResume = {
                            if (needsNotifPerm && !hasNotifPermission) {
                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            viewModel.resumeJob(job.id)
                        },
                        onPause = { viewModel.pauseJob(job.id) },
                        onStop = { pendingStopJob = job },
                        onDownloadOriginal = { viewModel.downloadOriginalSubtitles(job) },
                        onDownloadTranslated = { viewModel.downloadTranslatedSubtitles(job) },
                        onDelete = { pendingDeleteJob = job }
                    )
                }
            }
        }
    }

    if (showLibraryPicker) {
        AlertDialog(
            onDismissRequest = { showLibraryPicker = false },
            title = { Text(strings.selectFromDeviceTitle) },
            text = {
                if (uiState.deviceVideos.isEmpty()) {
                    Text(strings.noFoldersFound, style = MaterialTheme.typography.bodyMedium)
                } else {
                    LazyColumn(
                        modifier = Modifier.height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(uiState.deviceVideos, key = { it.mediaStoreId }) { item ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.selectVideoFromDevice(item)
                                        showLibraryPicker = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(Icons.Rounded.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${formatTime(item.durationMs)} • ${item.bucketName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLibraryPicker = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }
    pendingStopJob?.let { targetJob ->
        AlertDialog(
            onDismissRequest = { pendingStopJob = null },
            title = { Text(strings.studioConfirmStopTitle) },
            text = { Text("${strings.studioConfirmStopBody}\n\n${targetJob.videoTitle}") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.cancelJob(targetJob.id)
                        pendingStopJob = null
                    },
                    modifier = Modifier.testTag("confirm_stop_job_button")
                ) {
                    Text(strings.confirmAction, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingStopJob = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }

    pendingDeleteJob?.let { targetJob ->
        AlertDialog(
            onDismissRequest = { pendingDeleteJob = null },
            title = { Text(strings.studioConfirmDeleteTitle) },
            text = { Text("${strings.studioConfirmDeleteBody}\n\n${targetJob.videoTitle}") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteJob(targetJob.id)
                        pendingDeleteJob = null
                    },
                    modifier = Modifier.testTag("confirm_delete_job_button")
                ) {
                    Text(strings.confirmAction, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteJob = null }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun StudioJobCard(
    job: StudioJob,
    telemetry: PoolTelemetry?,
    onResume: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onDownloadOriginal: () -> Unit,
    onDownloadTranslated: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    val statusText = when (job.status) {
        StudioJobStatus.QUEUED -> strings.studioStatusQueued
        StudioJobStatus.RUNNING -> strings.studioStatusRunning
        StudioJobStatus.PAUSED -> strings.studioStatusPaused
        StudioJobStatus.COMPLETED -> strings.studioStatusCompleted
        StudioJobStatus.FAILED -> strings.studioStatusFailed
        StudioJobStatus.CANCELLED -> strings.studioStatusCancelled
    }
    val statusColor = when (job.status) {
        StudioJobStatus.COMPLETED -> Color(0xFF10B981)
        StudioJobStatus.RUNNING, StudioJobStatus.QUEUED -> MaterialTheme.colorScheme.primary
        StudioJobStatus.FAILED -> Color(0xFFF59E0B)
        StudioJobStatus.PAUSED, StudioJobStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = job.videoTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = statusColor,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("studio_delete_${job.id}")
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = strings.delete,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            LinearProgressIndicator(
                progress = { job.overallProgressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Text(
                text = strings.studioChunksProgress(
                    job.completedTranscribeChunks.size,
                    job.completedTranslateChunks.size,
                    job.effectiveTotalChunks,
                    job.translateEnabled
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (job.translateEnabled) {
                Text(
                    text = job.targetLanguage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (telemetry != null && telemetry.totalSlots > 0) {
                Text(
                    text = strings.studioActiveEngines(telemetry.activeSlots, telemetry.totalSlots),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (telemetry.coolingDownSlots > 0 || !job.lastError.isNullOrBlank()) {
                    Text(
                        text = job.lastError ?: strings.studioRetryingInfo,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFF59E0B),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else if (!job.lastError.isNullOrBlank() && job.status != StudioJobStatus.COMPLETED) {
                Text(
                    text = job.lastError,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFF59E0B),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isRunning = job.status == StudioJobStatus.RUNNING || job.status == StudioJobStatus.QUEUED
                if (isRunning) {
                    OutlinedButton(
                        onClick = onPause,
                        shape = CircleShape,
                        modifier = Modifier.testTag("studio_toggle_job_${job.id}")
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.studioPauseJob, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onStop,
                        shape = CircleShape
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.studioStopJob, maxLines = 1, softWrap = false)
                    }
                } else if (job.status != StudioJobStatus.COMPLETED) {
                    Button(
                        onClick = onResume,
                        shape = CircleShape,
                        modifier = Modifier.testTag("studio_toggle_job_${job.id}")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.studioResumeJob, maxLines = 1, softWrap = false)
                    }
                }

                OutlinedButton(
                    onClick = onDownloadOriginal,
                    enabled = job.transcribedCues.isNotEmpty(),
                    shape = CircleShape,
                    modifier = Modifier.testTag("studio_download_original_${job.id}")
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.studioDownloadOriginalSrt, maxLines = 1, softWrap = false)
                }

                if (job.translateEnabled || job.translatedCues.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onDownloadTranslated,
                        enabled = job.translatedCues.isNotEmpty(),
                        shape = CircleShape,
                        modifier = Modifier.testTag("studio_download_translated_${job.id}")
                    ) {
                        Icon(Icons.Rounded.Translate, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.studioDownloadTranslatedSrt, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

enum class MainNavTab {
    LIBRARY,
    STUDIO
}

@Composable
fun ParsaMainBottomBar(
    currentTab: MainNavTab,
    onSelectLibrary: () -> Unit,
    onSelectStudio: () -> Unit
) {
    val strings = LocalAppStrings.current
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
    ) {
        NavigationBarItem(
            selected = currentTab == MainNavTab.LIBRARY,
            onClick = onSelectLibrary,
            icon = { Icon(Icons.Rounded.VideoLibrary, contentDescription = strings.libraryTab) },
            label = { Text(strings.libraryTab, maxLines = 1, softWrap = false) },
            modifier = Modifier.testTag("nav_library_tab")
        )
        NavigationBarItem(
            selected = currentTab == MainNavTab.STUDIO,
            onClick = onSelectStudio,
            icon = { Icon(Icons.Rounded.Subtitles, contentDescription = strings.studioTab) },
            label = { Text(strings.studioTab, maxLines = 1, softWrap = false) },
            modifier = Modifier.testTag("nav_studio_tab")
        )
    }
}
