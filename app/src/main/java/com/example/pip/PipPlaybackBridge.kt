package com.example.pip

import com.example.data.model.SubtitleCue
import com.example.data.model.SubtitleSourceType
import com.example.data.model.SubtitleStyleConfig

data class PipPlaybackData(
    val videoUri: String,
    val videoTitle: String,
    val positionMs: Long,
    val playbackSpeed: Float,
    val subtitleSource: SubtitleSourceType,
    val subtitleCues: List<SubtitleCue>,
    val subtitleOffsetMs: Long,
    val subtitleStyle: SubtitleStyleConfig
)

object PipPlaybackBridge {
    @Volatile
    var pendingLaunch: PipPlaybackData? = null

    @Volatile
    private var returnUri: String? = null

    @Volatile
    private var returnPositionMs: Long? = null

    fun setReturnPosition(uri: String, positionMs: Long) {
        returnUri = uri
        returnPositionMs = positionMs
    }

    fun consumeReturnPosition(uri: String): Long? {
        val storedUri = returnUri ?: return null
        val storedPos = returnPositionMs ?: return null
        return if (storedUri == uri) {
            returnUri = null
            returnPositionMs = null
            storedPos
        } else {
            null
        }
    }
}
