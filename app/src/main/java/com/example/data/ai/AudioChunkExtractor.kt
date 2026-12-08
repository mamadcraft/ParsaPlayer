package com.example.data.ai

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class AudioPayload(
    val mimeType: String,
    val bytes: ByteArray
)

object AudioChunkExtractor {

    private const val TARGET_SAMPLE_RATE = 16000

    /**
     * Extracts raw 16kHz Mono 16-bit PCM bytes for a video time window.
     */
    suspend fun extractPcm16kMono(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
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
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

                val mime = audioFormat.getString(MediaFormat.KEY_MIME)!!
                var inputSampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var inputChannels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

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
                            if (sampleSize < 0 || sampleTime > endUs) {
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
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0 && bufferInfo.presentationTimeUs >= startUs - 30_000L) {
                                val chunk = ByteArray(bufferInfo.size)
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.get(chunk)
                                writeResampledMono16k(chunk, inputSampleRate, inputChannels, pcmOut)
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
        pcm16Bytes: ByteArray,
        sampleRate: Int,
        channels: Int,
        out: ByteArrayOutputStream
    ) {
        val totalFrames = pcm16Bytes.size / (2 * channels.coerceAtLeast(1))
        if (totalFrames <= 0) return

        val shorts = ShortArray(pcm16Bytes.size / 2)
        ByteBuffer.wrap(pcm16Bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)

        val step = sampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        var pos = 0.0
        while (pos.toInt() < totalFrames) {
            val frameIdx = pos.toInt()
            var sum = 0
            for (c in 0 until channels) {
                val sampleIdx = frameIdx * channels + c
                if (sampleIdx < shorts.size) {
                    sum += shorts[sampleIdx].toInt()
                }
            }
            val monoSample = (sum / channels.coerceAtLeast(1)).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            out.write(monoSample.toInt() and 0xFF)
            out.write((monoSample.toInt() shr 8) and 0xFF)
            pos += step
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
