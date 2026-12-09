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
    fun aiTaskAndModelConfig_usesRequestedV2DefaultsOnly() {
        val tasks = com.example.data.model.AiTaskType.entries
        assertEquals(2, tasks.size)
        val expected = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        val defaults = com.example.data.model.ModelPriorityConfig()
        assertEquals(expected, defaults.transcribeModels)
        assertEquals(expected, defaults.subtitleTranslateModels)
    }

    @Test
    fun lookaheadWindowPlanner_uses15sInitialAnd60sSubsequentChunks() {
        val initialPlan = com.example.ui.player.PlayerViewModel.planLookaheadWindows(
            currentPosMs = 0L,
            durationMs = 400_000L,
            knownRanges = emptyList(),
            isStartupForCurrentPos = true
        )
        assertEquals(
            listOf(
                0L..15_000L,
                15_000L..75_000L,
                75_000L..135_000L,
                135_000L..195_000L,
                195_000L..255_000L,
                255_000L..300_000L
            ),
            initialPlan
        )

        val continuationPlan = com.example.ui.player.PlayerViewModel.planLookaheadWindows(
            currentPosMs = 5_000L,
            durationMs = 400_000L,
            knownRanges = listOf(0L..15_000L, 15_000L..75_000L),
            isStartupForCurrentPos = false
        )
        assertEquals(75_000L..135_000L, continuationPlan.first())
    }

    @Test
    fun engineRateTracker_enforces3RpmAnd15sCooldownAcrossConcurrentPool() {
        var fakeClock = 1_000_000L
        val tracker = com.example.data.ai.EngineRateTracker(
            maxStartsPerMinute = 3,
            errorCooldownMs = 15_000L,
            timeProvider = { fakeClock }
        )
        val slotA = com.example.data.ai.EngineSlot(
            apiKeyEntry = com.example.data.model.ApiKeyEntry(id = "k1", label = "Key 1", key = "a"),
            model = "gemini-3.5-flash-lite"
        )
        val slotB = com.example.data.ai.EngineSlot(
            apiKeyEntry = com.example.data.model.ApiKeyEntry(id = "k2", label = "Key 2", key = "b"),
            model = "gemini-3.1-flash-lite"
        )

        // Max 3 starts within 60s for a single slot
        repeat(3) {
            val acq = tracker.tryAcquire(listOf(slotA)) as com.example.data.ai.SlotAcquireResult.Acquired
            assertEquals(slotA.slotId, acq.slot.slotId)
            tracker.releaseSuccess(acq.slot)
        }
        val fourth = tracker.tryAcquire(listOf(slotA))
        assertEquals(true, fourth is com.example.data.ai.SlotAcquireResult.Wait)

        // Advance past 60s window -> slotA becomes available again
        fakeClock += 60_001L
        val afterWindow = tracker.tryAcquire(listOf(slotA)) as com.example.data.ai.SlotAcquireResult.Acquired
        tracker.releaseError(afterWindow.slot)

        // After slotA errors (15s cooldown), pool immediately routes to healthy slotB
        val fallback = tracker.tryAcquire(listOf(slotA, slotB)) as com.example.data.ai.SlotAcquireResult.Acquired
        assertEquals(slotB.slotId, fallback.slot.slotId)
        tracker.releaseSuccess(fallback.slot)

        // Advance past 15s cooldown -> slotA can be acquired again
        fakeClock += 15_001L
        val recovered = tracker.tryAcquire(listOf(slotA))
        assertEquals(true, recovered is com.example.data.ai.SlotAcquireResult.Acquired)
    }

    @Test
    fun subtitleExporter_formatsSrtTimestampsAndBlocksCleanly() {
        val cues = listOf(
            com.example.data.model.SubtitleCue(id = "2", startMs = 5_000L, endMs = 8_250L, text = "دوم"),
            com.example.data.model.SubtitleCue(id = "1", startMs = 1_500L, endMs = 4_000L, text = "اول")
        )
        val srt = com.example.data.subtitle.SubtitleExporter.formatAsSrt(cues)
        val expected = """
            1
            00:00:01,500 --> 00:00:04,000
            اول

            2
            00:00:05,000 --> 00:00:08,250
            دوم


        """.trimIndent()
        assertEquals(expected, srt)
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

    @Test
    fun normalizeSubtitleCues_keepsShortMultiSentenceGroupedAndSplitsLongMonologueCleanly() {
        val shortCombined = com.example.data.model.SubtitleCue(
            id = "c1",
            startMs = 1_000L,
            endMs = 4_500L,
            text = "Wait a second. Are you sure? Let's go!"
        )
        val shortResult = com.example.data.ai.GeminiFailoverClient.normalizeSubtitleCues(listOf(shortCombined))
        assertEquals(1, shortResult.size)
        assertEquals("Wait a second. Are you sure? Let's go!", shortResult[0].text)
        assertEquals(1_000L, shortResult[0].startMs)
        assertEquals(4_500L, shortResult[0].endMs)

        val giantMonologue = com.example.data.model.SubtitleCue(
            id = "c2",
            startMs = 10_000L,
            endMs = 24_000L,
            text = "We tried calling the station three times before midnight, and nobody picked up the phone. " +
                "Then the power went out across the entire block so we packed our bags in the dark. " +
                "By the time we reached the bridge, the storm had already flooded the lower road."
        )
        val splitResult = com.example.data.ai.GeminiFailoverClient.normalizeSubtitleCues(
            cues = listOf(giantMonologue),
            maxCharsPerCue = 88,
            minPartChars = 22
        )
        assertEquals(true, splitResult.size >= 3)
        assertEquals(10_000L, splitResult.first().startMs)
        assertEquals(24_000L, splitResult.last().endMs)
        splitResult.forEach { part ->
            assertEquals(true, part.text.length >= 22)
            assertEquals(true, part.endMs > part.startMs)
        }
        for (i in 0 until splitResult.size - 1) {
            assertEquals(splitResult[i].endMs, splitResult[i + 1].startMs)
        }
    }
}
