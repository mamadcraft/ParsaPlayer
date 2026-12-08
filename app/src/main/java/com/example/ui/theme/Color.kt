package com.example.ui.theme

import androidx.compose.ui.graphics.Color

enum class AccentPalette(
    val id: String,
    val displayName: String,
    val primaryDark: Color,
    val secondaryDark: Color,
    val primaryLight: Color,
    val secondaryLight: Color
) {
    ELECTRIC_CYAN("cyan", "Electric Cyan", Color(0xFF22D3EE), Color(0xFF06B6D4), Color(0xFF0891B2), Color(0xFF0E7490)),
    CRIMSON_VELVET("crimson", "Crimson Velvet", Color(0xFFFB7185), Color(0xFFF43F5E), Color(0xFFE11D48), Color(0xFFBE123C)),
    ROYAL_VIOLET("violet", "Royal Violet", Color(0xFFA78BFA), Color(0xFF8B5CF6), Color(0xFF7C3AED), Color(0xFF6D28D9)),
    EMERALD_MINT("emerald", "Emerald Mint", Color(0xFF34D399), Color(0xFF10B981), Color(0xFF059669), Color(0xFF047857)),
    SOLAR_AMBER("amber", "Solar Amber", Color(0xFFFBBF24), Color(0xFFF59E0B), Color(0xFFD97706), Color(0xFFB45309)),
    COBALT_BLUE("cobalt", "Cobalt Blue", Color(0xFF60A5FA), Color(0xFF3B82F6), Color(0xFF2563EB), Color(0xFF1D4ED8)),
    SUNSET_CORAL("coral", "Sunset Coral", Color(0xFFFB923C), Color(0xFFF97316), Color(0xFFEA580C), Color(0xFFC2410C)),
    MAGENTA_ROSE("magenta", "Magenta Rose", Color(0xFFF472B6), Color(0xFFEC4899), Color(0xFFDB2777), Color(0xFFBE185D)),
    LIME_VOLT("lime", "Lime Volt", Color(0xFFA3E635), Color(0xFF84CC16), Color(0xFF65A30D), Color(0xFF4D7C0F)),
    INDIGO_NIGHT("indigo", "Indigo Night", Color(0xFF818CF8), Color(0xFF6366F1), Color(0xFF4F46E5), Color(0xFF4338CA)),
    TEAL_HORIZON("teal", "Teal Horizon", Color(0xFF2DD4BF), Color(0xFF14B8A6), Color(0xFF0D9488), Color(0xFF0F766E)),
    GOLD_CHAMPAGNE("gold", "Gold Champagne", Color(0xFFFACC15), Color(0xFFEAB308), Color(0xFFCA8A04), Color(0xFFA16207));

    companion object {
        fun fromId(id: String): AccentPalette = entries.find { it.id == id } ?: ELECTRIC_CYAN
    }
}

val DarkObsidianBg = Color(0xFF090C12)
val DarkSurface = Color(0xFF111622)
val DarkSurfaceVariant = Color(0xFF1A2234)
val DarkOutline = Color(0xFF2A344B)

val LightCloudBg = Color(0xFFF6F8FC)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFE8EEF7)
val LightOutline = Color(0xFFCBD5E1)
