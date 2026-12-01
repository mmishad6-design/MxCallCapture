package com.mishad.mxcallcapture

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.mishad.mxcallcapture.capture.AudioCaptureService
import java.io.File

class MainActivity : ComponentActivity() {
    private val projectionManager by lazy {
        getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    private var captureStatus by mutableStateOf("Ready")
    private var recordingTracks by mutableStateOf<List<RecordingTrack>>(emptyList())
    private var playingPath by mutableStateOf<String?>(null)
    private var player: MediaPlayer? = null

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            captureStatus = intent?.getStringExtra(AudioCaptureService.EXTRA_STATUS)
                ?: captureStatus
            if (captureStatus.startsWith("Saved") ||
                captureStatus.contains("stopped", ignoreCase = true) ||
                captureStatus.contains("ended", ignoreCase = true)
            ) scanRecordings()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(
            this,
            statusReceiver,
            IntentFilter(AudioCaptureService.ACTION_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        scanRecordings()

        setContent {
            MxCallCaptureScreen(
                status = captureStatus,
                tracks = recordingTracks,
                playingPath = playingPath,
                onStart = { requestCapture() },
                onStop = { stopCapture() },
                onRefresh = { scanRecordings() },
                onPlay = { playTrack(it) },
                onStopPlayback = { stopPlayback() },
                onExport = { exportTrack(it) }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        scanRecordings()
    }

    private fun scanRecordings() {
        val root = File(
            getExternalFilesDir(null) ?: filesDir,
            "MxCallCapture/sessions"
        )
        recordingTracks = root.listFiles()
            ?.filter { it.isDirectory }
            ?.flatMap { session ->
                session.listFiles()
                    ?.filter {
                        it.isFile && (
                            (it.extension.equals("wav", true) && it.length() > 44) ||
                                (it.extension.equals("mp4", true) && it.length() > 1_024)
                            )
                    }
                    ?.map { RecordingTrack(session.name, it, it.lastModified()) }
                    ?: emptyList()
            }
            ?.sortedByDescending { it.modifiedAt }
            ?: emptyList()
    }

    private fun playTrack(track: RecordingTrack) {
        stopPlayback()
        if (track.file.extension.equals("mp4", true)) {
            try {
                val uri = FileProvider.getUriForFile(
                    this,
                    "$packageName.fileprovider",
                    track.file
                )
                startActivity(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "video/mp4")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                )
                captureStatus = "Opening saved screen video"
            } catch (error: Exception) {
                captureStatus = "Could not open video: ${error.message ?: "no video player found"}"
            }
            return
        }
        try {
            val newPlayer = MediaPlayer()
            newPlayer.setDataSource(track.file.absolutePath)
            newPlayer.setOnCompletionListener {
                if (player === it) {
                    it.release()
                    player = null
                    playingPath = null
                }
            }
            newPlayer.prepare()
            newPlayer.start()
            player = newPlayer
            playingPath = track.file.absolutePath
            captureStatus = "Playing: ${track.title}"
        } catch (error: Exception) {
            runCatching { player?.release() }
            player = null
            playingPath = null
            captureStatus = "Playback failed: ${error.message ?: "unknown error"}"
        }
    }

    private fun stopPlayback() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        playingPath = null
    }

    private fun exportTrack(track: RecordingTrack) {
        var destination: android.net.Uri? = null
        val isVideo = track.file.extension.equals("mp4", true)
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val relativePath = if (isVideo) "Movies/MxCallCapture" else "Music/MxCallCapture"
        val mimeType = if (isVideo) "video/mp4" else "audio/wav"
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "MxCallCapture_${track.sessionName}_${track.file.name}")
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            destination = contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Android could not create the export file")

            contentResolver.openOutputStream(destination!!)?.use { output ->
                track.file.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IllegalStateException("Could not open the export destination")

            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.update(
                    destination!!,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null
                )
            }
            captureStatus = "Exported to $relativePath"
        } catch (error: Exception) {
            destination?.let { runCatching { contentResolver.delete(it, null, null) } }
            captureStatus = "Export failed: ${error.message ?: "unknown error"}"
        }
    }

    private fun requestCapture() {
        captureStatus = "Requesting permissions…"
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
        requestPermissionsLauncher.launch(permissions)
    }

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.RECORD_AUDIO] == true) {
                captureStatus = "Waiting for screen-capture approval…"
                projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
            } else {
                captureStatus = "Microphone permission is required."
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                captureStatus = "Starting capture…"
                val serviceIntent = Intent(this, AudioCaptureService::class.java).apply {
                    action = AudioCaptureService.ACTION_START
                    putExtra(AudioCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(AudioCaptureService.EXTRA_RESULT_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, serviceIntent)
            } else {
                captureStatus = "Screen-capture permission was not granted."
            }
        }

    private fun stopCapture() {
        captureStatus = "Stopping capture…"
        startService(Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_STOP
        })
    }

    override fun onDestroy() {
        stopPlayback()
        runCatching { unregisterReceiver(statusReceiver) }
        super.onDestroy()
    }
}

@Composable
private fun MxCallCaptureScreen(
    status: String,
    tracks: List<RecordingTrack>,
    playingPath: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onPlay: (RecordingTrack) -> Unit,
    onStopPlayback: () -> Unit,
    onExport: (RecordingTrack) -> Unit
) {
    val isRecording = status.startsWith("Recording")
    val isBusy = status == "Requesting permissions…" ||
        status == "Waiting for screen-capture approval…" ||
        status == "Starting capture…" ||
        status == "Stopping capture…" ||
        status == "Finalizing recording…"

    MaterialTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("MxCallCapture", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "MISHAD EDITION",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Screen + Audio Capture • Prototype", style = MaterialTheme.typography.titleMedium)
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = onStart, enabled = !isRecording && !isBusy) {
                        Text("Start")
                    }
                    OutlinedButton(onClick = onStop, enabled = isRecording) {
                        Text("Stop")
                    }
                }
                Text(
                    "Captures microphone audio and only playback streams Android and the source app permit. Remote-call audio is not guaranteed. Get the other participant's consent first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    RecordingLibrary(
                        tracks = tracks,
                        status = "Audio: Music/MxCallCapture • Video: Movies/MxCallCapture",
                        playingPath = playingPath,
                        onRefresh = onRefresh,
                        onPlay = onPlay,
                        onStop = onStopPlayback,
                        onExport = onExport
                    )
                }
                Text("Designed by MD MISHAD", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
