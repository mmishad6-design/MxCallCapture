package com.mishad.mxcallcapture.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Audio-only diagnostic PoC. Playback capture is limited by Android policy and
 * the source app's capture policy. It is not a call-audio bypass.
 */
class AudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.mishad.mxcallcapture.START"
        const val ACTION_STOP = "com.mishad.mxcallcapture.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "mx_capture_status"
        private const val NOTIFICATION_ID = 4101
        private const val TAG = "MxAudioEngine"
        private const val SAMPLE_RATE = 48_000
    }

    private val running = AtomicBoolean(false)
    private var projection: MediaProjection? = null
    private var micRecord: AudioRecord? = null
    private var playbackRecord: AudioRecord? = null
    private var micThread: Thread? = null
    private var playbackThread: Thread? = null
    private var micWriter: PcmWavWriter? = null
    private var playbackWriter: PcmWavWriter? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopCapture()
            ACTION_START -> {
                startForeground(NOTIFICATION_ID, buildNotification())
                startCapture(intent)
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (running.get()) return
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        } ?: run {
            stopSelf()
            return
        }

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        val sessionDir = File(getExternalFilesDir(null), "MxCallCapture/sessions/${System.currentTimeMillis()}")
        if (!sessionDir.mkdirs() && !sessionDir.isDirectory) {
            Log.e(TAG, "Could not create session directory")
            stopSelf()
            return
        }

        running.set(true)
        startMicrophone(File(sessionDir, "microphone.wav"))
        startPlaybackCapture(File(sessionDir, "playback_allowed_by_android.wav"))
        Log.i(TAG, "Audio test started: ${sessionDir.absolutePath}")
    }

    private fun startMicrophone(output: File) {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            Log.e(TAG, "Invalid microphone buffer size: $minBuffer")
            return
        }
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuffer * 2
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "Microphone AudioRecord failed to initialize")
            record.release()
            return
        }
        micRecord = record
        micWriter = PcmWavWriter(output, SAMPLE_RATE, 1)
        record.startRecording()
        micThread = thread(name = "MxMicCapture") {
            val buffer = ByteArray(minBuffer)
            while (running.get()) {
                val count = record.read(buffer, 0, buffer.size)
                if (count > 0) micWriter?.write(buffer, count)
            }
        }
    }

    private fun startPlaybackCapture(output: File) {
        if (Build.VERSION.SDK_INT < 29) return
        val mp = projection ?: return
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            Log.e(TAG, "Invalid playback buffer size: $minBuffer")
            return
        }

        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuffer * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "Playback capture not initialized on this device/session")
                record.release()
                return
            }
            playbackRecord = record
            playbackWriter = PcmWavWriter(output, SAMPLE_RATE, 2)
            record.startRecording()
            playbackThread = thread(name = "MxPlaybackCapture") {
                val buffer = ByteArray(minBuffer)
                while (running.get()) {
                    val count = record.read(buffer, 0, buffer.size)
                    if (count > 0) playbackWriter?.write(buffer, count)
                    else if (count < 0) Log.w(TAG, "Playback capture read status: $count")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Playback capture unavailable: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun stopCapture() {
        if (!running.getAndSet(false)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        runCatching { micRecord?.stop() }
        runCatching { playbackRecord?.stop() }
        runCatching { micThread?.join(800) }
        runCatching { playbackThread?.join(800) }
        runCatching { micRecord?.release() }
        runCatching { playbackRecord?.release() }
        runCatching { micWriter?.close() }
        runCatching { playbackWriter?.close() }
        runCatching { projection?.stop() }
        micRecord = null
        playbackRecord = null
        micWriter = null
        playbackWriter = null
        projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "MxCallCapture recording", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("MxCallCapture is recording")
            .setContentText("Audio diagnostic is active")
            .setOngoing(true)
            .build()
}
