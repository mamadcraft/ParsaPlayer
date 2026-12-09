package com.example.data.model

import androidx.compose.ui.graphics.Color
import com.example.ui.i18n.AppLanguage
import com.example.ui.theme.AccentPalette

enum class ThemeMode(val id: String, val labelFa: String) {
    DARK("dark", "تیره"),
    LIGHT("light", "روشن"),
    SYSTEM("system", "سیستم");

    companion object {
        fun fromId(id: String): ThemeMode = entries.find { it.id == id } ?: DARK
    }
}

enum class SubtitleFontOption(val id: String, val displayName: String) {
    VAZIRMATN("vazirmatn", "وزیرمتن (فارسی/انگلیسی)"),
    PLUS_JAKARTA("jakarta", "Jakarta Sans"),
    JETBRAINS_MONO("mono", "JetBrains Mono"),
    PLAYFAIR("playfair", "Playfair Display");

    companion object {
        fun fromId(id: String): SubtitleFontOption = entries.find { it.id == id } ?: VAZIRMATN
    }
}

data class SubtitleStyleConfig(
    val fontOption: SubtitleFontOption = SubtitleFontOption.VAZIRMATN,
    val fontSizeSp: Float = 20f,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val strokeColorArgb: Int = 0xFF000000.toInt(),
    val strokeWidthDp: Float = 3.5f,
    val backgroundOpacity: Float = 0.35f,
    val bottomPaddingDp: Float = 36f
) {
    val textColor: Color get() = Color(textColorArgb)
    val strokeColor: Color get() = Color(strokeColorArgb)
}

enum class KeyHealthStatus {
    READY,
    ACTIVE,
    RATE_LIMITED,
    INVALID
}

data class ApiKeyEntry(
    val id: String,
    val label: String,
    val key: String,
    val enabled: Boolean = true,
    val lastStatus: KeyHealthStatus = KeyHealthStatus.READY,
    val lastError: String? = null
)

enum class AiTaskType(val titleFa: String) {
    TRANSCRIBE("تبدیل گفتار به زیرنویس (Transcribe)"),
    SUBTITLE_TRANSLATE("ترجمه محاوره‌ای زیرنویس (Translate)")
}

data class ModelPriorityConfig(
    val transcribeModels: List<String> = DEFAULT_MODELS,
    val subtitleTranslateModels: List<String> = DEFAULT_MODELS
) {
    fun modelsFor(task: AiTaskType): List<String> = when (task) {
        AiTaskType.TRANSCRIBE -> transcribeModels
        AiTaskType.SUBTITLE_TRANSLATE -> subtitleTranslateModels
    }

    companion object {
        val DEFAULT_MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite"
        )
    }
}

data class AppSettings(
    val uiLanguage: AppLanguage = AppLanguage.SYSTEM,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentPalette: AccentPalette = AccentPalette.ELECTRIC_CYAN,
    val subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
    val apiKeys: List<ApiKeyEntry> = emptyList(),
    val modelPriorities: ModelPriorityConfig = ModelPriorityConfig(),
    val defaultTargetLanguage: String = "فارسی (عامیانه و روان ایرانی)"
)

data class SubtitleCue(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

enum class SubtitleSourceType(val labelFa: String) {
    OFF("خاموش"),
    EMBEDDED("زیرنویس داخلی ویدیو"),
    EXTERNAL("فایل زیرنویس خارجی"),
    AI_TRANSCRIBED("زیرنویس هوش مصنوعی (متن اصلی)"),
    AI_TRANSLATED("زیرنویس ترجمه‌شده با هوش مصنوعی")
}

enum class SubtitleLayerType {
    EMBEDDED,
    EXTERNAL,
    AI_TRANSCRIBED,
    AI_TRANSLATED;

    fun toLegacySource(): SubtitleSourceType = when (this) {
        EMBEDDED -> SubtitleSourceType.EMBEDDED
        EXTERNAL -> SubtitleSourceType.EXTERNAL
        AI_TRANSCRIBED -> SubtitleSourceType.AI_TRANSCRIBED
        AI_TRANSLATED -> SubtitleSourceType.AI_TRANSLATED
    }
}

data class RenderedSubtitleLayer(
    val type: SubtitleLayerType,
    val text: String
)

enum class StudioJobStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    companion object {
        fun fromName(name: String): StudioJobStatus =
            entries.firstOrNull { it.name == name } ?: PAUSED
    }
}

data class EmbeddedTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String?,
    val isSelected: Boolean
)

enum class AspectRatioMode(val labelFa: String) {
    FIT("تناسب صفحه (Fit)"),
    FILL("تمام صفحه (Crop)"),
    STRETCH("کشیده (Stretch)"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    fun next(): AspectRatioMode {
        val list = entries
        return list[(ordinal + 1) % list.size]
    }
}
