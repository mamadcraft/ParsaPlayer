package com.example.data.ai

import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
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

data class LiveWsResponse(
    val audioWavBytes: ByteArray?,
    val text: String
)

class GeminiLiveException(
    val httpCode: Int,
    message: String
) : Exception(message)

/**
 * Gemini Multimodal Live API WebSocket client implementing the `BidiGenerateContent`
 * protocol compatible with `googleapis/java-genai` live session schemas.
 */
class GeminiLiveWebSocketClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private enum class LiveFramingMode {
        MANUAL_ACTIVITY_V1BETA,
        LEGACY_MEDIA_CHUNKS
    }

    suspend fun generateFromAudioChunk(
        apiKey: String,
        model: String,
        wavBytes: ByteArray,
        systemInstruction: String,
        userPrompt: String,
        responseModality: String, // "AUDIO" or "TEXT"
        temperature: Double = 0.35,
        timeoutMs: Long = 35_000L
    ): LiveWsResponse = withTimeout(timeoutMs) {
        val pcmData = stripWavHeaderIfPresent(wavBytes)
        val combinedInstruction = buildString {
            if (systemInstruction.isNotBlank()) {
                append(systemInstruction.trim())
            }
            if (userPrompt.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(userPrompt.trim())
            }
        }

        // Native-audio Live models require AUDIO responseModality; if TEXT fails due to modality,
        // automatically retry using AUDIO + outputAudioTranscription so captions still work.
        var activeModality = responseModality
        var framingMode = LiveFramingMode.MANUAL_ACTIVITY_V1BETA

        var lastError: GeminiLiveException? = null
        for (attempt in 0 until 3) {
            try {
                return@withTimeout executeSingleLiveTurn(
                    apiKey = apiKey,
                    model = model,
                    pcmData = pcmData,
                    instruction = combinedInstruction,
                    responseModality = activeModality,
                    temperature = temperature,
                    framingMode = framingMode
                )
            } catch (ex: GeminiLiveException) {
                lastError = ex
                val msg = ex.message.orEmpty().lowercase()

                // Auth / quota / missing model -> fail immediately without retrying framing
                if (ex.httpCode == 401 || ex.httpCode == 403 || ex.httpCode == 404 || ex.httpCode == 429) {
                    throw ex
                }

                // If model requires AUDIO output (native-audio Live models) when TEXT was requested
                if (activeModality == "TEXT" &&
                    ("audio" in msg || "modality" in msg || "voice" in msg || "cannot extract" in msg)
                ) {
                    activeModality = "AUDIO"
                    continue
                }

                // Fallback from manual activity framing / speechConfig to legacy mediaChunks + audioStreamEnd
                if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA &&
                    (ex.httpCode == 400 || "unknown" in msg || "invalid" in msg || "realtimeinput" in msg || "speechconfig" in msg || "activity" in msg)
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
        framingMode: LiveFramingMode
    ): LiveWsResponse {
        val cleanModel = if (model.startsWith("models/")) model else "models/$model"
        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"

        val completion = CompletableDeferred<LiveWsResponse>()
        val audioOut = ByteArrayOutputStream()
        val textOut = StringBuilder()
        val outputTranscriptionOut = StringBuilder()
        val inputTranscriptionOut = StringBuilder()
        var detectedPcmSampleRate = 24000
        var sentAudioTurn = false

        val setupJson = JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", cleanModel)
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().apply {
                        put(responseModality)
                    })
                    put("temperature", temperature)
                    if (responseModality == "AUDIO" && framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", "Aoede")
                                })
                            })
                        })
                    }
                })
                if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
                    // Disable server auto-VAD so multi-sentence audio clips are not chopped after first pause
                    put("realtimeInputConfig", JSONObject().apply {
                        put("automaticActivityDetection", JSONObject().apply {
                            put("disabled", true)
                        })
                    })
                }
                if (responseModality == "AUDIO") {
                    put("outputAudioTranscription", JSONObject())
                } else if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
                    put("inputAudioTranscription", JSONObject())
                }
                if (instruction.isNotBlank()) {
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", instruction))
                        })
                    })
                }
            })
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

                if (obj.has("setupComplete") && !sentAudioTurn) {
                    sentAudioTurn = true
                    sendPcmTurn(webSocket, pcmData, framingMode)
                    return
                }

                val serverContent = obj.optJSONObject("serverContent") ?: return

                serverContent.optJSONObject("outputTranscription")
                    ?.optString("text")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { outputTranscriptionOut.append(it) }

                serverContent.optJSONObject("inputTranscription")
                    ?.optString("text")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { inputTranscriptionOut.append(it) }

                val modelTurn = serverContent.optJSONObject("modelTurn")
                val parts = modelTurn?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        // Never concatenate internal model thoughts into JSON / subtitle text
                        if (part.optBoolean("thought", false)) continue

                        val partText = part.optString("text")
                        if (partText.isNotEmpty()) {
                            // Append raw fragment directly without injecting \n (preserves streamed JSON)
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

                val isTurnComplete = serverContent.optBoolean("turnComplete", false)
                if (isTurnComplete && !completion.isCompleted) {
                    val pcmBytes = audioOut.toByteArray()
                    val wavResult = if (pcmBytes.isNotEmpty()) {
                        AudioChunkExtractor.wrapPcmAsWav(pcmBytes, detectedPcmSampleRate, 1, 16)
                    } else {
                        null
                    }
                    val combinedText = resolveBestText(
                        textOut.toString(),
                        outputTranscriptionOut.toString(),
                        inputTranscriptionOut.toString()
                    )
                    completion.complete(LiveWsResponse(audioWavBytes = wavResult, text = combinedText))
                    webSocket.close(1000, "Turn complete")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!completion.isCompleted) {
                    val pcmBytes = audioOut.toByteArray()
                    val combinedText = resolveBestText(
                        textOut.toString(),
                        outputTranscriptionOut.toString(),
                        inputTranscriptionOut.toString()
                    )
                    if (pcmBytes.isNotEmpty() || combinedText.isNotBlank()) {
                        val wavResult = if (pcmBytes.isNotEmpty()) {
                            AudioChunkExtractor.wrapPcmAsWav(pcmBytes, detectedPcmSampleRate, 1, 16)
                        } else {
                            null
                        }
                        completion.complete(LiveWsResponse(wavResult, combinedText))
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

        return try {
            completion.await()
        } catch (ex: Throwable) {
            ws.cancel()
            throw ex
        }
    }

    private fun sendPcmTurn(
        webSocket: WebSocket,
        pcmData: ByteArray,
        framingMode: LiveFramingMode
    ) {
        if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
            val startMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("activityStart", JSONObject())
                })
            }
            webSocket.send(startMsg.toString())
        }

        // Stream 16kHz mono PCM in 32KB (~1 second) realtime frames
        val sliceSize = 32_000
        var offset = 0
        while (offset < pcmData.size) {
            val end = minOf(offset + sliceSize, pcmData.size)
            val slice = pcmData.copyOfRange(offset, end)
            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
            val chunkMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    if (framingMode == LiveFramingMode.MANUAL_ACTIVITY_V1BETA) {
                        put("audio", JSONObject().apply {
                            put("mimeType", "audio/pcm;rate=16000")
                            put("data", b64)
                        })
                    } else {
                        put("mediaChunks", JSONArray().apply {
                            put(JSONObject().apply {
                                put("mimeType", "audio/pcm;rate=16000")
                                put("data", b64)
                            })
                        })
                    }
                })
            }
            webSocket.send(chunkMsg.toString())
            offset = end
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

    private fun resolveBestText(
        modelText: String,
        outputTranscript: String,
        inputTranscript: String
    ): String {
        val direct = modelText.trim()
        if (direct.isNotBlank()) return direct
        val outTr = outputTranscript.trim()
        if (outTr.isNotBlank()) return outTr
        return inputTranscript.trim()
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
}
