package com.mishad.mxcallcapture.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Mixes the available 48 kHz PCM WAV tracks to stereo AAC, then muxes AAC with
 * the already encoded screen video. Original WAVs and the silent-video source
 * are preserved for diagnostics/recovery.
 */
class WavToAacMuxer {
    companion object {
        private const val TAG = "MxAvMuxer"
        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS = 2
        private const val FRAMES_PER_CHUNK = 1_024
        private const val AAC_BIT_RATE = 160_000
    }

    private data class WavInfo(
        val file: File,
        val channels: Int,
        val sampleRate: Int,
        val frames: Long
    )

    fun muxSession(
        videoFile: File,
        microphoneWav: File?,
        playbackWav: File?,
        microphoneOffsetUs: Long,
        playbackOffsetUs: Long,
        outputFile: File
    ): File? {
        if (!videoFile.isFile || videoFile.length() <= 1_024) return null
        val mic = microphoneWav?.takeIf { it.isFile && it.length() > 44 }?.let(::readWavInfo)
        val playback = playbackWav?.takeIf { it.isFile && it.length() > 44 }?.let(::readWavInfo)
        if (mic == null && playback == null) return null
        require(listOfNotNull(mic, playback).all {
            it.sampleRate == SAMPLE_RATE && it.channels in 1..2
        }) { "Only 48 kHz mono/stereo WAV tracks can be muxed" }

        val temporaryAudio = File(outputFile.parentFile, "audio_track_temp.mp4")
        val temporaryFinal = File(outputFile.parentFile, "capture_muxed_temp.mp4")
        try {
            encodeMixedAac(mic, playback, microphoneOffsetUs, playbackOffsetUs, temporaryAudio)
            muxTracks(videoFile, temporaryAudio, temporaryFinal)
            if (outputFile.exists() && !outputFile.delete()) {
                throw IllegalStateException("Could not replace previous muxed recording")
            }
            if (!temporaryFinal.renameTo(outputFile)) {
                temporaryFinal.copyTo(outputFile, overwrite = true)
                temporaryFinal.delete()
            }
            Log.i(TAG, "Created synchronized MP4: ${outputFile.absolutePath}")
            return outputFile
        } finally {
            temporaryAudio.delete()
            temporaryFinal.delete()
        }
    }

    private fun readWavInfo(file: File): WavInfo {
        RandomAccessFile(file, "r").use { raf ->
            require(readAscii(raf, 4) == "RIFF") { "Invalid WAV RIFF header: ${file.name}" }
            raf.seek(20)
            val audioFormat = readU16(raf)
            require(audioFormat == 1) { "Only uncompressed PCM WAV is supported" }
            raf.seek(22)
            val channels = readU16(raf)
            val sampleRate = readU32(raf).toInt()
            raf.seek(34)
            val bitsPerSample = readU16(raf)
            raf.seek(40)
            val dataBytes = readU32(raf)
            require(readAsciiAt(raf, 8, 4) == "WAVE") { "Invalid WAV container" }
            require(dataBytes <= raf.length() - 44L) { "WAV data chunk is truncated" }
            require(bitsPerSample == 16) { "Only PCM16 WAV is supported" }
            require(channels == 1 || channels == 2) { "Unsupported WAV channel count" }
            val bytesPerFrame = channels * 2L
            return WavInfo(file, channels, sampleRate, dataBytes / bytesPerFrame)
        }
    }

    private fun encodeMixedAac(
        mic: WavInfo?,
        playback: WavInfo?,
        micOffsetUs: Long,
        playbackOffsetUs: Long,
        output: File
    ) {
        val micOffsetFrames = usToFrames(micOffsetUs)
        val playbackOffsetFrames = usToFrames(playbackOffsetUs)
        val micEnd = mic?.let { micOffsetFrames + it.frames } ?: 0L
        val playbackEnd = playback?.let { playbackOffsetFrames + it.frames } ?: 0L
        val totalFrames = max(micEnd, playbackEnd)
        require(totalFrames > 0) { "No PCM samples were captured" }

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            SAMPLE_RATE,
            CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AAC_BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAMES_PER_CHUNK * CHANNELS * 2)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var audioMuxer: MediaMuxer? = null
        var audioMuxerStarted = false
        var audioTrack = -1
        var inputFrames = 0L
        var inputEosQueued = false
        var outputEosSeen = false
        var failure: Throwable? = null

