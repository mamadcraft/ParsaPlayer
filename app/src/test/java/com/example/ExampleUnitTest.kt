package com.example

import com.example.data.subtitle.SubtitleParser
import com.example.ui.i18n.AppLanguage
import com.example.ui.i18n.stringsFor
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ExampleUnitTest {
    @Test
    fun parseSrt_extractsTimedCuesCorrectly() {
        val srt = """
            1
            00:00:01,500 --> 00:00:04,250
            سلام دنیا!

            2
            00:00:05,000 --> 00:00:08,000
            <i>تست زیرنویس</i>
        """.trimIndent()

        val cues = SubtitleParser.parseSrt(srt)
        assertEquals(2, cues.size)
        assertEquals(1500L, cues[0].startMs)
        assertEquals(4250L, cues[0].endMs)
        assertEquals("سلام دنیا!", cues[0].text)
        assertEquals("تست زیرنویس", cues[1].text)
    }

    @Test
    fun parseVtt_extractsTimedCuesCorrectly() {
        val vtt = """
            WEBVTT

            00:02.000 --> 00:05.500
            Line one
        """.trimIndent()

        val cues = SubtitleParser.parseVtt(vtt)
        assertEquals(1, cues.size)
        assertEquals(2000L, cues[0].startMs)
        assertEquals(5500L, cues[0].endMs)
        assertEquals("Line one", cues[0].text)
    }

    @Test
    fun languageResolution_fallsBackToEnglishForUnsupportedLocales() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ja", "JP"))
            assertEquals(AppLanguage.ENGLISH, AppLanguage.resolveEffective(AppLanguage.SYSTEM))

            Locale.setDefault(Locale("fa", "IR"))
            assertEquals(AppLanguage.PERSIAN, AppLanguage.resolveEffective(AppLanguage.SYSTEM))

            Locale.setDefault(Locale("ar", "SA"))
            assertEquals(AppLanguage.ARABIC, AppLanguage.resolveEffective(AppLanguage.SYSTEM))

            Locale.setDefault(Locale("fr", "FR"))
            assertEquals(AppLanguage.FRENCH, AppLanguage.resolveEffective(AppLanguage.SYSTEM))

            Locale.setDefault(Locale("es", "ES"))
            assertEquals(AppLanguage.SPANISH, AppLanguage.resolveEffective(AppLanguage.SYSTEM))

            assertEquals("Settings", stringsFor(AppLanguage.ENGLISH).settingsTitle)
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun aiTaskAndModelConfig_includesFlashLiteAndTranscribeModels() {
        val tasks = com.example.data.model.AiTaskType.entries
        assertEquals(2, tasks.size)
        val defaults = com.example.data.model.ModelPriorityConfig()
        assertEquals(true, defaults.transcribeModels.contains("gemini-3.5-transcribe"))
        assertEquals(true, defaults.transcribeModels.contains("gemini-3.5-transcribe-live"))
        assertEquals(true, defaults.transcribeModels.contains("gemini-3.5-flash-lite"))
        assertEquals("gemini-3.5-flash-lite", defaults.subtitleTranslateModels.first())
    }

    @Test
    fun directTranslateWindow_splitsStartup15sAndBatch60sCleanly() {
        val startupSlices = com.example.ui.player.PlayerViewModel.buildWindowSubChunks(0L, 15_000L)
        assertEquals(listOf(0L..15_000L), startupSlices)

        val minuteSlices = com.example.ui.player.PlayerViewModel.buildWindowSubChunks(15_000L, 60_000L)
        assertEquals(
            listOf(15_000L..35_000L, 35_000L..55_000L, 55_000L..75_000L),
            minuteSlices
        )
    }

    @Test
    fun liveTranscriptMerging_handlesCumulativeDeltasDuplicatesAndInterim() {
        val buf = StringBuilder()
        com.example.data.ai.GeminiLiveWebSocketClient.appendTranscriptSegment(buf, "Hello")
        com.example.data.ai.GeminiLiveWebSocketClient.appendTranscriptSegment(buf, "Hello world.")
        com.example.data.ai.GeminiLiveWebSocketClient.appendTranscriptSegment(buf, "Hello world.")
        com.example.data.ai.GeminiLiveWebSocketClient.appendTranscriptSegment(buf, "How are you?")
        assertEquals("Hello world. How are you?", buf.toString())

        val combined = com.example.data.ai.GeminiLiveWebSocketClient.mergeTranscriptAndInterim(
            finalized = "Hello world.",
            interim = "How are"
        )
        assertEquals("Hello world. How are", combined)

        val onlyInput = com.example.data.ai.GeminiLiveWebSocketClient.resolveBestResponse(
            modelText = "",
            outputTranscript = "",
            inputTranscript = "Hello world.",
            audioWavBytes = null
        )
        assertEquals(true, onlyInput.cameFromInputTranscriptionOnly)
        assertEquals("Hello world.", onlyInput.text)

        val fromModel = com.example.data.ai.GeminiLiveWebSocketClient.resolveBestResponse(
            modelText = "سلام دنیا.",
            outputTranscript = "",
            inputTranscript = "Hello world.",
            audioWavBytes = null
        )
        assertEquals(false, fromModel.cameFromInputTranscriptionOnly)
        assertEquals("سلام دنیا.", fromModel.text)
    }
}
