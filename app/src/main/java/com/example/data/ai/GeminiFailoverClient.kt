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
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val liveWsClient = GeminiLiveWebSocketClient(client)
    private val modelTransportCache = ConcurrentHashMap<String, ModelTransport>()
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
        wavBytes: ByteArray,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        settings: AppSettings
    ): Result<TranscribeChunkResult> = withContext(Dispatchers.IO) {
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val prompt = """
            Listen carefully to this ${((chunkDurationMs / 1000L).coerceAtLeast(1L))}-second audio clip from a video.
            Transcribe all spoken dialogue into accurate timed subtitle cues.
            Return ONLY valid JSON (no markdown fences) as an array of objects:
            [{"startOffsetMs": 500, "endOffsetMs": 3200, "text": "Spoken sentence here"}]
            Rules:
            - startOffsetMs and endOffsetMs must be integers in milliseconds relative to the start of this clip (0 to $chunkDurationMs).
            - Keep the original spoken language.
            - If there is no speech, return [].
        """.trimIndent()

        val restPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "audio/wav")
                                put("data", base64Audio)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
            })
        }

        executeAudioTaskWithFailover(
            taskType = AiTaskType.TRANSCRIBE,
            settings = settings,
            wavBytes = wavBytes,
            restPayload = restPayload,
            liveSystemInstruction = "You are a precise audio-to-subtitle transcriber.",
            liveUserPrompt = prompt,
            liveResponseModality = "TEXT",
            liveTemperature = 0.1
        ).map { (outcome, meta) ->
            val rawText = when (outcome) {
                is TransportOutcome.Rest -> extractTextFromResponse(outcome.json)
                is TransportOutcome.LiveWs -> outcome.ws.text
            }
            val cues = parseTimedCues(rawText, chunkStartMs, chunkDurationMs, "ai_tr")
            TranscribeChunkResult(cues = cues, meta = meta)
        }
    }

    suspend fun liveTranslateAudioChunk(
        wavBytes: ByteArray,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        targetLanguage: String,
        settings: AppSettings
    ): Result<LiveDubChunkResult> = withContext(Dispatchers.IO) {
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val clipSec = (chunkDurationMs / 1000L).coerceAtLeast(1L)

        val audioDubPrompt = """
            You are a real-time cinematic dubbing voice actor.
            Listen carefully to the spoken audio clip ($clipSec seconds) and dub/translate the dialogue naturally and colloquially into $targetLanguage.
            Keep pacing matched to the original clip duration so it sounds natural as live dubbing.
        """.trimIndent()

        val restAudioPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", audioDubPrompt))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "audio/wav")
                                put("data", base64Audio)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().apply {
                    put("AUDIO")
                })
            })
        }

        // Try Live API WebSocket / native AUDIO dubbing first across models
        val liveOrAudioAttempt = executeAudioTaskWithFailover(
            taskType = AiTaskType.LIVE_TRANSLATE,
            settings = settings,
            wavBytes = wavBytes,
            restPayload = restAudioPayload,
            liveSystemInstruction = audioDubPrompt,
            liveUserPrompt = "Translate and speak the dialogue from the audio naturally in colloquial $targetLanguage.",
            liveResponseModality = "AUDIO",
            liveTemperature = 0.4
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
            if (wavAudio != null) {
                val cues = if (textNote.isNotBlank()) {
                    listOf(
                        SubtitleCue(
                            id = "dub_${chunkStartMs}",
                            startMs = chunkStartMs,
                            endMs = chunkStartMs + chunkDurationMs,
                            text = textNote
                        )
                    )
                } else {
                    emptyList()
                }
                return@withContext Result.success(
                    LiveDubChunkResult(dubbedAudioWav = wavAudio, cues = cues, meta = meta)
                )
            }
        }

        // Timed colloquial dubbing script fallback (for text-only Flash models + Android TTS dubbing)
        val scriptPrompt = """
            Listen to this $clipSec-second video audio clip.
            Translate all spoken dialogue directly into fluent, natural, colloquial $targetLanguage (matching emotion, slang, and everyday spoken tone).
            Return ONLY a valid JSON array of timed dubbing cues:
            [{"startOffsetMs": 400, "endOffsetMs": 3100, "text": "Translated line"}]
            Rules:
            - startOffsetMs and endOffsetMs in ms relative to clip start (0 to $chunkDurationMs).
            - Keep lines concise enough to be spoken naturally in that duration.
            - If there is no speech, return [].
        """.trimIndent()

        val scriptPayload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", scriptPrompt))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "audio/wav")
                                put("data", base64Audio)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.35)
                put("responseMimeType", "application/json")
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

        // Order batches so the batch starting at the user's current playback position translates FIRST!
        val indexedBatches = workingCues.indices.chunked(30)
        val firstRelevantBatchPos = indexedBatches.indexOfFirst { batchIndices ->
            val lastIdx = batchIndices.last()
            workingCues[lastIdx].endMs >= startFromPositionMs
        }.coerceAtLeast(0)

        val orderedBatches = if (firstRelevantBatchPos > 0) {
            indexedBatches.drop(firstRelevantBatchPos) + indexedBatches.take(firstRelevantBatchPos)
        } else {
            indexedBatches
        }

        for (batchIndices in orderedBatches) {
            val inputJson = JSONArray().apply {
                batchIndices.forEachIndexed { localIdx, _ ->
                    put(JSONObject().apply {
                        put("index", localIdx)
                        put("text", workingCues[batchIndices[localIdx]].text)
                    })
                }
            }

            val prompt = """
                You are an expert film & series subtitle translator specializing in natural, idiomatic, colloquial $targetLanguage.
                If translating to Persian (فارسی), write smooth, everyday spoken Iranian Persian (محاوره‌ای و روان، با اصطلاحات واقعی ایرانی و متناسب با لحن و موقعیت صحنه — نه ترجمه کتابی و خشک ماشینی).
                Preserve emotional tone, humor, slang, and brevity suitable for on-screen subtitles.
                Return ONLY a valid JSON array matching each index:
                [{"index": 0, "text": "..."}]

                Subtitles to translate:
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
                    put("temperature", 0.4)
                    put("responseMimeType", "application/json")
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
        wavBytes: ByteArray,
        restPayload: JSONObject,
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

                var transport = detectModelTransport(model, apiKey, taskType)

                try {
                    val outcome = executeWithTransportAndAutoFallback(
                        apiKey = apiKey,
                        model = model,
                        preferredTransport = transport,
                        wavBytes = wavBytes,
                        restPayload = restPayload,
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
        wavBytes: ByteArray,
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
                        wavBytes = wavBytes,
                        systemInstruction = liveSystemInstruction,
                        userPrompt = liveUserPrompt,
                        responseModality = liveResponseModality,
                        temperature = liveTemperature
                    )
                    modelTransportCache[model] = ModelTransport.LIVE_WEBSOCKET
                    TransportOutcome.LiveWs(wsRes)
                } catch (ex: GeminiLiveException) {
                    val msg = ex.message.orEmpty().lowercase()
                    val shouldFallbackToRest = ex.httpCode == 400 && (
                        "generatecontent" in msg ||
                            "bidi" in msg && "not" in msg ||
                            "unsupported" in msg
                        )
                    if (shouldFallbackToRest) {
                        modelTransportCache[model] = ModelTransport.REST_GENERATE
                        TransportOutcome.Rest(executeRestRequest(apiKey, model, restPayload))
                    } else {
                        throw ex
                    }
                }
            }
            ModelTransport.REST_GENERATE -> {
                try {
                    val json = executeRestRequest(apiKey, model, restPayload)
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
                            wavBytes = wavBytes,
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
     * Automatically inspects Gemini model metadata (`supportedGenerationMethods`) to decide
     * whether the model requires REST `generateContent` or WebSocket `bidiGenerateContent`.
     */
    private fun detectModelTransport(model: String, apiKey: String, taskType: AiTaskType): ModelTransport {
        modelTransportCache[model]?.let { return it }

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
                    for (i in 0 until methods.length()) {
                        add(methods.optString(i))
                    }
                }
                val supportsBidi = methodList.any { it.equals("bidiGenerateContent", ignoreCase = true) }
                val supportsRest = methodList.any { it.equals("generateContent", ignoreCase = true) }
                when {
                    supportsBidi && !supportsRest -> ModelTransport.LIVE_WEBSOCKET
                    supportsBidi && taskType == AiTaskType.LIVE_TRANSLATE && model.contains("live", ignoreCase = true) ->
                        ModelTransport.LIVE_WEBSOCKET
                    supportsRest -> ModelTransport.REST_GENERATE
                    supportsBidi -> ModelTransport.LIVE_WEBSOCKET
                    else -> null
                }
            }
        }.getOrNull()

        val resolved = detected ?: if (
            model.contains("live", ignoreCase = true) ||
            model.contains("native-audio", ignoreCase = true)
        ) {
            ModelTransport.LIVE_WEBSOCKET
        } else {
            ModelTransport.REST_GENERATE
        }

        modelTransportCache[model] = resolved
        return resolved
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
            // Skip known WebSocket-only models on pure REST tasks like text batch translation
            if (modelTransportCache[model] == ModelTransport.LIVE_WEBSOCKET && taskType == AiTaskType.SUBTITLE_TRANSLATE) {
                continue
            }
            val totalKeys = keys.size
            val startIdx = lastWorkingKeyIndex.coerceIn(0, totalKeys - 1)

            for (offset in 0 until totalKeys) {
                val keyIdx = (startIdx + offset) % totalKeys
                val entry: ApiKeyEntry = keys[keyIdx]
                try {
                    val responseJson = executeRestRequest(entry.key.trim(), model, payload)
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
        return runCatching {
            val array = JSONArray(cleaned)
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
        }.getOrElse {
            if (cleaned.isNotBlank() && !cleaned.startsWith("[")) {
                listOf(
                    SubtitleCue(
                        id = "${prefix}_${chunkStartMs}_0",
                        startMs = chunkStartMs,
                        endMs = chunkStartMs + chunkDurationMs,
                        text = cleaned
                    )
                )
            } else {
                emptyList()
            }
        }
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
