package com.example.ui.home

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.RecentVideoEntity
import com.example.data.media.DeviceVideoItem
import com.example.data.media.DeviceVideoScanner
import com.example.data.media.VideoFolder
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.NeumorphicIconOrb
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.player.formatTime
import com.example.ui.studio.MainNavTab
import com.example.ui.studio.ParsaMainBottomBar
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenVideo: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenStudio: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val recentVideos by viewModel.recentVideos.collectAsStateWithLifecycle()

    var showSearch by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var streamUrlInput by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionResult(granted)
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            viewModel.persistUriPermissionAndRecord(it)
            onOpenVideo(it.toString())
        }
    }

    // Prompt system video access permission automatically on first launch if not granted
    LaunchedEffect(Unit) {
        if (!DeviceVideoScanner.hasVideoPermission(context)) {
            permissionLauncher.launch(DeviceVideoScanner.requiredVideoPermission())
        } else {
            viewModel.refreshDeviceVideos()
        }
    }

    // Handle Back button when inside a folder
    BackHandler(enabled = uiState.selectedFolderId != null) {
        viewModel.selectFolder(null)
    }

    val recentProgressMap = remember(recentVideos) {
        recentVideos.associateBy { it.uriString }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (uiState.selectedFolder != null) {
                        IconButton(onClick = { viewModel.selectFolder(null) }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = strings.back)
                        }
                    }
                },
                title = {
                    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    if (uiState.selectedFolder == null) {
                        Image(
                            painter = painterResource(
                                id = if (isDarkTheme) {
                                    R.drawable.logo_wordmark_dark
                                } else {
                                    R.drawable.logo_wordmark_light
                                }
                            ),
                            contentDescription = strings.appName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .height(30.dp)
                                .widthIn(max = 152.dp)
                        )
                    } else {
                        Text(
                            text = uiState.selectedFolder?.name ?: strings.appName,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        NeumorphicIconOrb(
                            icon = if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = strings.searchVideosHint,
                            onClick = {
                                showSearch = !showSearch
                                if (!showSearch) viewModel.setSearchQuery("")
                            },
                            size = 38.dp,
                            iconSize = 19.dp,
                            isActive = showSearch
                        )
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.FolderOpen,
                            contentDescription = strings.filesButton,
                            onClick = {
                                documentPickerLauncher.launch(arrayOf("video/*", "application/x-mpegURL", "application/ogg"))
                            },
                            size = 38.dp,
                            iconSize = 19.dp,
                            modifier = Modifier.testTag("pick_video_file_button")
                        )
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.Link,
                            contentDescription = strings.urlButton,
                            onClick = { showUrlDialog = true },
                            size = 38.dp,
                            iconSize = 19.dp,
                            modifier = Modifier.testTag("open_url_button")
                        )
                        NeumorphicIconOrb(
                            icon = Icons.Rounded.Settings,
                            contentDescription = strings.settings,
                            onClick = onOpenSettings,
                            size = 38.dp,
                            iconSize = 19.dp,
                            modifier = Modifier.testTag("home_settings_button")
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        bottomBar = {
            ParsaMainBottomBar(
                currentTab = MainNavTab.LIBRARY,
                onSelectLibrary = {},
                onSelectStudio = onOpenStudio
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
                // Search Bar
                item {
                    AnimatedVisibility(visible = showSearch, enter = fadeIn(), exit = fadeOut()) {
                        OutlinedTextField(
                            value = uiState.searchQuery,
                            onValueChange = viewModel::setSearchQuery,
                            placeholder = { Text(strings.searchVideosHint, maxLines = 1) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Recent Videos Strip (visible on root view when non-empty and not searching)
                if (uiState.selectedFolder == null && uiState.searchQuery.isBlank() && recentVideos.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(strings.recentTitle, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }

                    item {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(recentVideos, key = { it.uriString }) { video ->
                                RecentHorizontalCard(
                                    video = video,
                                    onClick = { onOpenVideo(video.uriString) },
                                    onDelete = { viewModel.deleteRecentVideo(video.uriString) }
                                )
                            }
                        }
                    }
                }

                // Folder Browser / Search Results
                if (!uiState.hasPermission) {
                    item {
                        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                NeumorphicIconOrb(
                                    icon = Icons.Rounded.VideoLibrary,
                                    contentDescription = strings.permissionTitle,
                                    onClick = { permissionLauncher.launch(DeviceVideoScanner.requiredVideoPermission()) },
                                    size = 56.dp,
                                    iconSize = 28.dp,
                                    isActive = true
                                )
                                Text(strings.permissionTitle, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    strings.permissionSubtitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        permissionLauncher.launch(DeviceVideoScanner.requiredVideoPermission())
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier.testTag("grant_video_permission_button")
                                ) {
                                    Text(strings.grantPermission, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                } else if (uiState.isScanning) {
                    item {
                        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(strings.scanningVideos, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                } else {
                    val query = uiState.searchQuery.trim().lowercase()
                    if (query.isNotEmpty()) {
                        val filtered = uiState.allVideos.filter {
                            it.displayName.lowercase().contains(query) ||
                                it.bucketName.lowercase().contains(query)
                        }
                        if (filtered.isEmpty()) {
                            item {
                                EmptyDeviceState(strings.noFoldersFound)
                            }
                        } else {
                            items(filtered, key = { it.mediaStoreId }) { item ->
                                DeviceVideoRowCard(
                                    video = item,
                                    recentRecord = recentProgressMap[item.uri.toString()],
                                    onClick = { onOpenVideo(item.uri.toString()) }
                                )
                            }
                        }
                    } else if (uiState.selectedFolder != null) {
                        val folderVideos = uiState.selectedFolder?.videos.orEmpty()
                        items(folderVideos, key = { it.mediaStoreId }) { item ->
                            DeviceVideoRowCard(
                                video = item,
                                recentRecord = recentProgressMap[item.uri.toString()],
                                onClick = { onOpenVideo(item.uri.toString()) }
                            )
                        }
                    } else {
                        // Folders Header
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text(strings.foldersTitle, style = MaterialTheme.typography.titleMedium)
                                }
                                IconButton(onClick = { viewModel.refreshDeviceVideos() }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        if (uiState.folders.isEmpty()) {
                            item { EmptyDeviceState(strings.noFoldersFound) }
                        } else {
                            items(uiState.folders, key = { it.bucketId }) { folder ->
                                FolderGlassCard(
                                    folder = folder,
                                    countLabel = strings.videosCount(folder.videos.size),
                                    onClick = { viewModel.selectFolder(folder.bucketId) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUrlDialog) {
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text(strings.openUrlTitle) },
            text = {
                OutlinedTextField(
                    value = streamUrlInput,
                    onValueChange = { streamUrlInput = it },
                    label = { Text(strings.streamUrlHint) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = streamUrlInput.trim()
                        if (trimmed.isNotEmpty()) {
                            viewModel.recordStreamUrl(trimmed)
                            showUrlDialog = false
                            streamUrlInput = ""
                            onOpenVideo(trimmed)
                        }
                    }
                ) {
                    Text(strings.play, maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) {
                    Text(strings.cancel, maxLines = 1, softWrap = false)
                }
            }
        )
    }
}

@Composable
private fun FolderGlassCard(
    folder: VideoFolder,
    countLabel: String,
    onClick: () -> Unit
) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            NeumorphicIconOrb(
                icon = Icons.Rounded.Folder,
                contentDescription = folder.name,
                onClick = onClick,
                size = 48.dp,
                iconSize = 24.dp,
                isActive = false
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$countLabel • ${DeviceVideoScanner.formatFileSize(folder.totalSizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun DeviceVideoRowCard(
    video: DeviceVideoItem,
    recentRecord: RecentVideoEntity?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, key1 = video.mediaStoreId) {
        value = DeviceVideoScanner.loadThumbnail(context, video)
    }

    val resumeProgress = if (recentRecord != null && recentRecord.durationMs > 0L) {
        (recentRecord.lastPositionMs.toFloat() / recentRecord.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Video thumbnail box
                Box(
                    modifier = Modifier
                        .width(104.dp)
                        .height(62.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumbnail != null) {
                        Image(
                            bitmap = thumbnail!!,
                            contentDescription = video.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Movie,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xCC000000),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                    ) {
                        Text(
                            text = formatTime(video.durationMs),
                            style = MaterialTheme.typography.labelSmall.copy(color = Color.White),
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = video.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildList {
                        add(DeviceVideoScanner.formatFileSize(video.sizeBytes))
                        if (!video.resolution.isNullOrBlank()) add(video.resolution)
                    }.joinToString(" • ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            if (resumeProgress > 0.01f) {
                LinearProgressIndicator(
                    progress = { resumeProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RecentHorizontalCard(
    video: RecentVideoEntity,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    val progress = if (video.durationMs > 0L) {
        (video.lastPositionMs.toFloat() / video.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    LiquidGlassCard(
        modifier = Modifier.width(220.dp),
        onClick = onClick
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                NeumorphicIconOrb(
                    icon = Icons.Rounded.PlayArrow,
                    contentDescription = strings.play,
                    onClick = onClick,
                    size = 34.dp,
                    iconSize = 18.dp,
                    isActive = true
                )
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = strings.delete,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = video.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (video.durationMs > 0L) {
                Text(
                    text = "${formatTime(video.lastPositionMs)} / ${formatTime(video.durationMs)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EmptyDeviceState(message: String) {
    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Rounded.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(38.dp)
            )
            Text(message, style = MaterialTheme.typography.titleMedium)
        }
    }
}
