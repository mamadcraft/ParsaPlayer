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
    LIVE_TRANSLATE("دوبله و ترجمه زنده (Live Dubbing)"),
    SUBTITLE_TRANSLATE("ترجمه محاوره‌ای زیرنویس (Translate)")
}

data class ModelPriorityConfig(
    val transcribeModels: List<String> = listOf(
        "gemini-3.5-transcribe",
        "gemini-3.5-flash",
        "gemini-2.5-flash"
    ),
    val liveTranslateModels: List<String> = listOf(
        "gemini-4-live-translate",
        "gemini-3.5-flash",
        "gemini-2.5-flash"
    ),
    val subtitleTranslateModels: List<String> = listOf(
        "gemini-3.5-flash",
        "gemini-3.5-pro",
        "gemini-2.5-flash"
    )
) {
    fun modelsFor(task: AiTaskType): List<String> = when (task) {
        AiTaskType.TRANSCRIBE -> transcribeModels
        AiTaskType.LIVE_TRANSLATE -> liveTranslateModels
        AiTaskType.SUBTITLE_TRANSLATE -> subtitleTranslateModels
    }
}

data class AppSettings(
    val uiLanguage: AppLanguage = AppLanguage.SYSTEM,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentPalette: AccentPalette = AccentPalette.ELECTRIC_CYAN,
    val subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
    val apiKeys: List<ApiKeyEntry> = emptyList(),
    val modelPriorities: ModelPriorityConfig = ModelPriorityConfig(),
    val defaultTargetLanguage: String = "فارسی (عامیانه و روان ایرانی)",
    val aiChunkDurationSec: Int = 12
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
