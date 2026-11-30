package com.mishad.mxcallcapture

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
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
import com.mishad.mxcallcapture.capture.AudioCaptureService

class MainActivity : ComponentActivity() {
    private val projectionManager by lazy {
        getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    private var captureStatus by mutableStateOf("Ready")

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            captureStatus = intent?.getStringExtra(AudioCaptureService.EXTRA_STATUS)
                ?: captureStatus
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

        setContent {
            MxCallCaptureScreen(
                status = captureStatus,
                onStart = { requestCapture() },
                onStop = { stopCapture() }
            )
        }
    }

    private fun requestCapture() {
        captureStatus = "Requesting permissions…"
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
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
                captureStatus = "Starting audio test…"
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
        captureStatus = "Stopping audio test…"
        startService(Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_STOP
        })
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(statusReceiver) }
        super.onDestroy()
    }
}

@Composable
private fun MxCallCaptureScreen(
    status: String,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val isRecording = status == "Recording"
    val isBusy = status == "Requesting permissions…" ||
        status == "Waiting for screen-capture approval…" ||
        status == "Starting audio test…" ||
        status == "Stopping audio test…"

    MaterialTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(28.dp))
                Text("MxCallCapture", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "MISHAD EDITION",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text("Audio Engine • Proof of Concept", style = MaterialTheme.typography.titleMedium)
                Text(
                    "This test records microphone audio and only playback streams that Android " +
                        "and the source app permit. It cannot guarantee remote-call audio.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    status,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (status == "Recording") MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondary
                )
                Button(
                    onClick = onStart,
                    enabled = !isRecording && !isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Start audio test") }
                OutlinedButton(
                    onClick = onStop,
                    enabled = isRecording,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Stop test")
                }
                Text(
                    "Recording is visible on this device. Tell the other participant and obtain " +
                        "their consent before recording a call.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.weight(1f))
                Text("Designed by MD MISHAD", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
