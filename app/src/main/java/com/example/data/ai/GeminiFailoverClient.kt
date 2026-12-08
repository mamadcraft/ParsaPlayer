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

data class LiveDubChunkResult(
    val dubbedAudioWav: ByteArray?,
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
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    private val liveWsClient = GeminiLiveWebSocketClient(client)
    private val modelTransportCache = ConcurrentHashMap<String, ModelTransport>()
    private val noThinkingSupportModels = ConcurrentHashMap.newKeySet<String>()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private var lastWorkingKeyIndex = 0

    suspend fun testApiKey(apiKey: String, model: String = "gemini-3.5-flash"): Result<String> =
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
        compressedRestAudio: AudioPayload,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        settings: AppSettings,
        directTranslateLanguage: String? = null
    ): Result<TranscribeChunkResult> = withContext(Dispatchers.IO) {
        val base64Rest = Base64.encodeToString(compressedRestAudio.bytes, Base64.NO_WRAP)
        val clipSec = (chunkDurationMs / 1000L).coerceAtLeast(1L)

        val prompt = if (!directTranslateLanguage.isNullOrBlank()) {
            """
                Listen to this $clipSec-second audio clip.
                Transcribe AND translate all spoken dialogue directly into natural, fluent, colloquial $directTranslateLanguage (smooth everyday spoken tone if Persian, never stiff/literal).
                Return ONLY valid JSON array (no markdown):
                [{"startOffsetMs": 300, "endOffsetMs": 3100, "text": "Translated cue"}]
                Rules:
                - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
                - If there is no speech, return [].
            """.trimIndent()
        } else {
            """
                Listen to this $clipSec-second audio clip.
                Transcribe all spoken dialogue into accurate timed subtitle cues in the original spoken language.
                Return ONLY valid JSON array (no markdown):
                [{"startOffsetMs": 300, "endOffsetMs": 3100, "text": "Spoken cue"}]
                Rules:
                - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
                - If there is no speech, return [].
            """.trimIndent()
        }

        val restPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", compressedRestAudio.mimeType)
                                put("data", base64Rest)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", if (directTranslateLanguage.isNullOrBlank()) 0.1 else 0.3)
                put("responseMimeType", "application/json")
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            })
        }

        executeAudioTaskWithFailover(
            taskType = AiTaskType.TRANSCRIBE,
            settings = settings,
            pcm16kBytes = pcm16kBytes,
            restPayload = restPayload,
            liveSystemInstruction = "You are a fast, accurate subtitle transcriber and translator.",
            liveUserPrompt = prompt,
            liveResponseModality = "TEXT",
            liveTemperature = 0.15
        ).map { (outcome, meta) ->
            val rawText = when (outcome) {
                is TransportOutcome.Rest -> extractTextFromResponse(outcome.json)
                is TransportOutcome.LiveWs -> outcome.ws.text
            }
            val prefix = if (directTranslateLanguage.isNullOrBlank()) "ai_tr" else "ai_tl"
            val cues = parseTimedCues(rawText, chunkStartMs, chunkDurationMs, prefix)
            TranscribeChunkResult(cues = cues, meta = meta)
        }
    }

    suspend fun liveTranslateAudioChunk(
        pcm16kBytes: ByteArray,
        compressedRestAudio: AudioPayload,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        targetLanguage: String,
        settings: AppSettings
    ): Result<LiveDubChunkResult> = withContext(Dispatchers.IO) {
        val base64Rest = Base64.encodeToString(compressedRestAudio.bytes, Base64.NO_WRAP)
        val clipSec = (chunkDurationMs / 1000L).coerceAtLeast(1L)

        val audioDubInstruction = """
            You are a real-time professional dubbing voice actor.
            Listen to the ENTIRE $clipSec-second audio clip from start to finish and speak a natural, fluent, colloquial dubbing translation in $targetLanguage, matching the speaker's emotion and pacing.
            Speak ONLY the dubbed translation directly—no introductions or explanations.
        """.trimIndent()

        val restAudioPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", audioDubInstruction))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", compressedRestAudio.mimeType)
                                put("data", base64Rest)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().apply { put("AUDIO") })
            })
        }

        val liveOrAudioAttempt = executeAudioTaskWithFailover(
            taskType = AiTaskType.LIVE_TRANSLATE,
            settings = settings,
            pcm16kBytes = pcm16kBytes,
            restPayload = restAudioPayload,
            liveSystemInstruction = audioDubInstruction,
            liveUserPrompt = "",
            liveResponseModality = "AUDIO",
            liveTemperature = 0.4,
            requireAudioOutput = true
        )

        if (liveOrAudioAttempt.isSuccess) {
            val (outcome, meta) = liveOrAudioAttempt.getOrThrow()
            val wavAudio = when (outcome) {
                is TransportOutcome.Rest -> extractAudioFromResponse(outcome.json)
                is TransportOutcome.LiveWs -> outcome.ws.audioWavBytes
            }
            val textNote = when (outcome) {
                is TransportOutcome.Rest -> extractTextFromResponse(outcome.json)
                is TransportOutcome.LiveWs -> outcome.ws.text
            }
            if (wavAudio != null && wavAudio.size > 44) {
                val cues = if (textNote.isNotBlank()) {
                    splitPlainTextIntoTimedCues(textNote, chunkStartMs, chunkDurationMs, "dub")
                } else {
                    emptyList()
                }
                return@withContext Result.success(
                    LiveDubChunkResult(dubbedAudioWav = wavAudio, cues = cues, meta = meta)
                )
            }
        }

        // Only if NO Live/Audio model succeeded in returning audio, fall back to TTS script generation
        // across non-Live REST models so TTS can still dub the segment.
        val scriptPrompt = """
            Listen to this $clipSec-second clip.
            Translate all spoken dialogue directly into fluent, natural colloquial $targetLanguage for voiceover dubbing.
            Return ONLY JSON array:
            [{"startOffsetMs": 300, "endOffsetMs": 3000, "text": "Line"}]
            If no speech, return [].
        """.trimIndent()

        val scriptPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", scriptPrompt))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", compressedRestAudio.mimeType)
                                put("data", base64Rest)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.3)
                put("responseMimeType", "application/json")
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            })
        }

        executeRestWithFailover(AiTaskType.LIVE_TRANSLATE, settings, scriptPayload).map { (resp, meta) ->
            val inlineAudio = extractAudioFromResponse(resp)
            val text = extractTextFromResponse(resp)
            val cues = parseTimedCues(text, chunkStartMs, chunkDurationMs, "ai_dub")
            LiveDubChunkResult(dubbedAudioWav = inlineAudio, cues = cues, meta = meta)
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
            val inputJson = JSONArray().apply {
                batchIndices.forEachIndexed { localIdx, cueIndex ->
                    put(JSONObject().apply {
                        put("index", localIdx)
                        put("text", workingCues[cueIndex].text)
                    })
                }
            }

            val prompt = """
                Translate these subtitles into natural, idiomatic, colloquial $targetLanguage (everyday spoken Iranian Persian if Persian, preserving tone and brevity).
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
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                })
            }

            val res = executeRestWithFailover(AiTaskType.SUBTITLE_TRANSLATE, settings, payload)
            if (res.isFailure) {
                return@withContext Result.failure(res.exceptionOrNull() ?: IllegalStateException("Translation failed"))
            }

            val (jsonResponse, meta) = res.getOrThrow()
            lastMeta = meta
            val text = extractTextFromResponse(jsonResponse)
            val map = parseTranslatedBatch(text)

            batchIndices.forEachIndexed { localIdx, cueIndex ->
                val original = workingCues[cueIndex]
                workingCues[cueIndex] = original.copy(
                    id = "tr_${original.id}",
                    text = map[localIdx]?.takeIf { it.isNotBlank() } ?: original.text
                )
            }

            onPartialTranslated?.invoke(workingCues.toList(), meta)
        }

        Result.success(TranslateSubtitlesResult(cues = workingCues, meta = lastMeta))
    }

    private sealed class TransportOutcome {
        data class Rest(val json: JSONObject) : TransportOutcome()
        data class LiveWs(val ws: LiveWsResponse) : TransportOutcome()
    }

    private suspend fun executeAudioTaskWithFailover(
        taskType: AiTaskType,
        settings: AppSettings,
        pcm16kBytes: ByteArray,
        restPayload: JSONObject,
        liveSystemInstruction: String,
        liveUserPrompt: String,
        liveResponseModality: String,
        liveTemperature: Double,
        requireAudioOutput: Boolean = false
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
                val transport = detectModelTransportFast(model, apiKey, taskType)

                try {
                    val outcome = executeWithTransportAndAutoFallback(
                        apiKey = apiKey,
                        model = model,
                        preferredTransport = transport,
                        pcm16kBytes = pcm16kBytes,
                        restPayload = restPayload,
                        liveSystemInstruction = liveSystemInstruction,
                        liveUserPrompt = liveUserPrompt,
                        liveResponseModality = liveResponseModality,
                        liveTemperature = liveTemperature
                    )
                    if (requireAudioOutput) {
                        val hasAudio = when (outcome) {
                            is TransportOutcome.Rest -> extractAudioFromResponse(outcome.json) != null
                            is TransportOutcome.LiveWs -> outcome.ws.audioWavBytes != null
                        }
                        if (!hasAudio) {
                            errors.add("[$model | ${entry.label}]: Returned text without dubbed audio")
                            continue
                        }
                    }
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

    private suspend fun executeWithTransportAndAutoFallback(
        apiKey: String,
        model: String,
        preferredTransport: ModelTransport,
        pcm16kBytes: ByteArray,
        restPayload: JSONObject,
        liveSystemInstruction: String,
        liveUserPrompt: String,
        liveResponseModality: String,
        liveTemperature: Double
    ): TransportOutcome {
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
                    val isExplicitRestModel = "live" !in model.lowercase() && "native-audio" !in model.lowercase()
                    val shouldFallbackToRest = isExplicitRestModel && ex.httpCode == 400 && (
                        "generatecontent" in msg ||
                            ("bidi" in msg && "not" in msg)
                        )
                    if (shouldFallbackToRest) {
                        modelTransportCache[model] = ModelTransport.REST_GENERATE
                        TransportOutcome.Rest(executeRestRequestSmart(apiKey, model, restPayload))
                    } else {
                        throw ex
                    }
                }
            }
            ModelTransport.REST_GENERATE -> {
                try {
                    val json = executeRestRequestSmart(apiKey, model, restPayload)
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

    /**
     * Zero-latency protocol detection for known Gemini naming patterns + metadata lookup fallback
     * for custom/unknown model IDs.
     */
    private fun detectModelTransportFast(model: String, apiKey: String, taskType: AiTaskType): ModelTransport {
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
                    supportsBidi && taskType == AiTaskType.LIVE_TRANSLATE -> ModelTransport.LIVE_WEBSOCKET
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

        val models = settings.modelPriorities.modelsFor(taskType)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (models.isEmpty()) {
            return Result.failure(IllegalStateException("هیچ مدلی برای این قابلیت تعریف نشده است."))
        }

        val errors = mutableListOf<String>()

        for (model in models) {
            if (modelTransportCache[model] == ModelTransport.LIVE_WEBSOCKET && taskType == AiTaskType.SUBTITLE_TRANSLATE) {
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

    /**
     * Strips `thinkingConfig` automatically if a model does not support disabling thinking.
     */
    private fun executeRestRequestSmart(apiKey: String, model: String, payload: JSONObject): JSONObject {
        val effectivePayload = if (model in noThinkingSupportModels) {
            stripThinkingConfig(payload)
        } else {
            payload
        }
        return try {
            executeRestRequest(apiKey, model, effectivePayload)
        } catch (ex: ApiCallException) {
            val lower = ex.message.orEmpty().lowercase()
            if (ex.httpCode == 400 && ("thinking" in lower || "unknown name" in lower)) {
                noThinkingSupportModels.add(model)
                executeRestRequest(apiKey, model, stripThinkingConfig(payload))
            } else {
                throw ex
            }
        }
    }

    private fun stripThinkingConfig(payload: JSONObject): JSONObject {
        val copy = JSONObject(payload.toString())
        copy.optJSONObject("generationConfig")?.remove("thinkingConfig")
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

    private fun extractAudioFromResponse(response: JSONObject): ByteArray? {
        val candidates = response.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return null

        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue
            val mime = inlineData.optString("mimeType", inlineData.optString("mime_type", ""))
            val dataB64 = inlineData.optString("data")
            if (mime.startsWith("audio/") && dataB64.isNotBlank()) {
                val decoded = Base64.decode(dataB64, Base64.DEFAULT)
                return if (mime.contains("pcm") || mime.contains("L16")) {
                    AudioChunkExtractor.wrapPcmAsWav(decoded, 24000, 1, 16)
                } else {
                    decoded
                }
            }
        }
        return null
    }

    private fun parseTimedCues(
        rawText: String,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        prefix: String
    ): List<SubtitleCue> {
        val cleaned = cleanJsonFence(rawText)
        if (cleaned.isBlank()) return emptyList()

        // Extract JSON array slice cleanly even if model included preamble/epilogue text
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

        // Recover partial JSON objects if streaming truncated closing bracket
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

        // Live audio-transcription fallback: split plain text sentences proportionally across chunk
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

    private fun parseTranslatedBatch(rawText: String): Map<Int, String> {
        val cleaned = cleanJsonFence(rawText)
        return runCatching {
            val array = JSONArray(cleaned)
            buildMap {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val idx = obj.optInt("index", i)
                    val text = obj.optString("text").trim()
                    if (text.isNotEmpty()) {
                        put(idx, text)
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun cleanJsonFence(raw: String): String {
        return raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    private class ApiCallException(val httpCode: Int, message: String) : Exception(message)
}
