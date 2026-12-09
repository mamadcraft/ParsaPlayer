package com.example.studio

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import com.example.data.ai.AiConcurrencyScheduler
import com.example.data.ai.AiExecutionMeta
import com.example.data.ai.AudioChunkExtractor
import com.example.data.ai.EngineRateTracker
import com.example.data.ai.GeminiFailoverClient
import com.example.data.ai.PoolTelemetry
import com.example.data.local.ParsaDatabase
import com.example.data.local.SettingsRepository
import com.example.data.local.StudioJob
import com.example.data.local.StudioJobRepository
import com.example.data.model.AppSettings
import com.example.data.model.StudioJobStatus
import com.example.data.model.SubtitleCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.ArrayDeque
import java.util.UUID

class StudioCoordinator private constructor(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val db = ParsaDatabase.getInstance(appContext)
    val jobRepository = StudioJobRepository(db.studioJobDao())
    private val settingsRepository = SettingsRepository(appContext)

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _activeJobId = MutableStateFlow<String?>(null)
    val activeJobId: StateFlow<String?> = _activeJobId.asStateFlow()

    private val _telemetry = MutableStateFlow(PoolTelemetry())
    val telemetry: StateFlow<PoolTelemetry> = _telemetry.asStateFlow()

    val jobsFlow: Flow<List<StudioJob>> = jobRepository.allJobs

    private var activeRunnerJob: Job? = null
    private val runnerMutex = Mutex()

    private val geminiClient = GeminiFailoverClient { keyId, status, err ->
        scope.launch {
            val currentKeys = _settings.value.apiKeys
            val updated = currentKeys.map { entry ->
                if (entry.id == keyId) entry.copy(lastStatus = status, lastError = err) else entry
            }
            settingsRepository.saveApiKeys(updated)
        }
    }

    init {
        scope.launch {
            jobRepository.normalizeInterruptedJobsOnStartup()
        }
        scope.launch {
            settingsRepository.settingsFlow.collect { loaded ->
                _settings.value = loaded
            }
        }
    }

    suspend fun createAndStartJob(
        videoUri: String,
        videoTitle: String,
        translateEnabled: Boolean,
        targetLanguage: String
    ): StudioJob {
        val uri = Uri.parse(videoUri)
        val durationMs = AudioChunkExtractor.extractDurationMs(appContext, uri)
        val totalChunks = if (durationMs > 0L) {
            ((durationMs + CHUNK_DURATION_MS - 1L) / CHUNK_DURATION_MS).toInt().coerceAtLeast(1)
        } else {
            1
        }
        val now = System.currentTimeMillis()
        val job = StudioJob(
            id = UUID.randomUUID().toString(),
            videoUri = videoUri,
            videoTitle = videoTitle,
            durationMs = durationMs,
            translateEnabled = translateEnabled,
            targetLanguage = targetLanguage.ifBlank { _settings.value.defaultTargetLanguage },
            status = StudioJobStatus.QUEUED,
            totalChunks = totalChunks,
            completedTranscribeChunks = emptySet(),
            completedTranslateChunks = emptySet(),
            transcribedCues = emptyList(),
            translatedCues = emptyList(),
            lastError = null,
            lastMetaText = null,
            createdAt = now,
            updatedAt = now
        )
        jobRepository.createOrReplaceJob(job)
        startServiceForJob(job.id)
        return job
    }

    fun startOrResumeJob(jobId: String) {
        startServiceForJob(jobId)
    }

    fun pauseJob(jobId: String) {
        scope.launch {
            if (_activeJobId.value == jobId) {
                activeRunnerJob?.cancel()
                _activeJobId.value = null
            }
            jobRepository.updateJobStatus(jobId, StudioJobStatus.PAUSED)
            val svc = Intent(appContext, StudioForegroundService::class.java).apply {
                action = StudioForegroundService.ACTION_STOP_FOREGROUND_ONLY
            }
            runCatching { appContext.startService(svc) }
        }
    }

    fun cancelJob(jobId: String) {
        scope.launch {
            if (_activeJobId.value == jobId) {
                activeRunnerJob?.cancel()
                _activeJobId.value = null
            }
            jobRepository.updateJobStatus(jobId, StudioJobStatus.CANCELLED)
            val svc = Intent(appContext, StudioForegroundService::class.java).apply {
                action = StudioForegroundService.ACTION_STOP_FOREGROUND_ONLY
            }
            runCatching { appContext.startService(svc) }
        }
    }

    fun deleteJob(jobId: String) {
        scope.launch {
            if (_activeJobId.value == jobId) {
                activeRunnerJob?.cancel()
                _activeJobId.value = null
                val svc = Intent(appContext, StudioForegroundService::class.java).apply {
                    action = StudioForegroundService.ACTION_STOP_FOREGROUND_ONLY
                }
                runCatching { appContext.startService(svc) }
            }
            jobRepository.deleteJob(jobId)
        }
    }

    private fun startServiceForJob(jobId: String) {
        val intent = Intent(appContext, StudioForegroundService::class.java).apply {
            action = StudioForegroundService.ACTION_START_JOB
            putExtra(StudioForegroundService.EXTRA_JOB_ID, jobId)
        }
        ContextCompat.startForegroundService(appContext, intent)
    }

    suspend fun executeJobLifecycle(
        jobId: String,
        onProgressNotification: (StudioJob, PoolTelemetry) -> Unit,
        onFinishedNotification: (StudioJob, Boolean) -> Unit
    ) {
        runnerMutex.withLock {
            activeRunnerJob?.cancel()
            val prevId = _activeJobId.value
            if (prevId != null && prevId != jobId) {
                jobRepository.updateJobStatus(prevId, StudioJobStatus.PAUSED)
            }
            _activeJobId.value = jobId
        }

        val runner = scope.launch {
            runJobInternal(jobId, onProgressNotification, onFinishedNotification)
        }
        activeRunnerJob = runner
        try {
            runner.join()
        } catch (_: CancellationException) {
            // Handled by pause/cancel handlers
        }
    }

    private suspend fun runJobInternal(
        jobId: String,
        onProgressNotification: (StudioJob, PoolTelemetry) -> Unit,
        onFinishedNotification: (StudioJob, Boolean) -> Unit
    ) {
        val initialJob = jobRepository.updateJobStatus(jobId, StudioJobStatus.RUNNING, clearError = true)
            ?: return
        onProgressNotification(initialJob, _telemetry.value)

        val uri = Uri.parse(initialJob.videoUri)
        val totalChunks = initialJob.effectiveTotalChunks
        val rateTracker = EngineRateTracker()

        val sttQueue = ArrayDeque<Int>()
        val sttMutex = Mutex()
        for (idx in 0 until totalChunks) {
            if (idx !in initialJob.completedTranscribeChunks) {
                sttQueue.addLast(idx)
            }
        }

        val tlQueue = ArrayDeque<Pair<Int, List<SubtitleCue>>>()
        val tlMutex = Mutex()
        if (initialJob.translateEnabled) {
            val pendingAlreadyTranscribed = initialJob.completedTranscribeChunks
                .filter { it !in initialJob.completedTranslateChunks }
                .sorted()
            for (idx in pendingAlreadyTranscribed) {
                val startMs = idx * CHUNK_DURATION_MS
                val endMs = startMs + CHUNK_DURATION_MS
                val chunkCues = initialJob.transcribedCues.filter { it.startMs in startMs until endMs }
                if (chunkCues.isEmpty()) {
                    jobRepository.recordTranslateChunkCompleted(jobId, idx, emptyList(), null)
                } else {
                    tlQueue.addLast(idx to chunkCues)
                }
            }
        }

        val sttFinished = java.util.concurrent.atomic.AtomicBoolean(sttQueue.isEmpty())

        try {
            coroutineScope {
                val sttJob = launch {
                    if (sttQueue.isEmpty()) {
                        sttFinished.set(true)
                        return@launch
                    }
                    AiConcurrencyScheduler.runConcurrentQueue(
                        slotsProvider = {
                            AiConcurrencyScheduler.buildEngineSlots(
                                apiKeys = _settings.value.apiKeys,
                                configuredModels = _settings.value.modelPriorities.transcribeModels
                            )
                        },
                        rateTracker = rateTracker,
                        pendingQueue = sttQueue,
                        queueMutex = sttMutex,
                        noMoreItems = { true },
                        telemetryFlow = _telemetry,
                        executeItem = { chunkIdx, slot ->
                            val startMs = chunkIdx * CHUNK_DURATION_MS
                            val durMs = if (initialJob.durationMs > 0L) {
                                (initialJob.durationMs - startMs).coerceIn(1_000L, CHUNK_DURATION_MS)
                            } else {
                                CHUNK_DURATION_MS
                            }
                            val pcmRes = AudioChunkExtractor.extractPcm16kMono(appContext, uri, startMs, durMs)
                            if (pcmRes.isFailure) {
                                val errMsg = pcmRes.exceptionOrNull()?.localizedMessage ?: "Audio extraction error"
                                if (chunkIdx > 0 && "no audio data" in errMsg.lowercase()) {
                                    // Tail chunk beyond actual audio stream EOF
                                    val updated = jobRepository.recordTranscribeChunkCompleted(
                                        jobId = jobId,
                                        chunkIndex = chunkIdx,
                                        newCues = emptyList(),
                                        metaText = null
                                    )
                                    if (initialJob.translateEnabled) {
                                        jobRepository.recordTranslateChunkCompleted(jobId, chunkIdx, emptyList(), null)
                                    }
                                    updated?.let { onProgressNotification(it, _telemetry.value) }
                                    return@runConcurrentQueue Result.success(null)
                                }
                                return@runConcurrentQueue Result.failure(IllegalStateException(errMsg))
                            }

                            val pcmBytes = pcmRes.getOrThrow()
                            val sttRes = geminiClient.transcribeChunkOnEngine(
                                pcm16kBytes = pcmBytes,
                                compressedRestAudioProvider = {
                                    AudioChunkExtractor.compressPcmToFastRestAudio(appContext, pcmBytes)
                                },
                                chunkStartMs = startMs,
                                chunkDurationMs = durMs,
                                apiKeyEntry = slot.apiKeyEntry,
                                model = slot.model,
                                directTranslateLanguage = null
                            )
                            if (sttRes.isFailure) {
                                return@runConcurrentQueue Result.failure(
                                    sttRes.exceptionOrNull() ?: IllegalStateException("Transcribe error")
                                )
                            }

                            val res = sttRes.getOrThrow()
                            val metaLabel = "${res.meta.modelUsed} • ${res.meta.keyLabelUsed}"
                            val updated = jobRepository.recordTranscribeChunkCompleted(
                                jobId = jobId,
                                chunkIndex = chunkIdx,
                                newCues = res.cues,
                                metaText = metaLabel
                            )
                            if (initialJob.translateEnabled) {
                                if (res.cues.isEmpty()) {
                                    jobRepository.recordTranslateChunkCompleted(jobId, chunkIdx, emptyList(), metaLabel)
                                } else {
                                    tlMutex.withLock { tlQueue.addLast(chunkIdx to res.cues) }
                                }
                            }
                            updated?.let { onProgressNotification(it, _telemetry.value) }
                            Result.success(res.meta)
                        },
                        onItemSuccess = { _, _ -> },
                        onItemError = { chunkIdx, slot, errMsg ->
                            val msg = "Chunk ${chunkIdx + 1} (${slot.model}): $errMsg"
                            jobRepository.recordTransientError(jobId, msg)
                            jobRepository.getJob(jobId)?.let { onProgressNotification(it, _telemetry.value) }
                        }
                    )
                    sttFinished.set(true)
                }

                val tlJob = launch {
                    if (!initialJob.translateEnabled) return@launch
                    AiConcurrencyScheduler.runConcurrentQueue(
                        slotsProvider = {
                            AiConcurrencyScheduler.buildEngineSlots(
                                apiKeys = _settings.value.apiKeys,
                                configuredModels = _settings.value.modelPriorities.subtitleTranslateModels
                            )
                        },
                        rateTracker = rateTracker,
                        pendingQueue = tlQueue,
                        queueMutex = tlMutex,
                        noMoreItems = { sttFinished.get() },
                        telemetryFlow = _telemetry,
                        executeItem = { (chunkIdx, chunkCues), slot ->
                            val tlRes = geminiClient.translateBatchOnEngine(
                                cues = chunkCues,
                                targetLanguage = initialJob.targetLanguage,
                                apiKeyEntry = slot.apiKeyEntry,
                                model = slot.model
                            )
                            if (tlRes.isFailure) {
                                return@runConcurrentQueue Result.failure(
                                    tlRes.exceptionOrNull() ?: IllegalStateException("Translate error")
                                )
                            }
                            val res = tlRes.getOrThrow()
                            val metaLabel = "${res.meta.modelUsed} • ${res.meta.keyLabelUsed}"
                            val updated = jobRepository.recordTranslateChunkCompleted(
                                jobId = jobId,
                                chunkIndex = chunkIdx,
                                newTranslatedCues = res.cues,
                                metaText = metaLabel
                            )
                            updated?.let { onProgressNotification(it, _telemetry.value) }
                            Result.success(res.meta)
                        },
                        onItemSuccess = { _, _ -> },
                        onItemError = { (chunkIdx, _), slot, errMsg ->
                            val msg = "Translate ${chunkIdx + 1} (${slot.model}): $errMsg"
                            jobRepository.recordTransientError(jobId, msg)
                            jobRepository.getJob(jobId)?.let { onProgressNotification(it, _telemetry.value) }
                        }
                    )
                }

                sttJob.join()
                tlJob.join()
            }

            val completed = jobRepository.updateJobStatus(jobId, StudioJobStatus.COMPLETED, clearError = true)
            if (_activeJobId.value == jobId) {
                _activeJobId.value = null
            }
            if (completed != null) {
                onFinishedNotification(completed, true)
            }
        } catch (ce: CancellationException) {
            if (_activeJobId.value == jobId) {
                _activeJobId.value = null
            }
            val latest = jobRepository.getJob(jobId)
            if (latest != null && latest.status == StudioJobStatus.RUNNING) {
                jobRepository.updateJobStatus(jobId, StudioJobStatus.PAUSED)
            }
            throw ce
        } catch (ex: Exception) {
            if (_activeJobId.value == jobId) {
                _activeJobId.value = null
            }
            val failed = jobRepository.updateJobStatus(
                jobId = jobId,
                status = StudioJobStatus.FAILED,
                lastError = ex.localizedMessage ?: "Studio error"
            )
            if (failed != null) {
                onFinishedNotification(failed, false)
            }
        }
    }

    companion object {
        const val CHUNK_DURATION_MS = 60_000L

        @Volatile
        private var INSTANCE: StudioCoordinator? = null

        fun getInstance(context: Context): StudioCoordinator {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: StudioCoordinator(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
