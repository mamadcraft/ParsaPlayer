package com.example.data.subtitle

import android.content.Context
import android.net.Uri
import com.example.data.model.SubtitleCue
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.Charset

object SubtitleParser {

    fun parseFromUri(context: Context, uri: Uri, fileNameHint: String? = null): List<SubtitleCue> {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return emptyList()

        // Try UTF-8 first, fallback to Windows-1256 (common for older Persian SRTs) if replacement chars appear
        var content = rawBytes.toString(Charsets.UTF_8)
        if (content.contains('\uFFFD')) {
            val win1256 = runCatching {
                rawBytes.toString(Charset.forName("windows-1256"))
            }.getOrNull()
            if (!win1256.isNullOrBlank()) {
                content = win1256
            }
        }
        // Strip UTF-8 BOM if present
        content = content.removePrefix("\uFEFF")

        val lowerName = (fileNameHint ?: uri.lastPathSegment ?: "").lowercase()
        return when {
            lowerName.endsWith(".vtt") || content.trimStart().startsWith("WEBVTT") -> parseVtt(content)
            lowerName.endsWith(".ass") || lowerName.endsWith(".ssa") || content.contains("[Events]") -> parseAss(content)
            else -> parseSrt(content)
        }
    }

    fun parseSrt(content: String): List<SubtitleCue> {
        val normalized = content.replace("\r\n", "\n").replace("\r", "\n")
        val blocks = normalized.split(Regex("\n\\s*\n"))
        val cues = mutableListOf<SubtitleCue>()
        val timeRegex = Regex("""(\d{1,2}:\d{2}:\d{2}[,\.]\d{1,3})\s*-->\s*(\d{1,2}:\d{2}:\d{2}[,\.]\d{1,3})""")

        blocks.forEachIndexed { index, block ->
            val lines = block.trim().lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) return@forEachIndexed
            val timeLineIdx = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (timeLineIdx == -1) return@forEachIndexed

            val match = timeRegex.find(lines[timeLineIdx]) ?: return@forEachIndexed
            val startMs = parseTimestampMs(match.groupValues[1])
            val endMs = parseTimestampMs(match.groupValues[2])
            val text = lines.drop(timeLineIdx + 1)
                .joinToString("\n")
                .replace(Regex("<[^>]*>"), "")
                .trim()

            if (text.isNotEmpty() && endMs > startMs) {
                cues.add(SubtitleCue("srt_$index", startMs, endMs, text))
            }
        }
        return cues.sortedBy { it.startMs }
    }

    fun parseVtt(content: String): List<SubtitleCue> {
        val normalized = content.replace("\r\n", "\n").replace("\r", "\n")
        val blocks = normalized.split(Regex("\n\\s*\n"))
        val cues = mutableListOf<SubtitleCue>()
        val timeRegex = Regex("""((?:\d{1,2}:)?\d{2}:\d{2}\.\d{3})\s*-->\s*((?:\d{1,2}:)?\d{2}:\d{2}\.\d{3})""")

        blocks.forEachIndexed { index, block ->
            val lines = block.trim().lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) return@forEachIndexed
            val timeLineIdx = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (timeLineIdx == -1) return@forEachIndexed

            val match = timeRegex.find(lines[timeLineIdx]) ?: return@forEachIndexed
            val startMs = parseTimestampMs(match.groupValues[1])
            val endMs = parseTimestampMs(match.groupValues[2])
            val text = lines.drop(timeLineIdx + 1)
                .joinToString("\n")
                .replace(Regex("<[^>]*>"), "")
                .trim()

            if (text.isNotEmpty() && endMs > startMs) {
                cues.add(SubtitleCue("vtt_$index", startMs, endMs, text))
            }
        }
        return cues.sortedBy { it.startMs }
    }

    fun parseAss(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val lines = content.replace("\r\n", "\n").lines()
        var inEvents = false
        var formatFields: List<String> = emptyList()

        lines.forEachIndexed { idx, rawLine ->
            val line = rawLine.trim()
            if (line.equals("[Events]", ignoreCase = true)) {
                inEvents = true
                return@forEachIndexed
            }
            if (line.startsWith("[") && !line.equals("[Events]", ignoreCase = true)) {
                inEvents = false
                return@forEachIndexed
            }
            if (!inEvents) return@forEachIndexed

            if (line.startsWith("Format:", ignoreCase = true)) {
                formatFields = line.substringAfter(":").split(",").map { it.trim().lowercase() }
            } else if (line.startsWith("Dialogue:", ignoreCase = true)) {
                val payload = line.substringAfter(":").trimStart()
                val fieldCount = if (formatFields.isNotEmpty()) formatFields.size else 10
                val parts = payload.split(",", limit = fieldCount)
                val startIdx = formatFields.indexOf("start").takeIf { it >= 0 } ?: 1
                val endIdx = formatFields.indexOf("end").takeIf { it >= 0 } ?: 2
                val textIdx = formatFields.indexOf("text").takeIf { it >= 0 } ?: 9

                if (parts.size > textIdx) {
                    val startMs = parseAssTimestampMs(parts[startIdx].trim())
                    val endMs = parseAssTimestampMs(parts[endIdx].trim())
                    val cleanedText = parts[textIdx]
                        .replace("\\N", "\n")
                        .replace("\\n", "\n")
                        .replace(Regex("\\{[^}]*\\}"), "")
                        .trim()
                    if (cleanedText.isNotEmpty() && endMs > startMs) {
                        cues.add(SubtitleCue("ass_$idx", startMs, endMs, cleanedText))
                    }
                }
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimestampMs(raw: String): Long {
        val clean = raw.trim().replace(',', '.')
        val parts = clean.split(":")
        val (h, m, sAndMs) = when (parts.size) {
            3 -> Triple(parts[0].toLongOrNull() ?: 0L, parts[1].toLongOrNull() ?: 0L, parts[2])
            2 -> Triple(0L, parts[0].toLongOrNull() ?: 0L, parts[1])
            else -> return 0L
        }
        val secParts = sAndMs.split(".")
        val s = secParts[0].toLongOrNull() ?: 0L
        val msStr = secParts.getOrElse(1) { "0" }.padEnd(3, '0').take(3)
        val ms = msStr.toLongOrNull() ?: 0L
        return (h * 3600 + m * 60 + s) * 1000L + ms
    }

    private fun parseAssTimestampMs(raw: String): Long {
        val parts = raw.split(":")
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: 0L
        val m = parts[1].toLongOrNull() ?: 0L
        val secParts = parts[2].split(".")
        val s = secParts[0].toLongOrNull() ?: 0L
        val cs = secParts.getOrElse(1) { "0" }.padEnd(2, '0').take(2).toLongOrNull() ?: 0L
        return (h * 3600 + m * 60 + s) * 1000L + cs * 10L
    }
}
