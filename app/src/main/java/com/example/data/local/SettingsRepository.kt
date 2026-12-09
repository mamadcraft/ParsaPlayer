package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.ApiKeyEntry
import com.example.data.model.AppSettings
import com.example.data.model.KeyHealthStatus
import com.example.data.model.ModelPriorityConfig
import com.example.data.model.SubtitleFontOption
import com.example.data.model.SubtitleStyleConfig
import com.example.data.model.ThemeMode
import com.example.ui.i18n.AppLanguage
import com.example.ui.theme.AccentPalette
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "parsaplayer_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val UI_LANGUAGE = stringPreferencesKey("ui_language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT_PALETTE = stringPreferencesKey("accent_palette")
        val SUB_FONT = stringPreferencesKey("sub_font")
        val SUB_SIZE = floatPreferencesKey("sub_size")
        val SUB_TEXT_COLOR = intPreferencesKey("sub_text_color")
        val SUB_STROKE_COLOR = intPreferencesKey("sub_stroke_color")
        val SUB_STROKE_WIDTH = floatPreferencesKey("sub_stroke_width")
        val SUB_BG_OPACITY = floatPreferencesKey("sub_bg_opacity")
        val SUB_BOTTOM_PADDING = floatPreferencesKey("sub_bottom_padding")
        val API_KEYS_JSON = stringPreferencesKey("api_keys_json")
        val TRANSCRIBE_MODELS_JSON = stringPreferencesKey("transcribe_models_json")
        val SUBTITLE_TRANSLATE_MODELS_JSON = stringPreferencesKey("subtitle_translate_models_json")
        val DEFAULT_TARGET_LANG = stringPreferencesKey("default_target_lang")
        val USER_CUSTOMIZED_MODELS_V2 = booleanPreferencesKey("user_customized_models_v2")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val defaultModels = ModelPriorityConfig.DEFAULT_MODELS
        val customizedV2 = prefs[Keys.USER_CUSTOMIZED_MODELS_V2] ?: false
        AppSettings(
            uiLanguage = AppLanguage.fromId(prefs[Keys.UI_LANGUAGE] ?: AppLanguage.SYSTEM.id),
            themeMode = ThemeMode.fromId(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.id),
            accentPalette = AccentPalette.fromId(prefs[Keys.ACCENT_PALETTE] ?: AccentPalette.ELECTRIC_CYAN.id),
            subtitleStyle = SubtitleStyleConfig(
                fontOption = SubtitleFontOption.fromId(prefs[Keys.SUB_FONT] ?: SubtitleFontOption.VAZIRMATN.id),
                fontSizeSp = prefs[Keys.SUB_SIZE] ?: 20f,
                textColorArgb = prefs[Keys.SUB_TEXT_COLOR] ?: 0xFFFFFFFF.toInt(),
                strokeColorArgb = prefs[Keys.SUB_STROKE_COLOR] ?: 0xFF000000.toInt(),
                strokeWidthDp = prefs[Keys.SUB_STROKE_WIDTH] ?: 3.5f,
                backgroundOpacity = prefs[Keys.SUB_BG_OPACITY] ?: 0.35f,
                bottomPaddingDp = prefs[Keys.SUB_BOTTOM_PADDING] ?: 36f
            ),
            apiKeys = decodeApiKeys(prefs[Keys.API_KEYS_JSON]),
            modelPriorities = ModelPriorityConfig(
                transcribeModels = decodeModelList(
                    json = prefs[Keys.TRANSCRIBE_MODELS_JSON],
                    fallback = defaultModels,
                    userCustomizedV2 = customizedV2
                ),
                subtitleTranslateModels = decodeModelList(
                    json = prefs[Keys.SUBTITLE_TRANSLATE_MODELS_JSON],
                    fallback = defaultModels,
                    userCustomizedV2 = customizedV2
                )
            ),
            defaultTargetLanguage = prefs[Keys.DEFAULT_TARGET_LANG] ?: "فارسی (عامیانه و روان ایرانی)"
        )
    }

    suspend fun setUiLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.UI_LANGUAGE] = language.id }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.id }
    }

    suspend fun setAccentPalette(palette: AccentPalette) {
        context.dataStore.edit { it[Keys.ACCENT_PALETTE] = palette.id }
    }

    suspend fun updateSubtitleStyle(style: SubtitleStyleConfig) {
        context.dataStore.edit {
            it[Keys.SUB_FONT] = style.fontOption.id
            it[Keys.SUB_SIZE] = style.fontSizeSp
            it[Keys.SUB_TEXT_COLOR] = style.textColorArgb
            it[Keys.SUB_STROKE_COLOR] = style.strokeColorArgb
            it[Keys.SUB_STROKE_WIDTH] = style.strokeWidthDp
            it[Keys.SUB_BG_OPACITY] = style.backgroundOpacity
            it[Keys.SUB_BOTTOM_PADDING] = style.bottomPaddingDp
        }
    }

    suspend fun saveApiKeys(keys: List<ApiKeyEntry>) {
        context.dataStore.edit { it[Keys.API_KEYS_JSON] = encodeApiKeys(keys) }
    }

    suspend fun updateModelPriorities(config: ModelPriorityConfig) {
        context.dataStore.edit {
            it[Keys.TRANSCRIBE_MODELS_JSON] = encodeStringList(config.transcribeModels)
            it[Keys.SUBTITLE_TRANSLATE_MODELS_JSON] = encodeStringList(config.subtitleTranslateModels)
            it[Keys.USER_CUSTOMIZED_MODELS_V2] = true
        }
    }

    suspend fun setDefaultTargetLanguage(language: String) {
        context.dataStore.edit { it[Keys.DEFAULT_TARGET_LANG] = language }
    }

    private fun encodeApiKeys(keys: List<ApiKeyEntry>): String {
        val arr = JSONArray()
        keys.forEach { entry ->
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("label", entry.label)
                    put("key", entry.key)
                    put("enabled", entry.enabled)
                    put("lastStatus", entry.lastStatus.name)
                    put("lastError", entry.lastError ?: "")
                }
            )
        }
        return arr.toString()
    }

    private fun decodeApiKeys(json: String?): List<ApiKeyEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val statusName = o.optString("lastStatus", KeyHealthStatus.READY.name)
                    val status = runCatching { KeyHealthStatus.valueOf(statusName) }.getOrDefault(KeyHealthStatus.READY)
                    add(
                        ApiKeyEntry(
                            id = o.getString("id"),
                            label = o.optString("label", "کلید ${i + 1}"),
                            key = o.getString("key"),
                            enabled = o.optBoolean("enabled", true),
                            lastStatus = status,
                            lastError = o.optString("lastError").ifBlank { null }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeStringList(items: List<String>): String {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }

    private fun decodeModelList(
        json: String?,
        fallback: List<String>,
        userCustomizedV2: Boolean
    ): List<String> {
        if (json.isNullOrBlank()) return fallback
        return runCatching {
            val arr = JSONArray(json)
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
            if (list.isEmpty()) return fallback
            if (!userCustomizedV2 && LEGACY_FACTORY_MODELS.containsAll(list)) {
                return fallback
            }
            list
        }.getOrDefault(fallback)
    }

    companion object {
        private val LEGACY_FACTORY_MODELS = setOf(
            "gemini-3.5-transcribe",
            "gemini-3.5-transcribe-live",
            "gemini-3.5-flash-lite",
            "gemini-3.5-flash",
            "gemini-3.5-pro",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-2.0-flash"
        )
    }
}
