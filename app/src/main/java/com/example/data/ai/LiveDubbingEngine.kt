package com.example.data.ai

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.data.model.SubtitleCue
import java.io.File
import java.util.Locale

class LiveDubbingEngine(
    private val context: Context,
    private val onDuckOriginalAudio: (Boolean) -> Unit
) {
    private var mediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastSpokenCueId: String? = null
    private var lastPlayedAudioChunkStart: Long = -1L

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val faLocale = Locale("fa", "IR")
                val result = tts?.setLanguage(faLocale)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.getDefault()
                }
                tts?.setSpeechRate(1.08f)
                ttsReady = true
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                onDuckOriginalAudio(true)
            }

            override fun onDone(utteranceId: String?) {
                onDuckOriginalAudio(false)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onDuckOriginalAudio(false)
            }
        })
    }

    fun setTargetLanguage(languageLabel: String) {
        if (!ttsReady) return
        val locale = when {
            languageLabel.contains("فارسی") || languageLabel.contains("Persian", ignoreCase = true) -> Locale("fa", "IR")
            languageLabel.contains("English", ignoreCase = true) || languageLabel.contains("انگلیسی") -> Locale.US
            languageLabel.contains("Arabic", ignoreCase = true) || languageLabel.contains("عربی") -> Locale("ar", "SA")
            languageLabel.contains("Turkish", ignoreCase = true) || languageLabel.contains("ترکی") -> Locale("tr", "TR")
            languageLabel.contains("French", ignoreCase = true) || languageLabel.contains("فرانسوی") -> Locale.FRENCH
            languageLabel.contains("German", ignoreCase = true) || languageLabel.contains("آلمانی") -> Locale.GERMAN
            languageLabel.contains("Spanish", ignoreCase = true) || languageLabel.contains("اسپانیایی") -> Locale("es", "ES")
            else -> Locale("fa", "IR")
        }
        val res = tts?.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.language = Locale.getDefault()
        }
    }

    fun playGeminiAudioChunk(chunkStartMs: Long, audioBytes: ByteArray, isVideoPlaying: Boolean) {
        if (!isVideoPlaying) {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
                onDuckOriginalAudio(false)
            }
            return
        }
        if (lastPlayedAudioChunkStart == chunkStartMs) {
            if (mediaPlayer != null && mediaPlayer?.isPlaying == false) {
                runCatching {
                    onDuckOriginalAudio(true)
                    mediaPlayer?.start()
                }
            }
            return
        }
        lastPlayedAudioChunkStart = chunkStartMs
        stopMediaPlayerOnly()

        runCatching {
            val tempFile = File(context.cacheDir, "dub_$chunkStartMs.wav")
            tempFile.writeBytes(audioBytes)
            onDuckOriginalAudio(true)
            mediaPlayer = MediaPlayer().apply {
                setDataSource(tempFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    onDuckOriginalAudio(false)
                    tempFile.delete()
                }
                setOnErrorListener { _, _, _ ->
                    onDuckOriginalAudio(false)
                    true
                }
                start()
            }
        }.onFailure {
            onDuckOriginalAudio(false)
        }
    }

    fun syncCueSpeech(activeCue: SubtitleCue?, isVideoPlaying: Boolean) {
        if (!isVideoPlaying) {
            if (tts?.isSpeaking == true) {
                tts?.stop()
                onDuckOriginalAudio(false)
            }
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
            return
        } else {
            if (mediaPlayer != null && mediaPlayer?.isPlaying == false) {
                runCatching { mediaPlayer?.start() }
            }
        }

        if (activeCue != null && activeCue.id != lastSpokenCueId && ttsReady) {
            lastSpokenCueId = activeCue.id
            tts?.speak(activeCue.text, TextToSpeech.QUEUE_FLUSH, null, activeCue.id)
        }
    }

    fun stopAll() {
        lastSpokenCueId = null
        lastPlayedAudioChunkStart = -1L
        tts?.stop()
        stopMediaPlayerOnly()
        onDuckOriginalAudio(false)
    }

    private fun stopMediaPlayerOnly() {
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
    }

    fun release() {
        stopAll()
        tts?.shutdown()
        tts = null
    }
}
