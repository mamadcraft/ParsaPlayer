package com.example.data.ai

import android.util.Base64
import com.example.data.model.AiTaskType
import com.example.data.model.ApiKeyEntry
import com.example.data.model.AppSettings
import com.example.data.model.KeyHealthStatus
import com.example.data.model.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class AiExecutionMeta(
    val modelUsed: String,
    val keyLabelUsed: String
)

data class TranscribeChunkResult(
    val cues: List<SubtitleCue>,
    val meta: AiExecutionMeta
)

data class TranslateSubtitlesResult(
    val cues: List<SubtitleCue>,
    val meta: AiExecutionMeta
)

enum class ModelTransport {
    REST_GENERATE,
    LIVE_WEBSOCKET
}

class GeminiFailoverClient(
    private val onKeyStatusChanged: (keyId: String, status: KeyHealthStatus, error: String?) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(110, TimeUnit.SECONDS)
        .build()

    private val liveWsClient = GeminiLiveWebSocketClient(client)
    private val modelTransportCache = ConcurrentHashMap<String, ModelTransport>()
    private val noThinkingSupportModels = ConcurrentHashMap.newKeySet<String>()
    private val noAudioTranscribeConfigModels = ConcurrentHashMap.newKeySet<String>()
    private val noSafetySettingsModels = ConcurrentHashMap.newKeySet<String>()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private var lastWorkingKeyIndex = 0

    suspend fun testApiKey(apiKey: String, model: String = "gemini-3.5-flash-lite"): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().put("text", "Reply with only the word OK."))
                            })
                        })
                    })
                }
                val raw = executeRestRequest(apiKey.trim(), model.trim(), payload)
                extractTextFromResponse(raw).ifBlank { "OK" }
            }
        }

    suspend fun transcribeAudioChunk(
        pcm16kBytes: ByteArray,
        compressedRestAudioProvider: suspend () -> AudioPayload,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        settings: AppSettings,
        directTranslateLanguage: String? = null
    ): Result<TranscribeChunkResult> = withContext(Dispatchers.IO) {
        val clipSec = (chunkDurationMs / 1000L).coerceAtLeast(1L)

        val generalPrompt = if (!directTranslateLanguage.isNullOrBlank()) {
            """
                Listen carefully to this $clipSec-second audio clip.
                Transcribe AND translate ALL spoken dialogue directly into natural, fluent, colloquial $directTranslateLanguage (smooth everyday spoken tone if Persian, never stiff or literary).
                Return ONLY a valid JSON array (no markdown):
                [{"startOffsetMs": 300, "endOffsetMs": 3600, "text": "Translated cue"}]
                Rules:
                - Pacing & Length: Follow standard readable subtitle timing (roughly 2 to 5 seconds per cue, ~35 to 85 characters). Group 1 to 3 brief sentences naturally if short, OR split long speeches at natural sentence/clause pauses so no cue is a huge paragraph wall and no cue is a tiny broken half-phrase.
                - Faithfulness (NO CENSORSHIP): Translate every word faithfully and accurately, including profanity, slang, explicit/18+ scenes, and intense dialogue using authentic natural equivalents. NEVER censor, omit, sanitize, or alter the speaker's intended meaning.
                - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
                - If there is no speech, return [].
            """.trimIndent()
        } else {
            """
                Listen carefully to this $clipSec-second audio clip.
                Transcribe ALL spoken dialogue accurately into timed subtitle cues in the original spoken language.
                Return ONLY a valid JSON array (no markdown):
                [{"startOffsetMs": 300, "endOffsetMs": 3600, "text": "Spoken cue"}]
                Rules:
                - Pacing & Length: Follow standard readable subtitle timing (roughly 2 to 5 seconds per cue, ~35 to 85 characters). Group 1 to 3 brief sentences naturally if short, OR split long speeches at natural sentence/clause pauses so no cue is a huge paragraph wall and no cue is a tiny broken half-phrase.
                - Faithfulness (NO CENSORSHIP): Transcribe every spoken word verbatim, including profanity, slang, and adult/18+ dialogue. NEVER censor, sanitize, replace with asterisks, or omit words.
                - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
                - If there is no speech, return [].
            """.trimIndent()
        }

        var cachedCompressedPayload: AudioPayload? = null
        var cachedWavPayload: AudioPayload? = null
        suspend fun buildRestPayloadForModel(model: String, forceWav: Boolean): JSONObject {
            val restAudio = if (forceWav) {
                cachedWavPayload ?: AudioPayload(
                    mimeType = "audio/wav",
                    bytes = AudioChunkExtractor.wrapPcmAsWav(pcm16kBytes, 16_000, 1, 16)
                ).also { cachedWavPayload = it }
            } else {
                cachedCompressedPayload ?: compressedRestAudioProvider().also { cachedCompressedPayload = it }
            }
            return buildAudioRestPayload(
                model = model,
                restAudio = restAudio,
                generalPrompt = generalPrompt,
                temperature = if (directTranslateLanguage.isNullOrBlank()) 0.1 else 0.3
            )
        }

        val audioResult = executeAudioTaskWithFailover(
            taskType = AiTaskType.TRANSCRIBE,
            settings = settings,
            pcm16kBytes = pcm16kBytes,
            restPayloadBuilder = { model, forceWav -> buildRestPayloadForModel(model, forceWav) },
            liveSystemInstruction = if (!directTranslateLanguage.isNullOrBlank()) {
                "Listen to the audio and transcribe & translate all spoken dialogue concisely into natural, colloquial $directTranslateLanguage in standard short subtitle segments without censoring or softening any profanity or mature dialogue."
            } else {
                "Listen to the audio and transcribe all spoken dialogue accurately and verbatim in the original language, segmented cleanly into standard subtitle lines without censoring any words."
            },
            liveUserPrompt = generalPrompt,
            liveResponseModality = "TEXT",
            liveTemperature = 0.15
        )

        audioResult.mapCatching { (outcome, meta) ->
            val rawText = when (outcome) {
                is TransportOutcome.Rest -> extractTextFromResponse(outcome.json)
                is TransportOutcome.LiveWs -> outcome.ws.text
            }
            val isSttOnlyModel = isDedicatedTranscribeModel(meta.modelUsed)
            val cameFromRawInputTranscript =
                outcome is TransportOutcome.LiveWs && outcome.ws.cameFromInputTranscriptionOnly
            val needsPostTranslation = !directTranslateLanguage.isNullOrBlank() &&
                (isSttOnlyModel || cameFromRawInputTranscript)

            val prefix = if (!directTranslateLanguage.isNullOrBlank() && !needsPostTranslation) "ai_tl" else "ai_tr"
            val rawCues = normalizeSubtitleCues(parseTimedCues(rawText, chunkStartMs, chunkDurationMs, prefix))

            // Composed pipeline: when user uses a dedicated STT model (gemini-3.5-transcribe /
            // gemini-3.5-transcribe-live) OR a Live model whose output came only from inputTranscription
            // AND 1-pass direct translation is enabled, translate immediately via the translation model
            // and never silently swallow translation failures.
            if (needsPostTranslation && rawCues.isNotEmpty()) {
                val translatedRes = translateSingleBatchCues(
                    cues = rawCues,
                    targetLanguage = directTranslateLanguage,
                    settings = settings
                )
                val (translatedCues, tlMeta) = translatedRes.getOrElse { ex ->
                    throw (ex as? Exception ?: IllegalStateException(ex.localizedMessage ?: "1-pass translation failed"))
                }
                return@mapCatching TranscribeChunkResult(
                    cues = translatedCues,
                    meta = AiExecutionMeta(
                        modelUsed = "${meta.modelUsed} → ${tlMeta.modelUsed}",
                        keyLabelUsed = tlMeta.keyLabelUsed
                    )
                )
            }

            TranscribeChunkResult(cues = rawCues, meta = meta)
        }
    }

    suspend fun transcribeChunkOnEngine(
        pcm16kBytes: ByteArray,
        compressedRestAudioProvider: suspend () -> AudioPayload,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        apiKeyEntry: ApiKeyEntry,
        model: String,
        directTranslateLanguage: String? = null
    ): Result<TranscribeChunkResult> = withContext(Dispatchers.IO) {
        val clipSec = (chunkDurationMs / 1000L).coerceAtLeast(1L)
        val generalPrompt = if (!directTranslateLanguage.isNullOrBlank()) {
            """
                Listen carefully to this $clipSec-second audio clip.
                Transcribe AND translate ALL spoken dialogue directly into natural, fluent, colloquial $directTranslateLanguage (smooth everyday spoken tone if Persian, never stiff or literary).
                Return ONLY a valid JSON array (no markdown):
                [{"startOffsetMs": 300, "endOffsetMs": 3600, "text": "Translated cue"}]
                Rules:
                - Pacing & Length: Follow standard readable subtitle timing (roughly 2 to 5 seconds per cue, ~35 to 85 characters). Group 1 to 3 brief sentences naturally if short, OR split long speeches at natural sentence/clause pauses so no cue is a huge paragraph wall and no cue is a tiny broken half-phrase.
                - Faithfulness (NO CENSORSHIP): Translate every word faithfully and accurately, including profanity, slang, explicit/18+ scenes, and intense dialogue using authentic natural equivalents. NEVER censor, omit, sanitize, or alter the speaker's intended meaning.
                - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
                - If there is no speech, return [].
            """.trimIndent()
        } else {
            """
                Listen carefully to this $clipSec-second audio clip.
                Transcribe ALL spoken dialogue accurately into timed subtitle cues in the original spoken language.
                Return ONLY a valid JSON array (no markdown):
                [{"startOffsetMs": 300, "endOffsetMs": 3600, "text": "Spoken cue"}]
                Rules:
                - Pacing & Length: Follow standard readable subtitle timing (roughly 2 to 5 seconds per cue, ~35 to 85 characters). Group 1 to 3 brief sentences naturally if short, OR split long speeches at natural sentence/clause pauses so no cue is a huge paragraph wall and no cue is a tiny broken half-phrase.
                - Faithfulness (NO CENSORSHIP): Transcribe every spoken word verbatim, including profanity, slang, and adult/18+ dialogue. NEVER censor, sanitize, replace with asterisks, or omit words.
                - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
                - If there is no speech, return [].
            """.trimIndent()
        }

        var cachedCompressedPayload: AudioPayload? = null
        var cachedWavPayload: AudioPayload? = null
        suspend fun buildRestPayloadForModel(targetModel: String, forceWav: Boolean): JSONObject {
            val restAudio = if (forceWav) {
                cachedWavPayload ?: AudioPayload(
                    mimeType = "audio/wav",
                    bytes = AudioChunkExtractor.wrapPcmAsWav(pcm16kBytes, 16_000, 1, 16)
                ).also { cachedWavPayload = it }
            } else {
                cachedCompressedPayload ?: compressedRestAudioProvider().also { cachedCompressedPayload = it }
            }
            return buildAudioRestPayload(
                model = targetModel,
                restAudio = restAudio,
                generalPrompt = generalPrompt,
                temperature = if (directTranslateLanguage.isNullOrBlank()) 0.1 else 0.3
            )
        }

        val apiKey = apiKeyEntry.key.trim()
        val cleanModel = model.trim()
        val transport = detectModelTransportFast(cleanModel, apiKey)

        try {
            val outcome = executeWithTransportAndAutoFallback(
                apiKey = apiKey,
                model = cleanModel,
                preferredTransport = transport,
                pcm16kBytes = pcm16kBytes,
                restPayloadBuilder = { m, forceWav -> buildRestPayloadForModel(m, forceWav) },
                liveSystemInstruction = if (!directTranslateLanguage.isNullOrBlank()) {
                    "Listen to the audio and transcribe & translate all spoken dialogue concisely into natural, colloquial $directTranslateLanguage in standard short subtitle segments without censoring or softening any profanity or mature dialogue."
                } else {
                    "Listen to the audio and transcribe all spoken dialogue accurately and verbatim in the original language, segmented cleanly into standard subtitle lines without censoring any words."
                },
                liveUserPrompt = generalPrompt,
                liveResponseModality = "TEXT",
                liveTemperature = 0.15
            )
            onKeyStatusChanged(apiKeyEntry.id, KeyHealthStatus.ACTIVE, null)
            val rawText = when (outcome) {
                is TransportOutcome.Rest -> extractTextFromResponse(outcome.json)
                is TransportOutcome.LiveWs -> outcome.ws.text
            }
            val rawCues = normalizeSubtitleCues(parseTimedCues(rawText, chunkStartMs, chunkDurationMs, "ai_tr"))
            Result.success(
                TranscribeChunkResult(
                    cues = rawCues,
                    meta = AiExecutionMeta(
                        modelUsed = cleanModel,
                        keyLabelUsed = apiKeyEntry.label
                    )
                )
            )
        } catch (ex: ApiCallException) {
            val newStatus = when (ex.httpCode) {
                429 -> KeyHealthStatus.RATE_LIMITED
                401, 403 -> KeyHealthStatus.INVALID
                else -> apiKeyEntry.lastStatus
            }
            onKeyStatusChanged(apiKeyEntry.id, newStatus, ex.message)
            Result.failure(IllegalStateException("[$cleanModel | ${apiKeyEntry.label}]: ${ex.message}"))
        } catch (ex: GeminiLiveException) {
            val newStatus = when (ex.httpCode) {
                429 -> KeyHealthStatus.RATE_LIMITED
                401, 403 -> KeyHealthStatus.INVALID
                else -> apiKeyEntry.lastStatus
            }
            onKeyStatusChanged(apiKeyEntry.id, newStatus, ex.message)
            Result.failure(IllegalStateException("[$cleanModel | ${apiKeyEntry.label}]: ${ex.message}"))
        } catch (ex: Exception) {
            Result.failure(IllegalStateException("[$cleanModel | ${apiKeyEntry.label}]: ${ex.localizedMessage ?: "Network error"}"))
        }
    }

    suspend fun translateBatchOnEngine(
        cues: List<SubtitleCue>,
        targetLanguage: String,
        apiKeyEntry: ApiKeyEntry,
        model: String
    ): Result<TranslateSubtitlesResult> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) {
            return@withContext Result.success(
                TranslateSubtitlesResult(
                    cues = emptyList(),
                    meta = AiExecutionMeta(modelUsed = model, keyLabelUsed = apiKeyEntry.label)
                )
            )
        }
        val cleanModel = model.trim()
        val apiKey = apiKeyEntry.key.trim()
        val working = mutableListOf<SubtitleCue>()

        for (chunk in cues.chunked(80)) {
            val inputJson = JSONArray().apply {
                chunk.forEachIndexed { idx, cue ->
                    put(JSONObject().apply {
                        put("index", idx)
                        put("text", cue.text)
                    })
                }
            }
            val prompt = """
                Translate each subtitle cue accurately into natural, idiomatic, colloquial $targetLanguage (everyday spoken Iranian Persian if Persian).
                Rules:
                - Conciseness & Readability: Keep each subtitle concise and natural for on-screen reading (never inflate lines into overly long sentences).
                - Faithfulness (NO CENSORSHIP): Translate every word faithfully including profanity, slang, and mature/18+ dialogue with natural everyday equivalents. NEVER censor, omit, sanitize, or soften meaning.
                Return ONLY valid JSON array: [{"index": 0, "text": "..."}]

                $inputJson
            """.trimIndent()

            val payload = JSONObject().apply {
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", prompt))
                        })
                    })
                })
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.35)
                    put("responseMimeType", "application/json")
                })
                put("safetySettings", buildPermissiveSafetySettings())
            }

            try {
                val jsonResponse = executeRestRequestSmart(apiKey, cleanModel, payload)
                val text = extractTextFromResponse(jsonResponse)
                val map = parseTranslatedBatch(text, chunk.size)
                if (map.isEmpty()) {
                    throw IllegalStateException("مدل ترجمه ($cleanModel) خروجی معتبری برنگرداند.")
                }
                val translated = normalizeSubtitleCues(
                    chunk.mapIndexed { idx, original ->
                        original.copy(
                            id = "tr_${original.id}",
                            text = map[idx]?.takeIf { it.isNotBlank() } ?: original.text
                        )
                    }
                )
                working.addAll(translated)
                onKeyStatusChanged(apiKeyEntry.id, KeyHealthStatus.ACTIVE, null)
            } catch (ex: ApiCallException) {
                val newStatus = when (ex.httpCode) {
                    429 -> KeyHealthStatus.RATE_LIMITED
                    401, 403 -> KeyHealthStatus.INVALID
                    else -> apiKeyEntry.lastStatus
                }
                onKeyStatusChanged(apiKeyEntry.id, newStatus, ex.message)
                return@withContext Result.failure(
                    IllegalStateException("[$cleanModel | ${apiKeyEntry.label}]: ${ex.message}")
                )
            } catch (ex: Exception) {
                return@withContext Result.failure(
                    IllegalStateException("[$cleanModel | ${apiKeyEntry.label}]: ${ex.localizedMessage ?: "Network error"}")
                )
            }
        }

        Result.success(
            TranslateSubtitlesResult(
                cues = working,
                meta = AiExecutionMeta(modelUsed = cleanModel, keyLabelUsed = apiKeyEntry.label)
            )
        )
    }

    private fun buildAudioRestPayload(
        model: String,
        restAudio: AudioPayload,
        generalPrompt: String,
        temperature: Double
    ): JSONObject {
        val base64Rest = Base64.encodeToString(restAudio.bytes, Base64.NO_WRAP)
        return if (isDedicatedTranscribeModel(model)) {
            JSONObject().apply {
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().apply {
                                put("inlineData", JSONObject().apply {
                                    put("mimeType", restAudio.mimeType)
                                    put("data", base64Rest)
                                })
                            })
                        })
                    })
                })
                if (model !in noAudioTranscribeConfigModels) {
                    put("generationConfig", JSONObject().apply {
                        put("audioTranscriptionConfig", JSONObject())
                    })
                }
            }
        } else {
            JSONObject().apply {
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", generalPrompt))
                            put(JSONObject().apply {
                                put("inlineData", JSONObject().apply {
                                    put("mimeType", restAudio.mimeType)
                                    put("data", base64Rest)
                                })
                            })
                        })
                    })
                })
                put("generationConfig", JSONObject().apply {
                    put("temperature", temperature)
                    put("responseMimeType", "application/json")
                })
                put("safetySettings", buildPermissiveSafetySettings())
            }
        }
    }

    suspend fun translateSubtitlesColloquial(
        cues: List<SubtitleCue>,
        targetLanguage: String,
        settings: AppSettings,
        startFromPositionMs: Long = 0L,
        onPartialTranslated: (suspend (List<SubtitleCue>, AiExecutionMeta) -> Unit)? = null
    ): Result<TranslateSubtitlesResult> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No subtitles to translate."))
        }

        val workingCues = cues.toMutableList()
        var lastMeta = AiExecutionMeta(
            modelUsed = settings.modelPriorities.subtitleTranslateModels.firstOrNull().orEmpty(),
            keyLabelUsed = ""
        )

        val indexedBatches = workingCues.indices.chunked(45)
        val firstRelevantBatchPos = indexedBatches.indexOfFirst { batchIndices ->
            workingCues[batchIndices.last()].endMs >= startFromPositionMs
        }.coerceAtLeast(0)

        val orderedBatches = if (firstRelevantBatchPos > 0) {
            indexedBatches.drop(firstRelevantBatchPos) + indexedBatches.take(firstRelevantBatchPos)
        } else {
            indexedBatches
        }

        for (batchIndices in orderedBatches) {
            val batchCues = batchIndices.map { workingCues[it] }
            val res = translateSingleBatchCues(batchCues, targetLanguage, settings)
            if (res.isFailure) {
                return@withContext Result.failure(res.exceptionOrNull() ?: IllegalStateException("Translation failed"))
            }

            val (translatedBatch, meta) = res.getOrThrow()
            lastMeta = meta
            batchIndices.forEachIndexed { localIdx, cueIndex ->
                workingCues[cueIndex] = translatedBatch[localIdx]
            }
            onPartialTranslated?.invoke(workingCues.toList(), meta)
        }

        Result.success(TranslateSubtitlesResult(cues = workingCues, meta = lastMeta))
    }

    suspend fun translateCueBatch(
        cues: List<SubtitleCue>,
        targetLanguage: String,
        settings: AppSettings
    ): Result<TranslateSubtitlesResult> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) {
            return@withContext Result.success(
                TranslateSubtitlesResult(
                    cues = emptyList(),
                    meta = AiExecutionMeta(
                        modelUsed = settings.modelPriorities.subtitleTranslateModels.firstOrNull().orEmpty(),
                        keyLabelUsed = ""
                    )
                )
            )
        }

        val working = mutableListOf<SubtitleCue>()
        var lastMeta = AiExecutionMeta(
            modelUsed = settings.modelPriorities.subtitleTranslateModels.firstOrNull().orEmpty(),
            keyLabelUsed = ""
        )

        for (chunk in cues.chunked(80)) {
            val res = translateSingleBatchCues(chunk, targetLanguage, settings)
            if (res.isFailure) {
                return@withContext Result.failure(
                    res.exceptionOrNull() ?: IllegalStateException("Translation failed")
                )
            }
            val (translatedChunk, meta) = res.getOrThrow()
            working.addAll(translatedChunk)
            lastMeta = meta
        }

        Result.success(TranslateSubtitlesResult(cues = working, meta = lastMeta))
    }

    private fun translateSingleBatchCues(
        cues: List<SubtitleCue>,
        targetLanguage: String,
        settings: AppSettings
    ): Result<Pair<List<SubtitleCue>, AiExecutionMeta>> {
        val inputJson = JSONArray().apply {
            cues.forEachIndexed { idx, cue ->
                put(JSONObject().apply {
                    put("index", idx)
                    put("text", cue.text)
                })
            }
        }

        val prompt = """
            Translate each subtitle cue accurately into natural, idiomatic, colloquial $targetLanguage (everyday spoken Iranian Persian if Persian).
            Rules:
            - Conciseness & Readability: Keep each subtitle concise and natural for on-screen reading (never inflate lines into overly long sentences).
            - Faithfulness (NO CENSORSHIP): Translate every word faithfully including profanity, slang, and mature/18+ dialogue with natural everyday equivalents. NEVER censor, omit, sanitize, or soften meaning.
            Return ONLY valid JSON array: [{"index": 0, "text": "..."}]

            $inputJson
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.35)
                put("responseMimeType", "application/json")
            })
            put("safetySettings", buildPermissiveSafetySettings())
        }

        return executeRestWithFailover(AiTaskType.SUBTITLE_TRANSLATE, settings, payload)
            .mapCatching { (jsonResponse, meta) ->
                val text = extractTextFromResponse(jsonResponse)
                val map = parseTranslatedBatch(text, cues.size)
                if (map.isEmpty() && cues.isNotEmpty()) {
                    throw IllegalStateException("مدل ترجمه (${meta.modelUsed}) خروجی معتبری برنگرداند.")
                }
                val translated = normalizeSubtitleCues(
                    cues.mapIndexed { idx, original ->
                        original.copy(
                            id = "tr_${original.id}",
                            text = map[idx]?.takeIf { it.isNotBlank() } ?: original.text
                        )
                    }
                )
                translated to meta
            }
    }

    private sealed class TransportOutcome {
        data class Rest(val json: JSONObject) : TransportOutcome()
        data class LiveWs(val ws: LiveWsResponse) : TransportOutcome()
    }

    private suspend fun executeAudioTaskWithFailover(
        taskType: AiTaskType,
        settings: AppSettings,
        pcm16kBytes: ByteArray,
        restPayloadBuilder: suspend (model: String, forceWav: Boolean) -> JSONObject,
        liveSystemInstruction: String,
        liveUserPrompt: String,
        liveResponseModality: String,
        liveTemperature: Double
    ): Result<Pair<TransportOutcome, AiExecutionMeta>> {
        val keys = settings.apiKeys.filter { it.enabled && it.key.isNotBlank() }
        if (keys.isEmpty()) {
            return Result.failure(
                IllegalStateException("هیچ کلید API فعالی در تنظیمات ثبت نشده است.")
            )
        }

        val models = settings.modelPriorities.modelsFor(taskType)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (models.isEmpty()) {
            return Result.failure(IllegalStateException("هیچ مدلی برای این قابلیت تعریف نشده است."))
        }

        val errors = mutableListOf<String>()

        for (model in models) {
            val totalKeys = keys.size
            val startIdx = lastWorkingKeyIndex.coerceIn(0, totalKeys - 1)

            for (offset in 0 until totalKeys) {
                val keyIdx = (startIdx + offset) % totalKeys
                val entry: ApiKeyEntry = keys[keyIdx]
                val apiKey = entry.key.trim()
                val transport = detectModelTransportFast(model, apiKey)

                try {
                    val outcome = executeWithTransportAndAutoFallback(
                        apiKey = apiKey,
                        model = model,
                        preferredTransport = transport,
                        pcm16kBytes = pcm16kBytes,
                        restPayloadBuilder = restPayloadBuilder,
                        liveSystemInstruction = liveSystemInstruction,
                        liveUserPrompt = liveUserPrompt,
                        liveResponseModality = liveResponseModality,
                        liveTemperature = liveTemperature
                    )
                    lastWorkingKeyIndex = keyIdx
                    onKeyStatusChanged(entry.id, KeyHealthStatus.ACTIVE, null)
                    return Result.success(
                        outcome to AiExecutionMeta(
                            modelUsed = model,
                            keyLabelUsed = entry.label
                        )
                    )
                } catch (ex: ApiCallException) {
                    val newStatus = when (ex.httpCode) {
                        429 -> KeyHealthStatus.RATE_LIMITED
                        401, 403 -> KeyHealthStatus.INVALID
                        else -> entry.lastStatus
                    }
                    onKeyStatusChanged(entry.id, newStatus, ex.message)
                    errors.add("[$model | ${entry.label}]: ${ex.message}")
                    if (ex.httpCode == 400 || ex.httpCode == 404) {
                        break
                    }
                } catch (ex: GeminiLiveException) {
                    val newStatus = when (ex.httpCode) {
                        429 -> KeyHealthStatus.RATE_LIMITED
                        401, 403 -> KeyHealthStatus.INVALID
                        else -> entry.lastStatus
                    }
                    onKeyStatusChanged(entry.id, newStatus, ex.message)
                    errors.add("[$model | ${entry.label}]: ${ex.message}")
                    if (ex.httpCode == 400 || ex.httpCode == 404 || ex.httpCode == 504) {
                        break
                    }
                } catch (ex: Exception) {
                    errors.add("[$model | ${entry.label}]: ${ex.localizedMessage ?: "Network error"}")
                }
            }
        }

        return Result.failure(
            IllegalStateException("همه مدل‌ها و کلیدها با خطا مواجه شدند:\n${errors.takeLast(3).joinToString("\n")}")
        )
    }

    private suspend fun executeWithTransportAndAutoFallback(
        apiKey: String,
        model: String,
        preferredTransport: ModelTransport,
        pcm16kBytes: ByteArray,
        restPayloadBuilder: suspend (model: String, forceWav: Boolean) -> JSONObject,
        liveSystemInstruction: String,
        liveUserPrompt: String,
        liveResponseModality: String,
        liveTemperature: Double
    ): TransportOutcome {
        suspend fun executeRestWithWavFallback(): JSONObject {
            return try {
                executeRestRequestSmart(apiKey, model, restPayloadBuilder(model, false))
            } catch (ex: ApiCallException) {
                if (ex.httpCode == 400) {
                    executeRestRequestSmart(apiKey, model, restPayloadBuilder(model, true))
                } else {
                    throw ex
                }
            }
        }

        return when (preferredTransport) {
            ModelTransport.LIVE_WEBSOCKET -> {
                try {
                    val wsRes = liveWsClient.generateFromAudioChunk(
                        apiKey = apiKey,
                        model = model,
                        wavBytes = pcm16kBytes,
                        systemInstruction = liveSystemInstruction,
                        userPrompt = liveUserPrompt,
                        responseModality = liveResponseModality,
                        temperature = liveTemperature
                    )
                    modelTransportCache[model] = ModelTransport.LIVE_WEBSOCKET
                    TransportOutcome.LiveWs(wsRes)
                } catch (ex: GeminiLiveException) {
                    val msg = ex.message.orEmpty().lowercase()
                    val isExplicitLiveModel = "live" in model.lowercase() || "native-audio" in model.lowercase()
                    val shouldFallbackToRest = !isExplicitLiveModel && ex.httpCode == 400 && (
                        "generatecontent" in msg ||
                            ("bidi" in msg && "not" in msg)
                        )
                    if (shouldFallbackToRest) {
                        modelTransportCache[model] = ModelTransport.REST_GENERATE
                        TransportOutcome.Rest(executeRestWithWavFallback())
                    } else {
                        throw ex
                    }
                }
            }
            ModelTransport.REST_GENERATE -> {
                try {
                    val json = executeRestWithWavFallback()
                    modelTransportCache[model] = ModelTransport.REST_GENERATE
                    TransportOutcome.Rest(json)
                } catch (ex: ApiCallException) {
                    val msg = ex.message.orEmpty().lowercase()
                    val requiresBidiWs = ex.httpCode == 400 && (
                        "bidigeneratecontent" in msg ||
                            "websocket" in msg ||
                            "gemini live api" in msg
                        )
                    if (requiresBidiWs) {
                        modelTransportCache[model] = ModelTransport.LIVE_WEBSOCKET
                        val wsRes = liveWsClient.generateFromAudioChunk(
                            apiKey = apiKey,
                            model = model,
                            wavBytes = pcm16kBytes,
                            systemInstruction = liveSystemInstruction,
                            userPrompt = liveUserPrompt,
                            responseModality = liveResponseModality,
                            temperature = liveTemperature
                        )
                        TransportOutcome.LiveWs(wsRes)
                    } else {
                        throw ex
                    }
                }
            }
        }
    }

    private fun detectModelTransportFast(model: String, apiKey: String): ModelTransport {
        modelTransportCache[model]?.let { return it }

        val lower = model.lowercase()
        val fastGuess = when {
            "live" in lower || "native-audio" in lower -> ModelTransport.LIVE_WEBSOCKET
            "flash" in lower || "pro" in lower || "transcribe" in lower -> ModelTransport.REST_GENERATE
            else -> null
        }
        if (fastGuess != null) {
            modelTransportCache[model] = fastGuess
            return fastGuess
        }

        val detected = runCatching {
            val cleanModel = model.removePrefix("models/")
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel?key=$apiKey"
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                val methods = JSONObject(body).optJSONArray("supportedGenerationMethods")
                    ?: return@runCatching null
                val methodList = buildList {
                    for (i in 0 until methods.length()) add(methods.optString(i))
                }
                val supportsBidi = methodList.any { it.equals("bidiGenerateContent", ignoreCase = true) }
                val supportsRest = methodList.any { it.equals("generateContent", ignoreCase = true) }
                when {
                    supportsBidi && !supportsRest -> ModelTransport.LIVE_WEBSOCKET
                    supportsRest -> ModelTransport.REST_GENERATE
                    supportsBidi -> ModelTransport.LIVE_WEBSOCKET
                    else -> null
                }
            }
        }.getOrNull() ?: ModelTransport.REST_GENERATE

        modelTransportCache[model] = detected
        return detected
    }

    private fun executeRestWithFailover(
        taskType: AiTaskType,
        settings: AppSettings,
        payload: JSONObject
    ): Result<Pair<JSONObject, AiExecutionMeta>> {
        val keys = settings.apiKeys.filter { it.enabled && it.key.isNotBlank() }
        if (keys.isEmpty()) {
            return Result.failure(
                IllegalStateException("هیچ کلید API فعالی در تنظیمات ثبت نشده است.")
            )
        }

        val configuredModels = settings.modelPriorities.modelsFor(taskType)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { isDedicatedTranscribeModel(it) || "live" in it.lowercase() || "native-audio" in it.lowercase() }
        val models = configuredModels.ifEmpty {
            listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        }

        val errors = mutableListOf<String>()

        for (model in models) {
            if (modelTransportCache[model] == ModelTransport.LIVE_WEBSOCKET) {
                continue
            }
            val totalKeys = keys.size
            val startIdx = lastWorkingKeyIndex.coerceIn(0, totalKeys - 1)

            for (offset in 0 until totalKeys) {
                val keyIdx = (startIdx + offset) % totalKeys
                val entry: ApiKeyEntry = keys[keyIdx]
                try {
                    val responseJson = executeRestRequestSmart(entry.key.trim(), model, payload)
                    lastWorkingKeyIndex = keyIdx
                    onKeyStatusChanged(entry.id, KeyHealthStatus.ACTIVE, null)
                    return Result.success(
                        responseJson to AiExecutionMeta(
                            modelUsed = model,
                            keyLabelUsed = entry.label
                        )
                    )
                } catch (ex: ApiCallException) {
                    val msgLower = ex.message.orEmpty().lowercase()
                    if (ex.httpCode == 400 && ("bidigeneratecontent" in msgLower || "websocket" in msgLower)) {
                        modelTransportCache[model] = ModelTransport.LIVE_WEBSOCKET
                    }
                    val newStatus = when (ex.httpCode) {
                        429 -> KeyHealthStatus.RATE_LIMITED
                        401, 403 -> KeyHealthStatus.INVALID
                        else -> entry.lastStatus
                    }
                    onKeyStatusChanged(entry.id, newStatus, ex.message)
                    errors.add("[$model | ${entry.label}]: ${ex.message}")
                    if (ex.httpCode == 400 || ex.httpCode == 404) {
                        break
                    }
                } catch (ex: Exception) {
                    errors.add("[$model | ${entry.label}]: ${ex.localizedMessage ?: "Network error"}")
                }
            }
        }

        return Result.failure(
            IllegalStateException("همه مدل‌ها و کلیدها با خطا مواجه شدند:\n${errors.takeLast(3).joinToString("\n")}")
        )
    }

    private fun executeRestRequestSmart(apiKey: String, model: String, payload: JSONObject): JSONObject {
        var effectivePayload = adaptPayloadForModel(payload, model)
        if (model in noThinkingSupportModels) {
            effectivePayload = stripGenConfigField(effectivePayload, "thinkingConfig")
        }
        if (model in noAudioTranscribeConfigModels) {
            effectivePayload = stripGenConfigField(effectivePayload, "audioTranscriptionConfig")
        }
        if (model in noSafetySettingsModels) {
            effectivePayload.remove("safetySettings")
        }

        var lastException: ApiCallException? = null
        for (attempt in 0 until 5) {
            try {
                return executeRestRequest(apiKey, model, effectivePayload)
            } catch (ex: ApiCallException) {
                lastException = ex
                val lower = ex.message.orEmpty().lowercase()
                if (ex.httpCode != 400) throw ex
                if ("bidigeneratecontent" in lower || "websocket" in lower || "gemini live api" in lower) {
                    throw ex
                }

                val genCfg = effectivePayload.optJSONObject("generationConfig")
                val isInvalidArgHint = "invalid" in lower || "argument" in lower || "unknown" in lower
                when {
                    effectivePayload.has("safetySettings") &&
                        ("safety" in lower || "harm" in lower || "threshold" in lower) -> {
                        noSafetySettingsModels.add(model)
                        effectivePayload = JSONObject(effectivePayload.toString()).apply { remove("safetySettings") }
                    }
                    genCfg?.has("thinkingConfig") == true &&
                        ("thinking" in lower || "budget" in lower || "level" in lower || isInvalidArgHint) -> {
                        noThinkingSupportModels.add(model)
                        effectivePayload = stripGenConfigField(effectivePayload, "thinkingConfig")
                    }
                    genCfg?.has("audioTranscriptionConfig") == true &&
                        ("audiotranscriptionconfig" in lower || isInvalidArgHint) -> {
                        noAudioTranscribeConfigModels.add(model)
                        effectivePayload = stripGenConfigField(effectivePayload, "audioTranscriptionConfig")
                    }
                    genCfg?.has("responseMimeType") == true &&
                        ("responsemimetype" in lower || "response_mime_type" in lower || "json" in lower || isInvalidArgHint) -> {
                        effectivePayload = stripGenConfigField(effectivePayload, "responseMimeType")
                    }
                    effectivePayload.has("safetySettings") && isInvalidArgHint -> {
                        noSafetySettingsModels.add(model)
                        effectivePayload = JSONObject(effectivePayload.toString()).apply { remove("safetySettings") }
                    }
                    else -> throw ex
                }
            }
        }
        throw (lastException ?: ApiCallException(400, "Request contains an invalid argument."))
    }

    private fun stripGenConfigField(payload: JSONObject, field: String): JSONObject {
        val copy = JSONObject(payload.toString())
        val genCfg = copy.optJSONObject("generationConfig")
        genCfg?.remove(field)
        if (genCfg != null && genCfg.length() == 0) {
            copy.remove("generationConfig")
        }
        return copy
    }

    private fun executeRestRequest(apiKey: String, model: String, payload: JSONObject): JSONObject {
        val cleanModel = model.removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:generateContent?key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyString = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val msg = runCatching {
                    JSONObject(bodyString).getJSONObject("error").getString("message")
                }.getOrDefault("HTTP ${response.code}")
                throw ApiCallException(response.code, msg)
            }
            return JSONObject(bodyString)
        }
    }

    private fun isDedicatedTranscribeModel(model: String): Boolean {
        return "transcribe" in model.lowercase()
    }

    private fun extractTextFromResponse(response: JSONObject): String {
        val candidates = response.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text")
            if (text.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(text)
            }
        }
        return sb.toString().trim()
    }

    private class ApiCallException(val httpCode: Int, message: String) : Exception(message)

    internal companion object {
        fun adaptPayloadForModel(payload: JSONObject, model: String): JSONObject {
            val copy = JSONObject(payload.toString())
            val genCfg = copy.optJSONObject("generationConfig") ?: return copy
            val lower = model.lowercase()

            // Dedicated transcribe models do not accept thinkingConfig or responseMimeType
            if ("transcribe" in lower) {
                genCfg.remove("thinkingConfig")
                genCfg.remove("responseMimeType")
                if (genCfg.length() == 0) copy.remove("generationConfig")
                return copy
            }

            // Gemini 3.x models deprecate thinkingBudget and require thinkingLevel (MINIMAL/LOW),
            // whereas Gemini 2.5 non-pro models use thinkingBudget: 0.
            when {
                "gemini-3" in lower -> {
                    val level = if ("pro" in lower) "LOW" else "MINIMAL"
                    genCfg.put("thinkingConfig", JSONObject().put("thinkingLevel", level))
                }
                "gemini-2.5" in lower && "pro" !in lower -> {
                    genCfg.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
                else -> {
                    genCfg.remove("thinkingConfig")
                }
            }
            if (genCfg.length() == 0) copy.remove("generationConfig")
            return copy
        }

        fun parseTimedCues(
            rawText: String,
            chunkStartMs: Long,
            chunkDurationMs: Long,
            prefix: String
        ): List<SubtitleCue> {
            val cleaned = cleanJsonFence(rawText)
            if (cleaned.isBlank()) return emptyList()

            val arrayStart = cleaned.indexOf('[')
            val arrayEnd = cleaned.lastIndexOf(']')
            val jsonCandidate = if (arrayStart >= 0 && arrayEnd > arrayStart) {
                cleaned.substring(arrayStart, arrayEnd + 1)
            } else {
                cleaned
            }

            val parsedJson = runCatching {
                val array = JSONArray(jsonCandidate)
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.getJSONObject(i)
                        val sOff = obj.optLong("startOffsetMs", 0L).coerceIn(0L, chunkDurationMs)
                        val eOff = obj.optLong("endOffsetMs", (sOff + 2500L).coerceAtMost(chunkDurationMs))
                            .coerceIn(sOff + 200L, chunkDurationMs + 1000L)
                        val text = obj.optString("text").trim()
                        if (text.isNotEmpty()) {
                            add(
                                SubtitleCue(
                                    id = "${prefix}_${chunkStartMs}_$i",
                                    startMs = chunkStartMs + sOff,
                                    endMs = chunkStartMs + eOff,
                                    text = text
                                )
                            )
                        }
                    }
                }
            }.getOrNull()

            if (parsedJson != null) return parsedJson

            val regexObjects = Regex("""\{\s*"startOffsetMs"\s*:\s*(\d+)\s*,\s*"endOffsetMs"\s*:\s*(\d+)\s*,\s*"text"\s*:\s*"((?:[^"\\]|\\.)*)"\s*\}""")
                .findAll(cleaned)
                .mapIndexedNotNull { idx, match ->
                    val sOff = match.groupValues[1].toLongOrNull()?.coerceIn(0L, chunkDurationMs) ?: 0L
                    val eOff = match.groupValues[2].toLongOrNull()?.coerceIn(sOff + 200L, chunkDurationMs + 1000L)
                        ?: (sOff + 2500L).coerceAtMost(chunkDurationMs)
                    val txt = match.groupValues[3]
                        .replace("\\\"", "\"")
                        .replace("\\n", "\n")
                        .trim()
                    if (txt.isNotEmpty()) {
                        SubtitleCue(
                            id = "${prefix}_${chunkStartMs}_$idx",
                            startMs = chunkStartMs + sOff,
                            endMs = chunkStartMs + eOff,
                            text = txt
                        )
                    } else null
                }
                .toList()
            if (regexObjects.isNotEmpty()) return regexObjects

            val stripped = cleaned.replace("[", "").replace("]", "").trim()
            if (stripped.isBlank()) return emptyList()
            return splitPlainTextIntoTimedCues(stripped, chunkStartMs, chunkDurationMs, prefix)
        }

        private fun splitPlainTextIntoTimedCues(
            text: String,
            chunkStartMs: Long,
            chunkDurationMs: Long,
            prefix: String
        ): List<SubtitleCue> {
            val sentences = text.split(Regex("(?<=[.!?؟،\\n])\\s+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(text.trim()) }
                .filter { it.isNotEmpty() }
            if (sentences.isEmpty()) return emptyList()

            val totalChars = sentences.sumOf { it.length }.coerceAtLeast(1)
            val result = mutableListOf<SubtitleCue>()
            var cursorMs = chunkStartMs
            val endLimitMs = chunkStartMs + chunkDurationMs

            sentences.forEachIndexed { idx, line ->
                val sliceMs = if (idx == sentences.lastIndex) {
                    (endLimitMs - cursorMs).coerceAtLeast(900L)
                } else {
                    ((chunkDurationMs * line.length.toLong()) / totalChars).coerceAtLeast(1100L)
                }
                val cueEnd = (cursorMs + sliceMs).coerceAtMost(endLimitMs + 600L)
                result.add(
                    SubtitleCue(
                        id = "${prefix}_${chunkStartMs}_$idx",
                        startMs = cursorMs,
                        endMs = cueEnd,
                        text = line
                    )
                )
                cursorMs = cueEnd
            }
            return result
        }

        fun parseTranslatedBatch(rawText: String, expectedCount: Int = 0): Map<Int, String> {
            val cleaned = cleanJsonFence(rawText)
            if (cleaned.isBlank()) return emptyMap()

            val arrayStart = cleaned.indexOf('[')
            val arrayEnd = cleaned.lastIndexOf(']')
            val arrayFromObject = if (arrayStart < 0 && cleaned.startsWith("{")) {
                runCatching {
                    val obj = JSONObject(cleaned)
                    val keys = obj.keys()
                    var found: JSONArray? = null
                    while (keys.hasNext()) {
                        val arr = obj.optJSONArray(keys.next())
                        if (arr != null) {
                            found = arr
                            break
                        }
                    }
                    found
                }.getOrNull()
            } else {
                null
            }

            val parsedArray = arrayFromObject ?: runCatching {
                val jsonCandidate = if (arrayStart >= 0 && arrayEnd > arrayStart) {
                    cleaned.substring(arrayStart, arrayEnd + 1)
                } else {
                    cleaned
                }
                JSONArray(jsonCandidate)
            }.getOrNull()

            if (parsedArray != null) {
                val map = buildMap {
                    for (i in 0 until parsedArray.length()) {
                        val obj = parsedArray.optJSONObject(i) ?: continue
                        val idx = obj.optInt("index", i)
                        val text = obj.optString("text").trim()
                        if (text.isNotEmpty()) {
                            put(idx, text)
                        }
                    }
                }
                if (map.isNotEmpty()) return map
            }

            val regexMap = Regex("""\{\s*"index"\s*:\s*(\d+)\s*,\s*"text"\s*:\s*"((?:[^"\\]|\\.)*)"\s*\}""")
                .findAll(cleaned)
                .mapNotNull { m ->
                    val idx = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                    val txt = m.groupValues[2].replace("\\\"", "\"").replace("\\n", "\n").trim()
                    if (txt.isNotEmpty()) idx to txt else null
                }
                .toMap()
            if (regexMap.isNotEmpty()) return regexMap

            if (expectedCount == 1 && !cleaned.startsWith("{") && !cleaned.startsWith("[")) {
                return mapOf(0 to cleaned)
            }
            return emptyMap()
        }

        private fun cleanJsonFence(raw: String): String {
            return raw.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        }

        fun buildPermissiveSafetySettings(): JSONArray {
            val categories = listOf(
                "HARM_CATEGORY_HARASSMENT",
                "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                "HARM_CATEGORY_DANGEROUS_CONTENT"
            )
            return JSONArray().apply {
                for (cat in categories) {
                    put(JSONObject().apply {
                        put("category", cat)
                        put("threshold", "BLOCK_NONE")
                    })
                }
            }
        }

        /**
         * Ensures generated or translated subtitles stay balanced and readable:
         * - Preserves 1-3 short sentences together cleanly up to ~88 characters.
         * - Splits overly long monologue cues at sentence or clause boundaries without producing tiny half-cut fragments.
         */
        fun normalizeSubtitleCues(
            cues: List<SubtitleCue>,
            maxCharsPerCue: Int = 88,
            minPartChars: Int = 22
        ): List<SubtitleCue> {
            if (cues.isEmpty()) return emptyList()
            val out = mutableListOf<SubtitleCue>()

            for (cue in cues) {
                val cleanText = cue.text.replace(Regex("\\s+"), " ").trim()
                if (cleanText.isEmpty()) continue
                val totalDur = (cue.endMs - cue.startMs).coerceAtLeast(1000L)

                if (cleanText.length <= maxCharsPerCue) {
                    out.add(cue.copy(text = cleanText))
                    continue
                }

                // 1. Split by sentence punctuation first and group short adjacent sentences (up to maxCharsPerCue)
                val sentenceUnits = cleanText.split(Regex("(?<=[.!?؟…])\\s+"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                val balancedParts = mutableListOf<String>()
                var currentGroup = StringBuilder()

                fun flushGroup() {
                    if (currentGroup.isNotEmpty()) {
                        balancedParts.add(currentGroup.toString().trim())
                        currentGroup.clear()
                    }
                }

                for (unit in sentenceUnits) {
                    if (unit.length > maxCharsPerCue) {
                        flushGroup()
                        balancedParts.addAll(splitOversizedSentence(unit, maxCharsPerCue, minPartChars))
                    } else if (currentGroup.isEmpty()) {
                        currentGroup.append(unit)
                    } else if (currentGroup.length + 1 + unit.length <= maxCharsPerCue) {
                        currentGroup.append(' ').append(unit)
                    } else {
                        flushGroup()
                        currentGroup.append(unit)
                    }
                }
                flushGroup()

                // Merge any accidental short trailing fragment back into the previous segment if reasonable
                if (balancedParts.size >= 2 && balancedParts.last().length < minPartChars) {
                    val tail = balancedParts.removeAt(balancedParts.lastIndex)
                    balancedParts[balancedParts.lastIndex] = "${balancedParts.last()} $tail"
                }

                if (balancedParts.size <= 1) {
                    out.add(cue.copy(text = balancedParts.firstOrNull() ?: cleanText))
                } else {
                    val totalChars = balancedParts.sumOf { it.length }.coerceAtLeast(1)
                    var cursorMs = cue.startMs
                    balancedParts.forEachIndexed { idx, part ->
                        val partDur = if (idx == balancedParts.lastIndex) {
                            (cue.endMs - cursorMs).coerceAtLeast(900L)
                        } else {
                            ((totalDur * part.length.toLong()) / totalChars).coerceAtLeast(1100L)
                        }
                        val partEnd = if (idx == balancedParts.lastIndex) {
                            maxOf(cue.endMs, cursorMs + partDur)
                        } else {
                            minOf(cue.endMs - (balancedParts.size - 1 - idx) * 600L, cursorMs + partDur)
                                .coerceAtLeast(cursorMs + 800L)
                        }
                        out.add(
                            SubtitleCue(
                                id = "${cue.id}_p$idx",
                                startMs = cursorMs,
                                endMs = partEnd,
                                text = part
                            )
                        )
                        cursorMs = partEnd
                    }
                }
            }
            return out
        }

        private fun splitOversizedSentence(
            sentence: String,
            maxChars: Int,
            minPartChars: Int
        ): List<String> {
            val clauses = sentence.split(Regex("(?<=[,،;:\\-])\\s+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            val pieces = mutableListOf<String>()
            val buf = StringBuilder()

            fun flushBuf() {
                if (buf.isNotEmpty()) {
                    pieces.add(buf.toString().trim())
                    buf.clear()
                }
            }

            for (clause in clauses) {
                if (clause.length > maxChars) {
                    flushBuf()
                    pieces.addAll(splitByWordCountTarget(clause, maxChars, minPartChars))
                } else if (buf.isEmpty()) {
                    buf.append(clause)
                } else if (buf.length + 1 + clause.length <= maxChars) {
                    buf.append(' ').append(clause)
                } else {
                    flushBuf()
                    buf.append(clause)
                }
            }
            flushBuf()

            if (pieces.size >= 2 && pieces.last().length < minPartChars) {
                val tail = pieces.removeAt(pieces.lastIndex)
                pieces[pieces.lastIndex] = "${pieces.last()} $tail"
            }
            return pieces.ifEmpty { listOf(sentence) }
        }

        private fun splitByWordCountTarget(
            text: String,
            maxChars: Int,
            minPartChars: Int
        ): List<String> {
            val words = text.split(' ').filter { it.isNotBlank() }
            if (words.size <= 3) return listOf(text)

            val chunkCount = ((text.length + maxChars - 1) / maxChars).coerceAtLeast(2)
            val targetLen = (text.length / chunkCount).coerceIn(minPartChars, maxChars)
            val parts = mutableListOf<String>()
            val cur = StringBuilder()

            for (w in words) {
                if (cur.isEmpty()) {
                    cur.append(w)
                } else if (cur.length + 1 + w.length <= targetLen || parts.size == chunkCount - 1) {
                    cur.append(' ').append(w)
                } else {
                    parts.add(cur.toString())
                    cur.clear()
                    cur.append(w)
                }
            }
            if (cur.isNotEmpty()) {
                parts.add(cur.toString())
            }
            if (parts.size >= 2 && parts.last().length < minPartChars) {
                val tail = parts.removeAt(parts.lastIndex)
                parts[parts.lastIndex] = "${parts.last()} $tail"
            }
            return parts
        }
    }
}
