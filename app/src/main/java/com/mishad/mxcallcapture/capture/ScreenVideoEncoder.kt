package com.mishad.mxcallcapture.capture

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.view.Surface
import android.util.Log
import android.os.SystemClock
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Encodes the MediaProjection display stream to a standalone H.264 MP4.
 * Audio is intentionally kept in separate WAV tracks until AAC muxing and
 * timestamp synchronization are implemented and validated.
 */
class ScreenVideoEncoder(
    private val context: Context,
    private val projection: MediaProjection,
    private val outputFile: File
) {
    companion object {
        private const val TAG = "MxScreenEncoder"
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val MAX_DIMENSION = 1920
        private const val FRAME_RATE = 30
        private const val BIT_RATE = 5_000_000
    }

    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: android.hardware.display.VirtualDisplay? = null
    private var drainThread: Thread? = null
    @Volatile private var stopping = false
    @Volatile private var muxerStarted = false
    @Volatile private var drainFailure: Throwable? = null
    private var videoTrackIndex = -1
    @Volatile var startedAtElapsedRealtimeNanos: Long = 0L
        private set

    fun start() {
        check(codec == null) { "Video encoder has already been started" }
        val metrics = context.resources.displayMetrics
        val sourceWidth = metrics.widthPixels.coerceAtLeast(2)
        val sourceHeight = metrics.heightPixels.coerceAtLeast(2)
        val scale = min(1f, MAX_DIMENSION.toFloat() / max(sourceWidth, sourceHeight))
        val width = evenDimension((sourceWidth * scale).toInt())
        val height = evenDimension((sourceHeight * scale).toInt())

        outputFile.parentFile?.let {
            if (!it.exists() && !it.mkdirs()) {
                throw IllegalStateException("Could not create video output directory")
            }
        }

        try {
            val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }

            codec = MediaCodec.createEncoderByType(MIME).also {
                it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = it.createInputSurface()
                it.start()
            }
            muxer = MediaMuxer(
                outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            virtualDisplay = projection.createVirtualDisplay(
                "MxCallCapture screen",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inputSurface,
                null,
                null
            ) ?: throw IllegalStateException("Android could not create the screen virtual display")
            startedAtElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()

            drainThread = thread(name = "MxVideoMuxer", isDaemon = true) {
                runCatching { drainEncoder() }
                    .onFailure {
                        drainFailure = it
                        Log.e(TAG, "Video encoder drain failed", it)
                    }
            }
            Log.i(TAG, "Screen video started at ${width}x${height}")
        } catch (error: Exception) {
            releaseResources(stopCodec = true)
            throw error
        }
    }

    private fun drainEncoder() {
        val activeCodec = codec ?: return
        val info = MediaCodec.BufferInfo()
        var outputDone = false
        var idleAfterStop = 0
        var firstVideoPtsUs: Long? = null

        while (!outputDone) {
            val index = activeCodec.dequeueOutputBuffer(info, 10_000)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (stopping) {
                        idleAfterStop++
                        if (idleAfterStop > 100) break
                    }
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!muxerStarted) { "Video output format changed more than once" }
                    val track = muxer?.addTrack(activeCodec.outputFormat)
                        ?: throw IllegalStateException("Video muxer is unavailable")
                    videoTrackIndex = track
                    muxer?.start()
                    muxerStarted = true
                }
                index >= 0 -> {
                    val encoded = activeCodec.getOutputBuffer(index)
                    if (encoded != null && info.size > 0 && muxerStarted &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        val firstPts = firstVideoPtsUs ?: info.presentationTimeUs.also {
                            firstVideoPtsUs = it
                        }
                        val normalizedInfo = MediaCodec.BufferInfo().apply {
                            set(
                                info.offset,
                                info.size,
                                (info.presentationTimeUs - firstPts).coerceAtLeast(0L),
                                info.flags
                            )
                        }
                        muxer?.writeSampleData(videoTrackIndex, encoded, normalizedInfo)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                    activeCodec.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    fun stop() {
        if (codec == null) return
        stopping = true
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { codec?.signalEndOfInputStream() }
        runCatching { drainThread?.join(5_000) }
        if (drainThread?.isAlive == true) {
            Log.w(TAG, "Video drain thread exceeded shutdown timeout")
        }
        releaseResources(stopCodec = true)
        drainThread = null
        drainFailure?.let { Log.w(TAG, "Video file may be incomplete", it) }
        drainFailure = null
    }

    private fun releaseResources(stopCodec: Boolean) {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        if (stopCodec) runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
        if (muxerStarted) runCatching { muxer?.stop() }
        muxerStarted = false
        runCatching { muxer?.release() }
        muxer = null
    }

    private fun evenDimension(value: Int): Int = value.coerceAtLeast(2) and -2
}
