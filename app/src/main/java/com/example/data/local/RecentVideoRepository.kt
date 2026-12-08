package com.example.data.local

import com.example.data.model.SubtitleCue
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

class RecentVideoRepository(private val dao: RecentVideoDao) {
    val recentVideos: Flow<List<RecentVideoEntity>> = dao.getAllRecentVideos()

    suspend fun getVideo(uriString: String): RecentVideoEntity? = dao.getVideoByUri(uriString)

    suspend fun recordOpenedVideo(uriString: String, title: String) {
        val existing = dao.getVideoByUri(uriString)
        if (existing == null) {
            dao.upsertVideo(
                RecentVideoEntity(
                    uriString = uriString,
                    title = title,
                    lastPlayedAt = System.currentTimeMillis()
                )
            )
        } else {
            dao.upsertVideo(existing.copy(title = title, lastPlayedAt = System.currentTimeMillis()))
        }
    }

    suspend fun updateProgress(uriString: String, positionMs: Long, durationMs: Long) {
        dao.updatePlaybackProgress(uriString, positionMs, durationMs)
    }

    suspend fun updateSubtitleOffset(uriString: String, offsetMs: Long) {
        dao.updateSubtitleOffset(uriString, offsetMs)
    }

    suspend fun saveAiTranscript(uriString: String, cues: List<SubtitleCue>) {
        dao.updateAiTranscript(uriString, encodeCues(cues))
    }

    suspend fun saveAiTranslation(uriString: String, cues: List<SubtitleCue>) {
        dao.updateAiTranslation(uriString, encodeCues(cues))
    }

    suspend fun clearAiCache(uriString: String) {
        dao.clearAiCache(uriString)
    }

    suspend fun deleteVideo(uriString: String) {
        dao.deleteByUri(uriString)
    }

    fun decodeCues(json: String?): List<SubtitleCue> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(json)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        SubtitleCue(
                            id = obj.optString("id", "cue_$i"),
                            startMs = obj.getLong("startMs"),
                            endMs = obj.getLong("endMs"),
                            text = obj.getString("text")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeCues(cues: List<SubtitleCue>): String {
        val array = JSONArray()
        cues.forEach { cue ->
            array.put(
                JSONObject().apply {
                    put("id", cue.id)
                    put("startMs", cue.startMs)
                    put("endMs", cue.endMs)
                    put("text", cue.text)
                }
            )
        }
        return array.toString()
    }
}
