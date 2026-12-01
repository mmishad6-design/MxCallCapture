package com.mishad.mxcallcapture.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Screen-video and audio-track prototype. Android and each source app decide
 * which playback streams are capturable. This service does not bypass call-audio policy.
 */
class AudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.mishad.mxcallcapture.START"
        const val ACTION_STOP = "com.mishad.mxcallcapture.STOP"
        const val ACTION_STATUS = "com.mishad.mxcallcapture.STATUS"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_STATUS = "status"
        private const val CHANNEL_ID = "mx_capture_status"
        private const val NOTIFICATION_ID = 4101
        private const val TAG = "MxAudioEngine"
        private const val SAMPLE_RATE = 48_000
    }

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var micRecord: AudioRecord? = null
    private var playbackRecord: AudioRecord? = null
    private var micThread: Thread? = null
    private var playbackThread: Thread? = null
    private var micWriter: PcmWavWriter? = null
    private var playbackWriter: PcmWavWriter? = null
    private var activeSessionDirectory: File? = null
    private var videoEncoder: ScreenVideoEncoder? = null
    private var sessionClockStartNanos = 0L
    private var microphoneOffsetUs = 0L
    private var playbackOffsetUs = 0L
    private val stopRequested = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopCapture("Capture stopped.")
            ACTION_START -> {
                try {
                    startCaptureForeground()
                    startCapture(intent)
                } catch (error: Exception) {
                    Log.e(TAG, "Unable to start capture", error)
                    stopCapture("Could not start: ${error.message ?: error.javaClass.simpleName}")
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startCaptureForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTIFICATION_ID, notification, types)
        } else {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        }
    }

    private fun startCapture(intent: Intent) {
        if (running.get()) return

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        } ?: throw IllegalArgumentException("Missing screen-capture permission data")

        // Android 14+ requires the foreground service to be active before this call.
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("Android did not create a MediaProjection session")

        projection = mediaProjection
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "MediaProjection stopped by the system or user")
                stopCapture("Screen-capture session ended.", stopProjection = false)
            }
        }
        projectionCallback = callback
        mediaProjection.registerCallback(callback, mainHandler)

        val baseDir = getExternalFilesDir(null) ?: filesDir
        val sessionDir = File(
            baseDir,
            "MxCallCapture/sessions/${System.currentTimeMillis()}"
        )
        if (!sessionDir.mkdirs() && !sessionDir.isDirectory) {
            throw IllegalStateException("Could not create the session folder")
        }
        activeSessionDirectory = sessionDir
        sessionClockStartNanos = SystemClock.elapsedRealtimeNanos()
        microphoneOffsetUs = 0L
        playbackOffsetUs = 0L

        videoEncoder = runCatching {
            ScreenVideoEncoder(
                this,
                mediaProjection,
                File(sessionDir, "screen_video.mp4")
            ).also { it.start() }
        }.onFailure {
            Log.w(TAG, "Screen video capture is unavailable; continuing with audio tracks", it)
        }.getOrNull()

        running.set(true)
        val microphoneStarted = startMicrophone(File(sessionDir, "microphone.wav"))
        val playbackStarted = startPlaybackCapture(
            File(sessionDir, "playback_allowed_by_android.wav")
        )

        if (!microphoneStarted && !playbackStarted && videoEncoder == null) {
            throw IllegalStateException("No audio or video capture source could be started")
        }

        Log.i(
            TAG,
            "Capture started. microphone=$microphoneStarted, " +
                "playback=$playbackStarted, video=${videoEncoder != null}, " +
                "folder=${sessionDir.absolutePath}"
        )
        val audioSources = listOfNotNull(
            if (microphoneStarted) "microphone" else null,
            if (playbackStarted) "permitted playback" else null
        ).joinToString(" + ")
        val mode = when {
            videoEncoder != null && audioSources.isNotEmpty() ->
                "Recording • screen video + $audioSources"
            videoEncoder != null -> "Recording • screen video only"
            audioSources.isNotEmpty() -> "Recording • $audioSources only (video unavailable)"
            else -> "Recording"
        }
        publishStatus(mode)
    }

    private fun startMicrophone(output: File): Boolean {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            Log.e(TAG, "Invalid microphone buffer size: $minBuffer")
            return false
        }

        var record: AudioRecord? = null
        var writer: PcmWavWriter? = null
        return try {
            record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer * 2
            )
            check(record.state == AudioRecord.STATE_INITIALIZED) {
                "Microphone AudioRecord failed to initialize"
            }
            writer = PcmWavWriter(output, SAMPLE_RATE, 1)
            microphoneOffsetUs = elapsedOffsetFromVideoStartUs()
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "Microphone did not enter recording state"
            }

            val activeRecord = record
            val activeWriter = writer
            micRecord = activeRecord
            micWriter = activeWriter
            micThread = thread(name = "MxMicCapture") {
                val buffer = ByteArray(minBuffer)
                while (running.get()) {
                    val count = try {
                        activeRecord.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    } catch (error: Exception) {
                        Log.w(TAG, "Microphone AudioRecord read failed", error)
                        break
                    }
                    if (count > 0) {
                        try {
                            activeWriter.write(buffer, count)
                        } catch (error: Exception) {
                            Log.w(TAG, "Microphone writer stopped", error)
                            break
                        }
                    } else if (count < 0) {
                        Log.w(TAG, "Microphone read stopped with status $count")
                        break
                    }
                }
            }
            true
        } catch (error: Exception) {
            Log.e(TAG, "Microphone capture could not start", error)
            runCatching { record?.release() }
            runCatching { writer?.close() }
            false
        }
    }

    private fun startPlaybackCapture(output: File): Boolean {
        val mediaProjection = projection ?: return false
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            Log.w(TAG, "Invalid playback buffer size: $minBuffer")
            return false
        }

        var record: AudioRecord? = null
        var writer: PcmWavWriter? = null
        return try {
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuffer * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            check(record.state == AudioRecord.STATE_INITIALIZED) {
                "Playback AudioRecord failed to initialize"
            }
            writer = PcmWavWriter(output, SAMPLE_RATE, 2)
            playbackOffsetUs = elapsedOffsetFromVideoStartUs()
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "Playback capture did not enter recording state"
            }

            val activeRecord = record
            val activeWriter = writer
            playbackRecord = activeRecord
            playbackWriter = activeWriter
            playbackThread = thread(name = "MxPlaybackCapture") {
                val buffer = ByteArray(minBuffer)
                while (running.get()) {
                    val count = try {
                        activeRecord.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    } catch (error: Exception) {
                        Log.w(TAG, "Playback AudioRecord read failed", error)
                        break
                    }
                    if (count > 0) {
                        try {
                            activeWriter.write(buffer, count)
                        } catch (error: Exception) {
                            Log.w(TAG, "Playback writer stopped", error)
                            break
                        }
                    } else if (count < 0) {
                        Log.w(TAG, "Playback capture read stopped with status $count")
                        break
                    }
                }
            }
            true
        } catch (error: Exception) {
            Log.w(TAG, "Playback capture unavailable: ${error.message}", error)
            runCatching { record?.release() }
            runCatching { writer?.close() }
            false
        }
    }

    private fun stopCapture(
        status: String? = null,
        stopProjection: Boolean = true
    ) {
        if (!stopRequested.compareAndSet(false, true)) return
        running.set(false)
        publishStatus("Finalizing recording…")
        thread(name = "MxCaptureFinalizer") {
            try {
                finalizeCapture(status, stopProjection)
            } catch (error: Exception) {
                Log.e(TAG, "Unexpected recording finalization failure", error)
                publishStatus("Finalization failed: ${error.message ?: "check saved source tracks"}")
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
        }
    }

    private fun finalizeCapture(
        status: String?,
        stopProjection: Boolean
    ) {
        // Stop first to unblock any blocking AudioRecord.read() calls.
        runCatching { micRecord?.stop() }
        runCatching { playbackRecord?.stop() }
        runCatching { micThread?.join(3_000) }
        runCatching { playbackThread?.join(3_000) }

        if (micThread?.isAlive == true || playbackThread?.isAlive == true) {
            Log.w(TAG, "A capture reader did not exit within the shutdown window")
        }
        runCatching { micRecord?.release() }
        runCatching { playbackRecord?.release() }
        // PcmWavWriter serializes writes and close, so the WAV header is finalized safely.
        runCatching { micWriter?.close() }
        runCatching { playbackWriter?.close() }

        val videoFile = activeSessionDirectory?.let { File(it, "screen_video.mp4") }
        runCatching { videoEncoder?.stop() }
            .onFailure { Log.e(TAG, "Could not finalize screen video", it) }
        videoEncoder = null

        val sessionForMux = activeSessionDirectory
        var muxFailed = false
        if (videoFile != null && videoFile.isFile && videoFile.length() > 1_024) {
            runCatching {
                WavToAacMuxer().muxSession(
                    videoFile = videoFile,
                    microphoneWav = sessionForMux?.let { File(it, "microphone.wav") },
                    playbackWav = sessionForMux?.let { File(it, "playback_allowed_by_android.wav") },
                    microphoneOffsetUs = microphoneOffsetUs,
                    playbackOffsetUs = playbackOffsetUs,
                    outputFile = File(sessionForMux!!, "screen_video_with_audio.mp4")
                )
            }.onFailure {
                muxFailed = true
                Log.e(TAG, "Could not create synchronized MP4; original tracks are preserved", it)
            }
        }

        val activeProjection = projection
        projectionCallback?.let { callback ->
            runCatching { activeProjection?.unregisterCallback(callback) }
        }
        if (stopProjection) runCatching { activeProjection?.stop() }

        micRecord = null
        playbackRecord = null
        micThread = null
        playbackThread = null
        micWriter = null
        playbackWriter = null
        projectionCallback = null
        projection = null

        val session = activeSessionDirectory
        val hasSavedTracks = session?.listFiles()
            ?.any {
                it.isFile && (
                    (it.extension.equals("wav", true) && it.length() > 44) ||
                        (it.extension.equals("mp4", true) && it.length() > 1_024)
                    )
            } == true
        if (hasSavedTracks) {
            val muxedFile = session?.let { File(it, "screen_video_with_audio.mp4") }
            val savedMessage = if (muxedFile?.isFile == true && muxedFile.length() > 1_024) {
                "Saved video with mixed audio: ${muxedFile.absolutePath}"
            } else if (muxFailed) {
                "Saved separate tracks; MP4 audio merge failed: ${session!!.absolutePath}"
            } else {
                "Saved separate recording tracks: ${session!!.absolutePath}"
            }
            publishStatus(savedMessage)
        } else if (status != null) {
            publishStatus(status)
        }
        activeSessionDirectory = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun elapsedOffsetFromVideoStartUs(): Long {
        val videoStart = videoEncoder?.startedAtElapsedRealtimeNanos ?: sessionClockStartNanos
        return ((SystemClock.elapsedRealtimeNanos() - videoStart).coerceAtLeast(0L)) / 1_000L
    }

    private fun publishStatus(status: String) {
        sendBroadcast(
            Intent(ACTION_STATUS)
                .setPackage(packageName)
                .putExtra(EXTRA_STATUS, status)
        )
    }

    override fun onDestroy() {
        if (projection != null || running.get()) {
            stopCapture("Audio test ended.")
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MxCallCapture recording",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("MxCallCapture is recording")
            .setContentText("Screen and audio capture is active")
            .setOngoing(true)
            .build()
}
