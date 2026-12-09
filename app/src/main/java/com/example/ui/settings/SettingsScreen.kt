package com.example.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AiTaskType
import com.example.data.model.KeyHealthStatus
import com.example.data.model.ThemeMode
import com.example.ui.components.LiquidGlassCard
import com.example.ui.components.NeumorphicIconOrb
import com.example.ui.i18n.AppLanguage
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val strings = LocalAppStrings.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val testingKeyId by viewModel.testingKeyId.collectAsStateWithLifecycle()
    val testMessage by viewModel.testResultMessage.collectAsStateWithLifecycle()

    var showAddKeyDialog by remember { mutableStateOf(false) }
    var newKeyLabel by remember { mutableStateOf("") }
    var newKeyValue by remember { mutableStateOf("") }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val overlayPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        canDrawOverlays = Settings.canDrawOverlays(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var addModelTask by remember { mutableStateOf<AiTaskType?>(null) }
    var newModelName by remember { mutableStateOf("") }
    var editModelTarget by remember { mutableStateOf<Pair<AiTaskType, Int>?>(null) }
    var editModelNameDraft by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.settingsTitle, style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    Box(modifier = Modifier.padding(start = 8.dp)) {
                        NeumorphicIconOrb(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = strings.back,
                            onClick = onBack,
                            size = 40.dp,
                            iconSize = 20.dp,
                            modifier = Modifier.testTag("settings_back_button")
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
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
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. UI Language (System auto-detect + 5 languages)
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(strings.languageSection, style = MaterialTheme.typography.titleMedium)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                AppLanguage.entries.forEach { lang ->
                                    FilterChip(
                                        selected = settings.uiLanguage == lang,
                                        onClick = { viewModel.setUiLanguage(lang) },
                                        label = { Text(lang.nativeName, maxLines = 1, softWrap = false) },
                                        modifier = Modifier.testTag("lang_${lang.id}")
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Theme & 12 Accent Colors
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(strings.themeSection, style = MaterialTheme.typography.titleMedium)
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ThemeMode.entries.forEach { mode ->
                                    val label = when (mode) {
                                        ThemeMode.DARK -> strings.themeDark
                                        ThemeMode.LIGHT -> strings.themeLight
                                        ThemeMode.SYSTEM -> strings.themeSystem
                                    }
                                    FilterChip(
                                        selected = settings.themeMode == mode,
                                        onClick = { viewModel.setThemeMode(mode) },
                                        label = { Text(label, maxLines = 1, softWrap = false) },
                                        modifier = Modifier.testTag("theme_mode_${mode.id}")
                                    )
                                }
                            }

                            Text(strings.accentColorLabel, style = MaterialTheme.typography.labelLarge)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AccentPalette.entries.forEach { palette ->
                                    val isSelected = settings.accentPalette == palette
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .width(56.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { viewModel.setAccentPalette(palette) }
                                            .padding(vertical = 4.dp)
                                            .testTag("accent_palette_${palette.id}")
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(palette.primaryDark)
                                                .border(
                                                    width = if (isSelected) 3.dp else 1.dp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                                    shape = CircleShape
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    Icons.Rounded.Check,
                                                    contentDescription = palette.displayName,
                                                    tint = Color(0xFF04101A),
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = palette.displayName.substringBefore(" "),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Multi-Key API Manager
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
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
                                    Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text(strings.apiKeysTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = { showAddKeyDialog = true },
                                    shape = CircleShape,
                                    modifier = Modifier.testTag("add_api_key_button")
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.add, maxLines = 1, softWrap = false)
                                }
                            }

                            if (!testMessage.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = testMessage.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp)
                                    )
                                }
                            }

                            if (settings.apiKeys.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ) {
                                    Text(
                                        strings.noKeysSaved,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp)
                                    )
                                }
                            } else {
                                settings.apiKeys.forEachIndexed { idx, entry ->
                                    val masked = if (entry.key.length > 10) {
                                        "${entry.key.take(6)}••••${entry.key.takeLast(4)}"
                                    } else "••••"

                                    val statusColor = when (entry.lastStatus) {
                                        KeyHealthStatus.ACTIVE -> Color(0xFF10B981)
                                        KeyHealthStatus.RATE_LIMITED -> Color(0xFFF59E0B)
                                        KeyHealthStatus.INVALID -> Color(0xFFEF4444)
                                        KeyHealthStatus.READY -> MaterialTheme.colorScheme.primary
                                    }
                                    val statusText = when (entry.lastStatus) {
                                        KeyHealthStatus.ACTIVE -> strings.keyActive
                                        KeyHealthStatus.RATE_LIMITED -> strings.keyRateLimited
                                        KeyHealthStatus.INVALID -> strings.keyInvalid
                                        KeyHealthStatus.READY -> strings.keyReady
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(entry.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(
                                                        text = "$masked • $statusText",
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            color = statusColor
                                                        ),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Switch(
                                                    checked = entry.enabled,
                                                    onCheckedChange = { viewModel.toggleApiKeyEnabled(entry.id) }
                                                )
                                            }
                                            if (!entry.lastError.isNullOrBlank()) {
                                                Text(
                                                    text = entry.lastError,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.error,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row {
                                                    IconButton(
                                                        onClick = { viewModel.moveApiKey(idx, -1) },
                                                        enabled = idx > 0
                                                    ) {
                                                        Icon(Icons.Rounded.ArrowUpward, contentDescription = null)
                                                    }
                                                    IconButton(
                                                        onClick = { viewModel.moveApiKey(idx, +1) },
                                                        enabled = idx < settings.apiKeys.lastIndex
                                                    ) {
                                                        Icon(Icons.Rounded.ArrowDownward, contentDescription = null)
                                                    }
                                                    IconButton(onClick = { viewModel.deleteApiKey(entry.id) }) {
                                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = strings.delete)
                                                    }
                                                }
                                                OutlinedButton(
                                                    onClick = { viewModel.testApiKey(entry) },
                                                    enabled = testingKeyId != entry.id,
                                                    shape = CircleShape
                                                ) {
                                                    if (testingKeyId == entry.id) {
                                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                                    } else {
                                                        Text(strings.testConnection, maxLines = 1, softWrap = false)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Priority Model Lists per AI Task
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Rounded.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text(strings.modelPriorityTitle, style = MaterialTheme.typography.titleMedium)
                                }
                                IconButton(onClick = { viewModel.resetDefaultModels() }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = strings.defaultsLabel)
                                }
                            }

                            AiTaskType.entries.forEach { task ->
                                val taskTitle = when (task) {
                                    AiTaskType.TRANSCRIBE -> strings.taskTranscribe
                                    AiTaskType.SUBTITLE_TRANSLATE -> strings.taskSubtitleTranslate
                                }
                                val models = settings.modelPriorities.modelsFor(task)
                                HorizontalDivider()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(taskTitle, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                    TextButton(onClick = {
                                        newModelName = ""
                                        addModelTask = task
                                    }) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(strings.newModel, maxLines = 1, softWrap = false)
                                    }
                                }

                                models.forEachIndexed { idx, modelId ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = strings.priorityItem(idx + 1, modelId),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontWeight = FontWeight.SemiBold
                                                ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Row {
                                                IconButton(
                                                    onClick = {
                                                        editModelTarget = task to idx
                                                        editModelNameDraft = modelId
                                                    },
                                                    modifier = Modifier.testTag("edit_model_${task.name}_$idx")
                                                ) {
                                                    Icon(Icons.Rounded.Edit, contentDescription = strings.editModel, modifier = Modifier.size(18.dp))
                                                }
                                                IconButton(
                                                    onClick = { viewModel.moveModelPriority(task, idx, -1) },
                                                    enabled = idx > 0
                                                ) {
                                                    Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                                                }
                                                IconButton(
                                                    onClick = { viewModel.moveModelPriority(task, idx, +1) },
                                                    enabled = idx < models.lastIndex
                                                ) {
                                                    Icon(Icons.Rounded.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                                                }
                                                if (models.size > 1) {
                                                    IconButton(onClick = { viewModel.removeModelFromTask(task, modelId) }) {
                                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = strings.delete, modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. Default Target Language
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(strings.targetLanguageLabel, style = MaterialTheme.typography.titleMedium)
                            }

                            var langDraft by remember(settings.defaultTargetLanguage) {
                                mutableStateOf(settings.defaultTargetLanguage)
                            }
                            OutlinedTextField(
                                value = langDraft,
                                onValueChange = {
                                    langDraft = it
                                    viewModel.setDefaultTargetLanguage(it)
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // 6. Floating PiP Overlay Permission
                item {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                    strings.pipPermissionTitle,
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                            Text(
                                text = strings.pipPermissionBody,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (canDrawOverlays) strings.pipPermissionGranted else strings.pipPermissionNotGranted,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (canDrawOverlays) Color(0xFF10B981) else Color(0xFFF59E0B),
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        overlayPermLauncher.launch(intent)
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier.testTag("grant_pip_overlay_button")
                                ) {
                                    Text(
                                        text = if (canDrawOverlays) strings.settings else strings.grantOverlayPermission,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddKeyDialog) {
        AlertDialog(
            onDismissRequest = { showAddKeyDialog = false },
            title = { Text(strings.apiKeysTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newKeyLabel,
                        onValueChange = { newKeyLabel = it },
                        label = { Text(strings.keyLabelHint) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newKeyValue,
                        onValueChange = { newKeyValue = it },
                        label = { Text(strings.keyValueHint) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("api_key_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addApiKey(newKeyLabel, newKeyValue)
                        newKeyLabel = ""
                        newKeyValue = ""
                        showAddKeyDialog = false
                    },
                    modifier = Modifier.testTag("save_api_key_button")
                ) {
                    Text(strings.save, maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddKeyDialog = false }) {
                    Text(strings.cancel, maxLines = 1, softWrap = false)
                }
            }
        )
    }

    if (addModelTask != null) {
        AlertDialog(
            onDismissRequest = { addModelTask = null },
            title = { Text(strings.newModel) },
            text = {
                OutlinedTextField(
                    value = newModelName,
                    onValueChange = { newModelName = it },
                    label = { Text(strings.modelIdHint) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    addModelTask?.let { viewModel.addModelToTask(it, newModelName) }
                    addModelTask = null
                }) {
                    Text(strings.add, maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { addModelTask = null }) {
                    Text(strings.cancel, maxLines = 1, softWrap = false)
                }
            }
        )
    }

    if (editModelTarget != null) {
        AlertDialog(
            onDismissRequest = { editModelTarget = null },
            title = { Text(strings.editModel) },
            text = {
                OutlinedTextField(
                    value = editModelNameDraft,
                    onValueChange = { editModelNameDraft = it },
                    label = { Text(strings.modelIdHint) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_model_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        editModelTarget?.let { (task, index) ->
                            viewModel.renameModelInTask(task, index, editModelNameDraft)
                        }
                        editModelTarget = null
                    },
                    modifier = Modifier.testTag("confirm_edit_model_button")
                ) {
                    Text(strings.save, maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { editModelTarget = null }) {
                    Text(strings.cancel, maxLines = 1, softWrap = false)
                }
            }
        )
    }
}
