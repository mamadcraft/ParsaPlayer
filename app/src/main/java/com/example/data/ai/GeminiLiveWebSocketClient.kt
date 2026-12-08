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
    suspend fun generateFromAudioChunk(
        apiKey: String,
        model: String,
        wavBytes: ByteArray,
        systemInstruction: String,
        userPrompt: String,
        responseModality: String, // "AUDIO" or "TEXT"
        temperature: Double = 0.35,
        timeoutMs: Long = 50_000L
    ): LiveWsResponse = withTimeout(timeoutMs) {
        val cleanModel = if (model.startsWith("models/")) model else "models/$model"
        val wsUrl =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"

        val pcmData = stripWavHeaderIfPresent(wavBytes)
        val completion = CompletableDeferred<LiveWsResponse>()
        val audioOut = ByteArrayOutputStream()
        val textOut = StringBuilder()
        val transcriptionOut = StringBuilder()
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
                })
                if (responseModality == "AUDIO") {
                    put("outputAudioTranscription", JSONObject())
                }
                if (systemInstruction.isNotBlank()) {
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", systemInstruction))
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

                // Check server error payload
                obj.optJSONObject("error")?.let { err ->
                    val code = err.optInt("code", 400)
                    val msg = err.optString("message", "Live WebSocket error")
                    completion.completeExceptionally(GeminiLiveException(code, msg))
                    webSocket.close(1000, "Error")
                    return
                }

                // Wait for setupComplete before streaming PCM + turnComplete
                if (obj.has("setupComplete") && !sentAudioTurn) {
                    sentAudioTurn = true
                    sendPcmAndPromptTurn(webSocket, pcmData, userPrompt)
                }

                val serverContent = obj.optJSONObject("serverContent") ?: return

                // Capture output audio transcription if model emits it
                serverContent.optJSONObject("outputTranscription")
                    ?.optString("text")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { transcriptionOut.append(it) }

                val modelTurn = serverContent.optJSONObject("modelTurn")
                val parts = modelTurn?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        val partText = part.optString("text")
                        if (partText.isNotBlank()) {
                            if (textOut.isNotEmpty()) textOut.append("\n")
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

                val isTurnComplete = serverContent.optBoolean("turnComplete", false) ||
                    serverContent.optBoolean("generationComplete", false)
                if (isTurnComplete && !completion.isCompleted) {
                    val pcmBytes = audioOut.toByteArray()
                    val wavResult = if (pcmBytes.isNotEmpty()) {
                        AudioChunkExtractor.wrapPcmAsWav(pcmBytes, detectedPcmSampleRate, 1, 16)
                    } else {
                        null
                    }
                    val combinedText = textOut.toString().trim()
                        .ifBlank { transcriptionOut.toString().trim() }
                    completion.complete(LiveWsResponse(audioWavBytes = wavResult, text = combinedText))
                    webSocket.close(1000, "Turn complete")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!completion.isCompleted) {
                    val pcmBytes = audioOut.toByteArray()
                    val combinedText = textOut.toString().trim()
                        .ifBlank { transcriptionOut.toString().trim() }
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

        try {
            completion.await()
        } catch (ex: Throwable) {
            ws.cancel()
            throw ex
        }
    }

    private fun sendPcmAndPromptTurn(webSocket: WebSocket, pcmData: ByteArray, userPrompt: String) {
        // Stream 16kHz mono PCM in ~1 second (32KB) realtime chunks
        val sliceSize = 32_000
        var offset = 0
        while (offset < pcmData.size) {
            val end = minOf(offset + sliceSize, pcmData.size)
            val slice = pcmData.copyOfRange(offset, end)
            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
            val chunkMsg = JSONObject().apply {
                put("realtimeInput", JSONObject().apply {
                    put("mediaChunks", JSONArray().apply {
                        put(JSONObject().apply {
                            put("mimeType", "audio/pcm;rate=16000")
                            put("data", b64)
                        })
                    })
                })
            }
            webSocket.send(chunkMsg.toString())
            offset = end
        }

        // Notify stream end and trigger immediate turn response with explicit instruction
        val turnEndMsg = JSONObject().apply {
            put("clientContent", JSONObject().apply {
                put("turns", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", userPrompt))
                        })
                    })
                })
                put("turnComplete", true)
            })
        }
        webSocket.send(turnEndMsg.toString())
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
