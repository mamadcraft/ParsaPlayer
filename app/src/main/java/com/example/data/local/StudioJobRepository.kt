package com.example.data.local

import com.example.data.model.StudioJobStatus
import com.example.data.model.SubtitleCue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

data class StudioJob(
    val id: String,
    val videoUri: String,
    val videoTitle: String,
    val durationMs: Long,
    val translateEnabled: Boolean,
    val targetLanguage: String,
    val status: StudioJobStatus,
    val totalChunks: Int,
    val completedTranscribeChunks: Set<Int>,
    val completedTranslateChunks: Set<Int>,
    val transcribedCues: List<SubtitleCue>,
    val translatedCues: List<SubtitleCue>,
    val lastError: String?,
    val lastMetaText: String?,
    val createdAt: Long,
    val updatedAt: Long
) {
    val effectiveTotalChunks: Int get() = totalChunks.coerceAtLeast(1)

    val transcribeProgressFraction: Float
        get() = (completedTranscribeChunks.size.toFloat() / effectiveTotalChunks.toFloat()).coerceIn(0f, 1f)

    val translateProgressFraction: Float
        get() = if (!translateEnabled) 1f else {
            (completedTranslateChunks.size.toFloat() / effectiveTotalChunks.toFloat()).coerceIn(0f, 1f)
        }

    val overallProgressFraction: Float
        get() = if (!translateEnabled) {
            transcribeProgressFraction
        } else {
            ((transcribeProgressFraction + translateProgressFraction) / 2f).coerceIn(0f, 1f)
        }
}

class StudioJobRepository(private val dao: StudioJobDao) {

    private val writeMutex = Mutex()

    val allJobs: Flow<List<StudioJob>> = dao.getAllJobs().map { list ->
        list.map { it.toDomain() }
    }

    suspend fun getJob(id: String): StudioJob? = writeMutex.withLock {
        dao.getJobById(id)?.toDomain()
    }

    suspend fun createOrReplaceJob(job: StudioJob) = writeMutex.withLock {
        dao.upsertJob(job.toEntity())
    }

    suspend fun deleteJob(id: String) = writeMutex.withLock {
        dao.deleteJobById(id)
    }

    suspend fun normalizeInterruptedJobsOnStartup() = writeMutex.withLock {
        dao.transitionStatuses(StudioJobStatus.RUNNING.name, StudioJobStatus.PAUSED.name)
        dao.transitionStatuses(StudioJobStatus.QUEUED.name, StudioJobStatus.PAUSED.name)
    }

    suspend fun updateJobStatus(
        jobId: String,
        status: StudioJobStatus,
        lastError: String? = null,
        clearError: Boolean = false
    ): StudioJob? = writeMutex.withLock {
        val current = dao.getJobById(jobId)?.toDomain() ?: return null
        val updated = current.copy(
            status = status,
            lastError = if (clearError) null else (lastError ?: current.lastError),
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertJob(updated.toEntity())
        updated
    }

    suspend fun recordTranscribeChunkCompleted(
        jobId: String,
        chunkIndex: Int,
        newCues: List<SubtitleCue>,
        metaText: String?
    ): StudioJob? = writeMutex.withLock {
        val current = dao.getJobById(jobId)?.toDomain() ?: return null
        val mergedCues = (current.transcribedCues + newCues)
            .distinctBy { "${it.startMs}_${it.text}" }
            .sortedBy { it.startMs }
        val updatedChunks = current.completedTranscribeChunks + chunkIndex
        val updated = current.copy(
            completedTranscribeChunks = updatedChunks,
            transcribedCues = mergedCues,
            lastError = null,
            lastMetaText = metaText ?: current.lastMetaText,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertJob(updated.toEntity())
        updated
    }

    suspend fun recordTranslateChunkCompleted(
        jobId: String,
        chunkIndex: Int,
        newTranslatedCues: List<SubtitleCue>,
        metaText: String?
    ): StudioJob? = writeMutex.withLock {
        val current = dao.getJobById(jobId)?.toDomain() ?: return null
        val mergedCues = (current.translatedCues + newTranslatedCues)
            .distinctBy { "${it.startMs}_${it.text}" }
            .sortedBy { it.startMs }
        val updatedChunks = current.completedTranslateChunks + chunkIndex
        val updated = current.copy(
            completedTranslateChunks = updatedChunks,
            translatedCues = mergedCues,
            lastError = null,
            lastMetaText = metaText ?: current.lastMetaText,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertJob(updated.toEntity())
        updated
    }

    suspend fun recordTransientError(jobId: String, errorMessage: String) = writeMutex.withLock {
        val current = dao.getJobById(jobId) ?: return@withLock
        dao.upsertJob(
            current.copy(
                lastError = errorMessage,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private fun StudioJobEntity.toDomain(): StudioJob = StudioJob(
        id = id,
        videoUri = videoUri,
        videoTitle = videoTitle,
        durationMs = durationMs,
        translateEnabled = translateEnabled,
        targetLanguage = targetLanguage,
        status = StudioJobStatus.fromName(status),
        totalChunks = totalChunks,
        completedTranscribeChunks = decodeIntSet(completedTranscribeChunksJson),
        completedTranslateChunks = decodeIntSet(completedTranslateChunksJson),
        transcribedCues = decodeCues(transcribedCuesJson),
        translatedCues = decodeCues(translatedCuesJson),
        lastError = lastError,
        lastMetaText = lastMetaText,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun StudioJob.toEntity(): StudioJobEntity = StudioJobEntity(
        id = id,
        videoUri = videoUri,
        videoTitle = videoTitle,
        durationMs = durationMs,
        translateEnabled = translateEnabled,
        targetLanguage = targetLanguage,
        status = status.name,
        totalChunks = totalChunks,
        completedTranscribeChunksJson = encodeIntSet(completedTranscribeChunks),
        completedTranslateChunksJson = encodeIntSet(completedTranslateChunks),
        transcribedCuesJson = encodeCues(transcribedCues),
        translatedCuesJson = encodeCues(translatedCues),
        lastError = lastError,
        lastMetaText = lastMetaText,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    companion object {
        fun encodeIntSet(values: Set<Int>): String {
            val arr = JSONArray()
            values.sorted().forEach { arr.put(it) }
            return arr.toString()
        }

        fun decodeIntSet(json: String?): Set<Int> {
            if (json.isNullOrBlank()) return emptySet()
            return runCatching {
                val arr = JSONArray(json)
                buildSet {
                    for (i in 0 until arr.length()) {
                        add(arr.optInt(i))
                    }
                }
            }.getOrDefault(emptySet())
        }

        fun encodeCues(cues: List<SubtitleCue>): String {
            val arr = JSONArray()
            cues.forEach { cue ->
                arr.put(
                    JSONObject().apply {
                        put("id", cue.id)
                        put("startMs", cue.startMs)
                        put("endMs", cue.endMs)
                        put("text", cue.text)
                    }
                )
            }
            return arr.toString()
        }

        fun decodeCues(json: String?): List<SubtitleCue> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val start = obj.optLong("startMs", 0L)
                        val end = obj.optLong("endMs", 0L)
                        val text = obj.optString("text")
                        if (text.isNotBlank() && end > start) {
                            add(
                                SubtitleCue(
                                    id = obj.optString("id", "st_$i"),
                                    startMs = start,
                                    endMs = end,
                                    text = text
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