        val micFile = mic?.let { RandomAccessFile(it.file, "r") }
        val playbackFile = playback?.let { RandomAccessFile(it.file, "r") }
        try {
            output.parentFile?.let { if (!it.exists()) it.mkdirs() }
            audioMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val info = MediaCodec.BufferInfo()
            while (!outputEosSeen) {
                if (!inputEosQueued) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = encoder.getInputBuffer(inputIndex)
                            ?: throw IllegalStateException("AAC encoder input buffer unavailable")
                        input.clear()
                        if (inputFrames < totalFrames) {
                            val frames = min(FRAMES_PER_CHUNK.toLong(), totalFrames - inputFrames).toInt()
                            val mixed = mixChunk(
                                inputFrames, frames, mic, playback,
                                micOffsetFrames, playbackOffsetFrames,
                                micFile, playbackFile
                            )
                            check(input.remaining() >= mixed.size) {
                                "AAC encoder input buffer is smaller than one PCM chunk"
                            }
                            input.put(mixed)
                            val ptsUs = framesToUs(inputFrames)
                            encoder.queueInputBuffer(inputIndex, 0, mixed.size, ptsUs, 0)
                            inputFrames += frames
                        } else {
                            encoder.queueInputBuffer(
                                inputIndex, 0, 0, framesToUs(inputFrames),
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEosQueued = true
                        }
                    }
                }

                val outputIndex = encoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!audioMuxerStarted) { "AAC output format changed more than once" }
                        audioTrack = audioMuxer.addTrack(encoder.outputFormat)
                        audioMuxer.start()
                        audioMuxerStarted = true
                    }
                    outputIndex >= 0 -> {
                        val encoded = encoder.getOutputBuffer(outputIndex)
                        if (encoded != null && info.size > 0 && audioMuxerStarted &&
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            encoded.position(info.offset)
                            encoded.limit(info.offset + info.size)
                            audioMuxer.writeSampleData(audioTrack, encoded, info)
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputEosSeen = true
                        }
                        encoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            check(audioMuxerStarted) { "AAC encoder did not produce an output format" }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            runCatching { micFile?.close() }
            runCatching { playbackFile?.close() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (audioMuxerStarted) runCatching { audioMuxer?.stop() }
            runCatching { audioMuxer?.release() }
            if (failure != null) output.delete()
        }
    }

    private fun mixChunk(
        globalStart: Long,
        frames: Int,
        mic: WavInfo?,
        playback: WavInfo?,
        micOffset: Long,
        playbackOffset: Long,
        micFile: RandomAccessFile?,
        playbackFile: RandomAccessFile?
    ): ByteArray {
        val micSamples = readStereoSegment(mic, micFile, globalStart, frames, micOffset)
        val playbackSamples = readStereoSegment(playback, playbackFile, globalStart, frames, playbackOffset)
        val output = ByteBuffer.allocate(frames * CHANNELS * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames * CHANNELS) {
            val sample = when {
                mic != null && playback != null ->
                    (micSamples[i] * 0.62f + playbackSamples[i] * 0.62f).toInt()
                mic != null -> micSamples[i].toInt()
                else -> playbackSamples[i].toInt()
            }.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output.putShort(sample.toShort())
        }
        return output.array()
    }

    private fun readStereoSegment(
        info: WavInfo?,
        raf: RandomAccessFile?,
        globalStart: Long,
        outputFrames: Int,
        offsetFrames: Long
    ): ShortArray {
        val result = ShortArray(outputFrames * 2)
        if (info == null || raf == null) return result
        val localStart = max(0L, globalStart - offsetFrames)
        val destinationStart = max(0L, offsetFrames - globalStart).toInt()
        if (localStart >= info.frames || destinationStart >= outputFrames) return result
        val count = min(
            (outputFrames - destinationStart).toLong(),
            info.frames - localStart
        ).toInt()
        if (count <= 0) return result

        val bytesPerFrame = info.channels * 2
        val raw = ByteArray(count * bytesPerFrame)
        raf.seek(44L + localStart * bytesPerFrame)
        raf.readFully(raw)
        val input = ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until count) {
            val left = input.short
            val right = if (info.channels == 2) input.short else left
            val target = (destinationStart + frame) * 2
            result[target] = left
            result[target + 1] = right
        }
        return result
    }

    private fun muxTracks(video: File, audio: File, output: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            videoExtractor.setDataSource(video.absolutePath)
            audioExtractor.setDataSource(audio.absolutePath)
            val videoIndex = findTrack(videoExtractor, "video/")
            val audioIndex = findTrack(audioExtractor, "audio/")
            require(videoIndex >= 0) { "Video track missing from screen recording" }
            require(audioIndex >= 0) { "AAC audio track missing after encoding" }
            videoExtractor.selectTrack(videoIndex)
            audioExtractor.selectTrack(audioIndex)
            val outVideoTrack = muxer.addTrack(videoExtractor.getTrackFormat(videoIndex))
            val outAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioIndex))
            muxer.start()
            muxerStarted = true

            val videoBuffer = ByteBuffer.allocate(2 * 1024 * 1024)
            val audioBuffer = ByteBuffer.allocate(256 * 1024)
            val videoInfo = MediaCodec.BufferInfo()
            val audioInfo = MediaCodec.BufferInfo()
            var videoDone = false
            var audioDone = false
            var videoPts = videoExtractor.sampleTime
            var audioPts = audioExtractor.sampleTime

            while (!videoDone || !audioDone) {
                val takeVideo = !videoDone && (audioDone || videoPts <= audioPts)
                if (takeVideo) {
                    videoBuffer.clear()
                    val size = videoExtractor.readSampleData(videoBuffer, 0)
                    if (size < 0) {
                        videoDone = true
                    } else {
                        videoInfo.set(0, size, videoPts.coerceAtLeast(0), videoExtractor.sampleFlags)
                        muxer.writeSampleData(outVideoTrack, videoBuffer, videoInfo)
                        videoExtractor.advance()
                        videoPts = videoExtractor.sampleTime
                        if (videoPts < 0) videoDone = true
                    }
                } else if (!audioDone) {
                    audioBuffer.clear()
                    val size = audioExtractor.readSampleData(audioBuffer, 0)
                    if (size < 0) {
                        audioDone = true
                    } else {
                        audioInfo.set(0, size, audioPts.coerceAtLeast(0), audioExtractor.sampleFlags)
                        muxer.writeSampleData(outAudioTrack, audioBuffer, audioInfo)
                        audioExtractor.advance()
                        audioPts = audioExtractor.sampleTime
                        if (audioPts < 0) audioDone = true
                    }
                }
            }
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int {
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return index
        }
        return -1
    }

    private fun usToFrames(us: Long): Long = (us.coerceAtLeast(0) * SAMPLE_RATE) / 1_000_000L
    private fun framesToUs(frames: Long): Long = frames * 1_000_000L / SAMPLE_RATE

    private fun readAscii(raf: RandomAccessFile, count: Int): String {
        val bytes = ByteArray(count)
        raf.readFully(bytes)
        return String(bytes, Charsets.US_ASCII)
    }

    private fun readAsciiAt(raf: RandomAccessFile, offset: Long, count: Int): String {
        raf.seek(offset)
        return readAscii(raf, count)
    }

    private fun readU16(raf: RandomAccessFile): Int =
        raf.readUnsignedByte() or (raf.readUnsignedByte() shl 8)

    private fun readU32(raf: RandomAccessFile): Long =
        raf.readUnsignedByte().toLong() or
            (raf.readUnsignedByte().toLong() shl 8) or
            (raf.readUnsignedByte().toLong() shl 16) or
            (raf.readUnsignedByte().toLong() shl 24)
}
