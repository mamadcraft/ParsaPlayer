package com.example.data.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

data class AudioPayload(
    val mimeType: String,
    val bytes: ByteArray
)

object AudioChunkExtractor {

    private const val TARGET_SAMPLE_RATE = 16000
    private val decoderSemaphore = Semaphore(2)

    suspend fun extractDurationMs(context: Context, uri: Uri): Long = withContext(Dispatchers.IO) {
        val fromRetriever = runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrDefault(0L)
        if (fromRetriever > 0L) return@withContext fromRetriever

        runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                var maxUs = 0L
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        maxUs = maxOf(maxUs, fmt.getLong(MediaFormat.KEY_DURATION))
                    }
                }
                maxUs / 1000L
            } finally {
                runCatching { extractor.release() }
            }
        }.getOrDefault(0L)
    }

    /**
     * Extracts raw 16kHz Mono 16-bit PCM bytes for a video time window.
     */
    suspend fun extractPcm16kMono(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        decoderSemaphore.withPermit {
            runCatching {
                val extractor = MediaExtractor()
                var codec: MediaCodec? = null
                try {
                extractor.setDataSource(context, uri, null)
                var audioTrackIndex = -1
                var audioFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        audioFormat = format
                        break
                    }
                }
                require(audioTrackIndex >= 0 && audioFormat != null) {
                    "No audio track found in video."
                }

                extractor.selectTrack(audioTrackIndex)
                val startUs = startMs.coerceAtLeast(0L) * 1000L
                val endUs = startUs + durationMs * 1000L
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                val mime = audioFormat.getString(MediaFormat.KEY_MIME)!!
                var inputSampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var inputChannels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var inputPcmEncoding = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ) {
                    audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(audioFormat, null, null, 0)
                codec.start()

                val pcmOut = ByteArrayOutputStream()
                val bufferInfo = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                val timeoutUs = 10_000L

                while (!sawOutputEos) {
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(timeoutUs)
                        if (inIdx >= 0) {
                            val inputBuffer = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            val sampleTime = extractor.sampleTime
                            if (sampleSize < 0 || (sampleTime >= 0L && sampleTime > endUs)) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFormat = codec.outputFormat
                            if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                inputSampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                inputChannels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                                outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ) {
                                inputPcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && outBuf != null && bufferInfo.size > 0 && bufferInfo.presentationTimeUs >= startUs - 30_000L) {
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.get(chunk)
                                writeResampledMono16k(
                                    rawPcmBytes = chunk,
                                    sampleRate = inputSampleRate,
                                    channels = inputChannels,
                                    pcmEncoding = inputPcmEncoding,
                                    out = pcmOut
                                )
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                    }
                }

                val pcmBytes = pcmOut.toByteArray()
                require(pcmBytes.isNotEmpty()) {
                    "No audio data in this segment."
                }
                pcmBytes
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
            }
        }
    }

    /**
     * Compresses 16kHz Mono PCM into a ~24kbps AAC M4A container (~10x smaller than WAV)
     * for ultra-fast REST upload to Gemini models. Falls back to WAV if encoder is unavailable.
     */
    suspend fun compressPcmToFastRestAudio(context: Context, pcmBytes: ByteArray): AudioPayload =
        withContext(Dispatchers.IO) {
            val encodedM4a = runCatching {
                encodePcmToM4a(context, pcmBytes, TARGET_SAMPLE_RATE, 24_000)
            }.getOrNull()

            if (encodedM4a != null && encodedM4a.isNotEmpty()) {
                AudioPayload(mimeType = "audio/mp4", bytes = encodedM4a)
            } else {
                AudioPayload(
                    mimeType = "audio/wav",
                    bytes = wrapPcmAsWav(pcmBytes, TARGET_SAMPLE_RATE, 1, 16)
                )
            }
        }

    private fun encodePcmToM4a(
        context: Context,
        pcmBytes: ByteArray,
        sampleRate: Int,
        bitRate: Int
    ): ByteArray {
        val tempFile = File.createTempFile("parsa_clip_", ".m4a", context.cacheDir)
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false

            val bufferInfo = MediaCodec.BufferInfo()
            var offset = 0
            var inputDone = false
            var outputDone = false
            var ptsUs = 0L
            val bytesPerSample = 2
            val timeoutUs = 10_000L

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = encoder.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        if (offset >= pcmBytes.size) {
                            encoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                ptsUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val toWrite = minOf(inBuf.remaining(), pcmBytes.size - offset)
                            inBuf.put(pcmBytes, offset, toWrite)
                            val samples = toWrite / bytesPerSample
                            encoder.queueInputBuffer(inIdx, 0, toWrite, ptsUs, 0)
                            offset += toWrite
                            ptsUs += (samples * 1_000_000L) / sampleRate
                        }
                    }
                }

                val outIdx = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            muxerStarted
                        ) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (muxerStarted) {
                muxer.stop()
            }
            return tempFile.readBytes()
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            tempFile.delete()
        }
    }

    private fun writeResampledMono16k(
        rawPcmBytes: ByteArray,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int,
        out: ByteArrayOutputStream
    ) {
        val ch = channels.coerceAtLeast(1)
        val monoFloats = decodeToNormalizedMono(rawPcmBytes, ch, pcmEncoding)
        if (monoFloats.isEmpty()) return

        val step = sampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        if (step <= 1.01) {
            // Upsample or 1:1 with linear interpolation
            var pos = 0.0
            while (pos < monoFloats.size) {
                val i0 = pos.toInt().coerceIn(0, monoFloats.lastIndex)
                val i1 = (i0 + 1).coerceAtMost(monoFloats.lastIndex)
                val frac = (pos - i0).toFloat()
                val sample = monoFloats[i0] + (monoFloats[i1] - monoFloats[i0]) * frac
                val s16 = (sample.coerceIn(-1f, 1f) * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.write(s16 and 0xFF)
                out.write((s16 shr 8) and 0xFF)
                pos += step
            }
        } else {
            // Downsample with box-averaging anti-alias filter across [pos, pos + step)
            var pos = 0.0
            while (pos < monoFloats.size) {
                val startIdx = pos.toInt().coerceIn(0, monoFloats.lastIndex)
                val endIdx = (pos + step).toInt().coerceIn(startIdx + 1, monoFloats.size)
                var sum = 0f
                for (i in startIdx until endIdx) {
                    sum += monoFloats[i]
                }
                val avg = sum / (endIdx - startIdx).coerceAtLeast(1)
                val s16 = (avg.coerceIn(-1f, 1f) * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.write(s16 and 0xFF)
                out.write((s16 shr 8) and 0xFF)
                pos += step
            }
        }
    }

    private fun decodeToNormalizedMono(
        rawBytes: ByteArray,
        channels: Int,
        pcmEncoding: Int
    ): FloatArray {
        val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val totalFloats = rawBytes.size / 4
                val frames = totalFloats / channels
                if (frames <= 0) return FloatArray(0)
                val fb = bb.asFloatBuffer()
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += fb.get()
                    }
                    sum / channels
                }
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = rawBytes.size / channels
                if (frames <= 0) return FloatArray(0)
                FloatArray(frames) { f ->
                    var sum = 0f
                    for (c in 0 until channels) {
                        val unsigned = rawBytes[f * channels + c].toInt() and 0xFF
                        sum += (unsigned - 128) / 128f
                    }
                    sum / channels
                }
            }
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val frames = rawBytes.size / (3 * channels)
                if (frames <= 0) return FloatArray(0)
                FloatArray(frames) { f ->
                    var sum = 0f
                    for (c in 0 until channels) {
                        val base = (f * channels + c) * 3
                        val b0 = rawBytes[base].toInt() and 0xFF
                        val b1 = rawBytes[base + 1].toInt() and 0xFF
                        val b2 = rawBytes[base + 2].toInt()
                        val v24 = (b2 shl 16) or (b1 shl 8) or b0
                        sum += v24 / 8388608f
                    }
                    sum / channels
                }
            }
            AudioFormat.ENCODING_PCM_32BIT -> {
                val frames = rawBytes.size / (4 * channels)
                if (frames <= 0) return FloatArray(0)
                val ib = bb.asIntBuffer()
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += ib.get() / 2147483648f
                    }
                    sum / channels
                }
            }
            else -> {
                // ENCODING_PCM_16BIT
                val totalShorts = rawBytes.size / 2
                val frames = totalShorts / channels
                if (frames <= 0) return FloatArray(0)
                val sb = bb.asShortBuffer()
                FloatArray(frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += sb.get() / 32768f
                    }
                    sum / channels
                }
            }
        }
    }

    fun wrapPcmAsWav(pcmBytes: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = pcmBytes.size
        val totalDataLen = dataSize + 36
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        return header + pcmBytes
    }
}
