package com.example.data.ai

import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class LiveWsResponse(
    val audioWavBytes: ByteArray?,
    val text: String,
    val cameFromInputTranscriptionOnly: Boolean = false
)

class GeminiLiveException(
    val httpCode: Int,
    message: String
) : Exception(message)

/**
 * Gemini Multimodal Live API WebSocket client implementing `BidiGenerateContent`
 * with dedicated support for `gemini-3.5-transcribe-live` (`STREAM_AUDIO_END_V1BETA` +
 * `inputTranscription`/`interimInputTranscription`) as well as general Gemini Live models.
 */
class GeminiLiveWebSocketClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    private enum class LiveFramingMode {
        STREAM_AUDIO_END_V1BETA,
        MANUAL_ACTIVITY_V1BETA,
        LEGACY_MEDIA_CHUNKS
    }

    suspend fun generateFromAudioChunk(
        apiKey: String,
        model: String,
        wavBytes: ByteArray,
        systemInstruction: String,
        userPrompt: String,
        responseModality: String = "TEXT",
        temperature: Double = 0.2,
        timeoutMs: Long = 35_000L
    ): LiveWsResponse = withTimeout(timeoutMs) {
        val pcmData = stripWavHeaderIfPresent(wavBytes)
        if (isDigitalSilence(pcmData)) {
            return@withTimeout LiveWsResponse(audioWavBytes = null, text = "")
        }

        val isDedicatedTranscribe = isDedicatedTranscribeModel(model)
        val combinedInstruction = if (isDedicatedTranscribe) {
            ""
        } else {
            buildString {
                if (systemInstruction.isNotBlank()) {
                    append(systemInstruction.trim())
                }
                if (userPrompt.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    append(userPrompt.trim())
                }
            }
        }

        var activeModality = if (isDedicatedTranscribe) "TEXT" else responseModality
        var framingMode = LiveFramingMode.STREAM_AUDIO_END_V1BETA

        var lastError: GeminiLiveException? = null
        for (attempt in 0 until 4) {
            val instructionForTurn = when {
                isDedicatedTranscribe -> ""
                activeModality == "AUDIO" -> systemInstruction.trim()
                else -> combinedInstruction
            }
            try {
                return@withTimeout executeSingleLiveTurn(
                    apiKey = apiKey,
                    model = model,
                    pcmData = pcmData,
                    instruction = instructionForTurn,
                    responseModality = activeModality,
                    temperature = temperature,
                    isDedicatedTranscribe = isDedicatedTranscribe,
                    framingMode = framingMode
                )
            } catch (ex: GeminiLiveException) {
                lastError = ex
                val msg = ex.message.orEmpty().lowercase()

                if (ex.httpCode == 401 || ex.httpCode == 403 || ex.httpCode == 404 || ex.httpCode == 429) {
                    throw ex
                }

                if (!isDedicatedTranscribe && activeModality == "TEXT" &&
                    ("audio" in msg || "modality" in msg || "voice" in msg || "cannot extract" in msg)
                ) {
                    activeModality = "AUDIO"
                    continue
                }

                if (framingMode == LiveFramingMode.STREAM_AUDIO_END_V1BETA &&
                    (ex.httpCode == 400 || ex.httpCode == 504 ||
                        "unknown" in msg || "invalid" in msg || "realtimeinput" in msg || "audiostreamend" in msg)
                ) {
                    framingMode = LiveFramingMode.MANUAL_ACTIVITY_V1BETA
                    continue
                }

                if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA &&
                    (ex.httpCode == 400 || ex.httpCode == 504 ||
                        "unknown" in msg || "invalid" in msg || "realtimeinput" in msg || "activity" in msg)
                ) {
                    framingMode = LiveFramingMode.LEGACY_MEDIA_CHUNKS
                    continue
                }

                throw ex
            }
        }
        throw (lastError ?: GeminiLiveException(500, "Live WebSocket turn failed"))
    }

    private suspend fun executeSingleLiveTurn(
        apiKey: String,
        model: String,
        pcmData: ByteArray,
        instruction: String,
        responseModality: String,
        temperature: Double,
        isDedicatedTranscribe: Boolean,
        framingMode: LiveFramingMode
    ): LiveWsResponse = coroutineScope {
        val cleanModel = if (model.startsWith("models/")) model else "models/$model"
        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"

        val completion = CompletableDeferred<LiveWsResponse>()
        val audioOut = ByteArrayOutputStream()
        val textOut = StringBuilder()
        val outputTranscriptionOut = StringBuilder()
        val inputTranscriptionOut = StringBuilder()
        var currentInterimInput = ""
        var detectedPcmSampleRate = 24000

        val startAtMs = System.currentTimeMillis()
        val sentAudioTurn = AtomicBoolean(false)
        val finishedSendingAudio = AtomicBoolean(false)
        val turnSentAtMs = AtomicLong(0L)
        val lastContentAtMs = AtomicLong(0L)
        val sawGenerationComplete = AtomicBoolean(false)
        val generationCompleteAtMs = AtomicLong(0L)
        val sawTurnCompleteAfterSend = AtomicBoolean(false)
        var senderJob: Job? = null

        val setupJson = JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", cleanModel)
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().apply {
                        put(responseModality)
                    })
                    if (!isDedicatedTranscribe) {
                        put("temperature", temperature)
                        if (responseModality == "AUDIO") {
                            put("speechConfig", JSONObject().apply {
                                put("voiceConfig", JSONObject().apply {
                                    put("prebuiltVoiceConfig", JSONObject().apply {
                                        put("voiceName", "Aoede")
                                    })
                                })
                            })
                        }
                    }
                })
                if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
                    put("realtimeInputConfig", JSONObject().apply {
                        put("automaticActivityDetection", JSONObject().apply {
                            put("disabled", true)
                        })
                    })
                }
                if (isDedicatedTranscribe) {
                    put("inputAudioTranscription", JSONObject().apply {
                        put("mode", "VERBATIM")
                    })
                } else if (responseModality == "AUDIO") {
                    put("outputAudioTranscription", JSONObject())
                    put("inputAudioTranscription", JSONObject())
                } else {
                    put("inputAudioTranscription", JSONObject())
                }
                if (!isDedicatedTranscribe && instruction.isNotBlank()) {
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", instruction))
                        })
                    })
                }
            })
        }

        fun buildResponse(): LiveWsResponse {
            val pcmBytes = audioOut.toByteArray()
            val wavResult = if (pcmBytes.isNotEmpty()) {
                AudioChunkExtractor.wrapPcmAsWav(pcmBytes, detectedPcmSampleRate, 1, 16)
            } else {
                null
            }
            val fullInputTranscript = mergeTranscriptAndInterim(
                inputTranscriptionOut.toString(),
                currentInterimInput
            )
            return resolveBestResponse(
                modelText = textOut.toString(),
                outputTranscript = outputTranscriptionOut.toString(),
                inputTranscript = fullInputTranscript,
                audioWavBytes = wavResult
            )
        }

        fun hasCollectedText(): Boolean {
            return synchronized(completion) {
                textOut.isNotBlank() ||
                    outputTranscriptionOut.isNotBlank() ||
                    inputTranscriptionOut.isNotBlank() ||
                    currentInterimInput.isNotBlank()
            }
        }

        val request = Request.Builder().url(wsUrl).build()

        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupJson.toString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerFrame(webSocket, bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerFrame(webSocket, text)
            }

            private fun handleServerFrame(webSocket: WebSocket, rawJson: String) {
                if (completion.isCompleted) return
                val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return

                obj.optJSONObject("error")?.let { err ->
                    val code = err.optInt("code", 400)
                    val msg = err.optString("message", "Live WebSocket error")
                    completion.completeExceptionally(GeminiLiveException(code, msg))
                    webSocket.close(1000, "Error")
                    return
                }

                if (obj.has("setupComplete") && sentAudioTurn.compareAndSet(false, true)) {
                    val now = System.currentTimeMillis()
                    lastContentAtMs.set(now)
                    senderJob = launch(Dispatchers.IO) {
                        streamPcmTurnAsync(
                            webSocket = webSocket,
                            pcmData = pcmData,
                            framingMode = framingMode
                        )
                        val sentNow = System.currentTimeMillis()
                        finishedSendingAudio.set(true)
                        turnSentAtMs.set(sentNow)
                        lastContentAtMs.set(sentNow)
                    }
                    return
                }

                val serverContent = obj.optJSONObject("serverContent") ?: return
                lastContentAtMs.set(System.currentTimeMillis())

                synchronized(completion) {
                    serverContent.optJSONObject("outputTranscription")
                        ?.optString("text")
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { appendTranscriptSegment(outputTranscriptionOut, it) }

                    serverContent.optJSONObject("interimInputTranscription")
                        ?.optString("text")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { currentInterimInput = it }

                    serverContent.optJSONObject("inputTranscription")
                        ?.optString("text")
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { incoming ->
                            currentInterimInput = ""
                            appendTranscriptSegment(inputTranscriptionOut, incoming)
                        }

                    val modelTurn = serverContent.optJSONObject("modelTurn")
                    val parts = modelTurn?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val part = parts.optJSONObject(i) ?: continue
                            if (part.optBoolean("thought", false)) continue

                            val partText = part.optString("text")
                            if (partText.isNotEmpty()) {
                                textOut.append(partText)
                            }

                            val inlineData = part.optJSONObject("inlineData")
                                ?: part.optJSONObject("inline_data")
                            if (inlineData != null) {
                                val mime = inlineData.optString(
                                    "mimeType",
                                    inlineData.optString("mime_type", "")
                                )
                                val b64 = inlineData.optString("data")
                                if (mime.startsWith("audio/") && b64.isNotBlank()) {
                                    parseSampleRateFromMime(mime)?.let { detectedPcmSampleRate = it }
                                    val decoded = Base64.decode(b64, Base64.DEFAULT)
                                    audioOut.write(decoded)
                                }
                            }
                        }
                    }
                }

                if (finishedSendingAudio.get()) {
                    if (serverContent.optBoolean("generationComplete", false) &&
                        sawGenerationComplete.compareAndSet(false, true)
                    ) {
                        generationCompleteAtMs.set(System.currentTimeMillis())
                    }

                    if (serverContent.optBoolean("turnComplete", false)) {
                        sawTurnCompleteAfterSend.set(true)
                        val result = synchronized(completion) { buildResponse() }
                        if (!isDedicatedTranscribe || result.text.isNotBlank()) {
                            if (!completion.isCompleted) {
                                completion.complete(result)
                                webSocket.close(1000, "Turn complete")
                            }
                        }
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!completion.isCompleted) {
                    val result = synchronized(completion) { buildResponse() }
                    if (result.audioWavBytes != null || result.text.isNotBlank()) {
                        completion.complete(result)
                    } else {
                        val inferredHttp = inferHttpCodeFromClose(code, reason)
                        completion.completeExceptionally(
                            GeminiLiveException(
                                inferredHttp,
                                reason.ifBlank { "Live session closed ($code)" }
                            )
                        )
                    }
                }
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!completion.isCompleted) {
                    val httpCode = response?.code ?: inferHttpCodeFromMessage(t.message.orEmpty())
                    val bodyMsg = runCatching { response?.body?.string() }.getOrNull().orEmpty()
                    val errMsg = listOfNotNull(
                        t.localizedMessage?.takeIf { it.isNotBlank() },
                        bodyMsg.takeIf { it.isNotBlank() }
                    ).joinToString(" | ").ifBlank { "WebSocket failure" }
                    completion.completeExceptionally(GeminiLiveException(httpCode, errMsg))
                }
            }
        })

        // Watchdog waits until setup AND async PCM streaming complete before timing response/settle.
        val watchdog = launch {
            while (!completion.isCompleted) {
                delay(150L)
                val now = System.currentTimeMillis()
                if (!sentAudioTurn.get()) {
                    if (now - startAtMs >= 10_000L) {
                        completion.completeExceptionally(
                            GeminiLiveException(504, "Live WebSocket setup timeout")
                        )
                        ws.cancel()
                        break
                    }
                } else if (finishedSendingAudio.get()) {
                    val hasText = hasCollectedText()
                    when {
                        sawTurnCompleteAfterSend.get() && hasText && (now - lastContentAtMs.get()) >= 350L -> {
                            val result = synchronized(completion) { buildResponse() }
                            completion.complete(result)
                            ws.close(1000, "Turn complete")
                            break
                        }
                        sawGenerationComplete.get() && (now - generationCompleteAtMs.get()) >= 600L -> {
                            val result = synchronized(completion) { buildResponse() }
                            completion.complete(result)
                            ws.close(1000, "Generation complete")
                            break
                        }
                        isDedicatedTranscribe && hasText && (now - lastContentAtMs.get()) >= 1_800L -> {
                            val result = synchronized(completion) { buildResponse() }
                            completion.complete(result)
                            ws.close(1000, "Transcribe settled")
                            break
                        }
                        isDedicatedTranscribe && !hasText && (now - turnSentAtMs.get()) >= 8_000L -> {
                            completion.complete(LiveWsResponse(audioWavBytes = null, text = ""))
                            ws.close(1000, "No speech detected")
                            break
                        }
                        !isDedicatedTranscribe && hasText && (now - lastContentAtMs.get()) >= 2_500L -> {
                            val result = synchronized(completion) { buildResponse() }
                            completion.complete(result)
                            ws.close(1000, "Response settled")
                            break
                        }
                        (now - turnSentAtMs.get()) >= 18_000L -> {
                            val partial = synchronized(completion) { buildResponse() }
                            if (partial.text.isNotBlank()) {
                                completion.complete(partial)
                                ws.close(1000, "Partial complete")
                            } else {
                                completion.completeExceptionally(
                                    GeminiLiveException(504, "Live WebSocket response timeout")
                                )
                                ws.cancel()
                            }
                            break
                        }
                    }
                }
            }
        }

        try {
            completion.await()
        } catch (ex: Throwable) {
            ws.cancel()
            throw ex
        } finally {
            senderJob?.cancel()
            watchdog.cancel()
        }
    }

    private suspend fun streamPcmTurnAsync(
        webSocket: WebSocket,
        pcmData: ByteArray,
        framingMode: LiveFramingMode
    ) = coroutineScope {
        if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
            val startMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("activityStart", JSONObject())
                })
            }
            webSocket.send(startMsg.toString())
        }

        // Stream 16kHz mono 16-bit PCM in 3200-byte (100ms) slices with 500ms trailing silence
        // and gentle 12ms pacing so the WebSocket reader & server VAD buffer stay clean.
        val paddedPcm = pcmData + ByteArray(16_000)
        val sliceSize = 3_200
        var offset = 0
        while (isActive && offset < paddedPcm.size) {
            val end = minOf(offset + sliceSize, paddedPcm.size)
            val slice = paddedPcm.copyOfRange(offset, end)
            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
            val chunkMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    if (framingMode == LiveFramingMode.LEGACY_MEDIA_CHUNKS) {
                        put("mediaChunks", JSONArray().apply {
                            put(JSONObject().apply {
                                put("mimeType", "audio/pcm;rate=16000")
                                put("data", b64)
                            })
                        })
                    } else {
                        put("audio", JSONObject().apply {
                            put("mimeType", "audio/pcm;rate=16000")
                            put("data", b64)
                        })
                    }
                })
            }
            if (!webSocket.send(chunkMsg.toString())) break
            offset = end
            if (offset < paddedPcm.size) {
                delay(12L)
            }
        }

        val endMsg = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
                    put("activityEnd", JSONObject())
                } else {
                    put("audioStreamEnd", true)
                }
            })
        }
        webSocket.send(endMsg.toString())
    }

    private fun isDedicatedTranscribeModel(model: String): Boolean {
        return "transcribe" in model.lowercase()
    }

    private fun isDigitalSilence(pcm16k: ByteArray): Boolean {
        if (pcm16k.size < 2) return true
        var maxSample = 0
        var i = 0
        while (i + 1 < pcm16k.size) {
            val lo = pcm16k[i].toInt() and 0xFF
            val hi = pcm16k[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val magnitude = abs(sample)
            if (magnitude > maxSample) maxSample = magnitude
            if (maxSample >= 32) return false
            i += 16
        }
        return true
    }

    private fun stripWavHeaderIfPresent(bytes: ByteArray): ByteArray {
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            return bytes.copyOfRange(44, bytes.size)
        }
        return bytes
    }

    private fun parseSampleRateFromMime(mime: String): Int? {
        val match = Regex("rate=(\\d+)").find(mime) ?: return null
        return match.groupValues.getOrNull(1)?.toIntOrNull()
    }

    private fun inferHttpCodeFromClose(code: Int, reason: String): Int {
        val lower = reason.lowercase()
        return when {
            "429" in lower || "quota" in lower || "resource_exhausted" in lower -> 429
            "401" in lower || "403" in lower || "api key" in lower || "permission" in lower -> 403
            "not found" in lower || "404" in lower -> 404
            code == 1007 || code == 1008 || "invalid" in lower || "unsupported" in lower -> 400
            else -> 500
        }
    }

    private fun inferHttpCodeFromMessage(msg: String): Int {
        val lower = msg.lowercase()
        return when {
            "429" in lower -> 429
            "401" in lower -> 401
            "403" in lower -> 403
            "404" in lower -> 404
            "400" in lower -> 400
            else -> 500
        }
    }

    internal companion object {
        fun appendTranscriptSegment(buffer: StringBuilder, incoming: String) {
            if (incoming.isEmpty()) return
            val existing = buffer.toString()
            val existingTrim = existing.trim()
            val incomingTrim = incoming.trim()
            if (incomingTrim.isEmpty()) {
                buffer.append(incoming)
                return
            }

            // Cumulative transcript replacement (common in SMART / interim-style frames)
            if (existingTrim.length >= 3 && incomingTrim.startsWith(existingTrim)) {
                buffer.clear()
                buffer.append(incoming)
                return
            }

            // Exact duplicate re-emission on finished=true
            if (existingTrim.isNotEmpty() && incomingTrim.length >= 3 && existingTrim.endsWith(incomingTrim)) {
                return
            }

            if (existing.isNotEmpty() &&
                !existing.last().isWhitespace() &&
                !incoming.first().isWhitespace() &&
                existing.last() in charArrayOf('.', '!', '?', '؟', ',', '،', ';', ':')
            ) {
                buffer.append(' ')
            }
            buffer.append(incoming)
        }

        fun mergeTranscriptAndInterim(finalized: String, interim: String): String {
            val finTrim = finalized.trim()
            val intTrim = interim.trim()
            if (intTrim.isEmpty()) return finTrim
            if (finTrim.isEmpty()) return intTrim
            if (intTrim.startsWith(finTrim)) return intTrim
            if (finTrim.endsWith(intTrim)) return finTrim
            return "$finTrim $intTrim"
        }

        fun resolveBestResponse(
            modelText: String,
            outputTranscript: String,
            inputTranscript: String,
            audioWavBytes: ByteArray?
        ): LiveWsResponse {
            val direct = modelText.trim()
            if (direct.isNotBlank()) {
                return LiveWsResponse(
                    audioWavBytes = audioWavBytes,
                    text = direct,
                    cameFromInputTranscriptionOnly = false
                )
            }
            val outTr = outputTranscript.trim()
            if (outTr.isNotBlank()) {
                return LiveWsResponse(
                    audioWavBytes = audioWavBytes,
                    text = outTr,
                    cameFromInputTranscriptionOnly = false
                )
            }
            return LiveWsResponse(
                audioWavBytes = audioWavBytes,
                text = inputTranscript.trim(),
                cameFromInputTranscriptionOnly = true
            )
        }
    }
}
