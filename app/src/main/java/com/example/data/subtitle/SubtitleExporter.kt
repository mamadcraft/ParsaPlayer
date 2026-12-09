package com.example.data.subtitle

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.data.model.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

object SubtitleExporter {

    fun formatSrtTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun formatAsSrt(cues: List<SubtitleCue>): String {
        if (cues.isEmpty()) return ""
        val sorted = cues.sortedBy { it.startMs }
        return buildString {
            sorted.forEachIndexed { idx, cue ->
                val start = cue.startMs.coerceAtLeast(0L)
                val end = cue.endMs.coerceAtLeast(start + 200L)
                append(idx + 1).append('\n')
                append(formatSrtTimestamp(start))
                    .append(" --> ")
                    .append(formatSrtTimestamp(end))
                    .append('\n')
                append(cue.text.trim()).append("\n\n")
            }
        }
    }

    suspend fun saveSingleTrackToDownloads(
        context: Context,
        videoTitle: String,
        cues: List<SubtitleCue>,
        fileSuffix: String,
        timestampTag: Long = System.currentTimeMillis()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(cues.isNotEmpty()) { "No subtitles to save." }
            val baseName = sanitizeBaseName(videoTitle)
            val suffix = if (fileSuffix.isNotBlank()) "_$fileSuffix" else ""
            val fileName = "${baseName}${suffix}_${timestampTag % 100_000}.srt"
            writeSrtFileToParsaDownloads(context, fileName, formatAsSrt(cues))
            fileName
        }
    }

    suspend fun saveSubtitlesToDownloads(
        context: Context,
        videoTitle: String,
        transcriptCues: List<SubtitleCue>,
        translatedCues: List<SubtitleCue>,
        timestampTag: Long = System.currentTimeMillis()
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val baseName = sanitizeBaseName(videoTitle)
            val savedFileNames = mutableListOf<String>()

            if (transcriptCues.isNotEmpty()) {
                val suffix = if (translatedCues.isNotEmpty()) "_original" else ""
                val fileName = "${baseName}${suffix}_${timestampTag % 100_000}.srt"
                writeSrtFileToParsaDownloads(context, fileName, formatAsSrt(transcriptCues))
                savedFileNames.add(fileName)
            }

            if (translatedCues.isNotEmpty()) {
                val fileName = "${baseName}_translated_${timestampTag % 100_000}.srt"
                writeSrtFileToParsaDownloads(context, fileName, formatAsSrt(translatedCues))
                savedFileNames.add(fileName)
            }

            require(savedFileNames.isNotEmpty()) {
                "No subtitles to save."
            }
            savedFileNames
        }
    }

    private fun writeSrtFileToParsaDownloads(
        context: Context,
        fileName: String,
        content: String
    ) {
        val bytes = "\uFEFF$content".toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-subrip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ParsaPlayer")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Unable to create MediaStore download entry")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: error("Unable to open output stream for $fileName")

                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (ex: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw ex
            }
        } else {
            @Suppress("DEPRECATION")
            val publicDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "ParsaPlayer"
            )
            val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
                publicDir
            } else {
                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ParsaPlayer").apply {
                    mkdirs()
                }
            }
            File(targetDir, fileName).writeBytes(bytes)
        }
    }

    private fun sanitizeBaseName(raw: String): String {
        val withoutExt = raw.substringBeforeLast('.', raw).trim()
        val clean = withoutExt.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_')
        return clean.ifBlank { "ParsaPlayer_Subtitle" }.take(64)
    }
}
