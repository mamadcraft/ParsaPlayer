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

class GeminiFailoverClient(
    private val onKeyStatusChanged: (keyId: String, status: KeyHealthStatus, error: String?) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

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
                val raw = executeRequest(apiKey.trim(), model.trim(), payload)
                extractTextFromResponse(raw).ifBlank { "متصل شد" }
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
            Listen carefully to this ${chunkDurationMs / 1000}-second audio clip from a video.
            Transcribe all spoken dialogue into accurate timed subtitle cues.
            Return ONLY valid JSON (no markdown fences) as an array of objects:
            [{"startOffsetMs": 500, "endOffsetMs": 3200, "text": "Spoken sentence here"}]
            Rules:
            - startOffsetMs and endOffsetMs must be integers in milliseconds relative to the start of this clip (0 to $chunkDurationMs).
            - Keep the original spoken language.
            - If there is no speech, return [].
        """.trimIndent()

        val payload = JSONObject().apply {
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

        executeWithFailover(AiTaskType.TRANSCRIBE, settings, payload).map { (jsonResponse, meta) ->
            val rawText = extractTextFromResponse(jsonResponse)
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

        // First attempt: Audio+Text output for live dubbing models (e.g. gemini-4-live-translate)
        // Fallback inside model/payload: if a model rejects AUDIO modality, automatically retry JSON script mode
        val audioDubPrompt = """
            You are a real-time cinematic dubbing voice actor.
            Listen to this ${chunkDurationMs / 1000}-second audio clip and dub/translate the spoken dialogue naturally and colloquially into $targetLanguage.
            Keep pacing matched to the original clip duration so the user hears fluent natural dubbing.
        """.trimIndent()

        val audioPayload = JSONObject().apply {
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

        val audioAttempt = executeWithFailover(AiTaskType.LIVE_TRANSLATE, settings, audioPayload)
        if (audioAttempt.isSuccess) {
            val (resp, meta) = audioAttempt.getOrThrow()
            val inlineAudio = extractAudioFromResponse(resp)
            val textNote = extractTextFromResponse(resp)
            if (inlineAudio != null) {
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
                    LiveDubChunkResult(dubbedAudioWav = inlineAudio, cues = cues, meta = meta)
                )
            }
        }

        // Timed colloquial dubbing script mode (works across all Gemini Flash / Live Translate models + TTS dubbing)
        val scriptPrompt = """
            Listen to this ${chunkDurationMs / 1000}-second video audio clip.
            Translate all spoken dialogue directly into fluent, natural, colloquial $targetLanguage (matching emotion, slang, and Iranian conversational tone if Persian).
            Return ONLY a valid JSON array of timed dubbing cues:
            [{"startOffsetMs": 400, "endOffsetMs": 3100, "text": "ترجمه روان و محاوره‌ای"}]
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

        executeWithFailover(AiTaskType.LIVE_TRANSLATE, settings, scriptPayload).map { (resp, meta) ->
            val inlineAudio = extractAudioFromResponse(resp)
            val text = extractTextFromResponse(resp)
            val cues = parseTimedCues(text, chunkStartMs, chunkDurationMs, "ai_dub")
            LiveDubChunkResult(dubbedAudioWav = inlineAudio, cues = cues, meta = meta)
        }
    }

    suspend fun translateSubtitlesColloquial(
        cues: List<SubtitleCue>,
        targetLanguage: String,
        settings: AppSettings
    ): Result<TranslateSubtitlesResult> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("زیرنویسی برای ترجمه وجود ندارد."))
        }

        val translatedCues = mutableListOf<SubtitleCue>()
        var lastMeta = AiExecutionMeta(
            modelUsed = settings.modelPriorities.subtitleTranslateModels.firstOrNull().orEmpty(),
            keyLabelUsed = ""
        )

        val batches = cues.chunked(35)
        for (batch in batches) {
            val inputJson = JSONArray().apply {
                batch.forEachIndexed { idx, cue ->
                    put(JSONObject().apply {
                        put("index", idx)
                        put("text", cue.text)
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

            val res = executeWithFailover(AiTaskType.SUBTITLE_TRANSLATE, settings, payload)
            if (res.isFailure) {
                return@withContext Result.failure(res.exceptionOrNull() ?: IllegalStateException("خطا در ترجمه زیرنویس"))
            }

            val (jsonResponse, meta) = res.getOrThrow()
            lastMeta = meta
            val text = extractTextFromResponse(jsonResponse)
            val map = parseTranslatedBatch(text)

            batch.forEachIndexed { idx, original ->
                translatedCues.add(
                    original.copy(
                        id = "tr_${original.id}",
                        text = map[idx]?.takeIf { it.isNotBlank() } ?: original.text
                    )
                )
            }
        }

        Result.success(TranslateSubtitlesResult(cues = translatedCues, meta = lastMeta))
    }

    private fun executeWithFailover(
        taskType: AiTaskType,
        settings: AppSettings,
        payload: JSONObject
    ): Result<Pair<JSONObject, AiExecutionMeta>> {
        val keys = settings.apiKeys.filter { it.enabled && it.key.isNotBlank() }
        if (keys.isEmpty()) {
            return Result.failure(
                IllegalStateException("هیچ کلید API فعالی در تنظیمات ثبت نشده است. از بخش تنظیمات حداقل یک کلید جمینای وارد کنید.")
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
                try {
                    val responseJson = executeRequest(entry.key.trim(), model, payload)
                    lastWorkingKeyIndex = keyIdx
                    onKeyStatusChanged(entry.id, KeyHealthStatus.ACTIVE, null)
                    return Result.success(
                        responseJson to AiExecutionMeta(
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
                    // If error is 400 invalid argument (e.g. model doesn't support AUDIO modality),
                    // don't waste other keys on the exact same incompatible model payload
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

    private fun executeRequest(apiKey: String, model: String, payload: JSONObject): JSONObject {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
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
