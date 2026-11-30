package com.mishad.mxcallcapture

import android.Manifest
import android.content.Intent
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MxCallCaptureScreen(
            onStart = { requestCapture() },
            onStop = { stopCapture() }
        ) }
    }

    private fun requestCapture() {
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

        requestPermissionsLauncher.launch(permissions)
    }

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val micGranted = result[Manifest.permission.RECORD_AUDIO] == true
            if (micGranted) {
                projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                val serviceIntent = Intent(this, AudioCaptureService::class.java).apply {
                    action = AudioCaptureService.ACTION_START
                    putExtra(AudioCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(AudioCaptureService.EXTRA_RESULT_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, serviceIntent)
            }
        }

    private fun stopCapture() {
        startService(Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_STOP
        })
    }
}

@Composable
private fun MxCallCaptureScreen(onStart: () -> Unit, onStop: () -> Unit) {
    var recording by remember { mutableStateOf(false) }
    MaterialTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(28.dp))
                Text("MxCallCapture", style = MaterialTheme.typography.headlineLarge)
                Text("MISHAD EDITION", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                Icon(Icons.Default.Mic, contentDescription = null,
                    modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    "Audio Engine • Proof of Concept",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    "This test records microphone audio and only those playback streams " +
                        "that Android and the source app allow to be captured. It cannot " +
                        "guarantee remote-call audio.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(
                    onClick = { recording = true; onStart() },
                    enabled = !recording,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Start audio test") }
                OutlinedButton(
                    onClick = { recording = false; onStop() },
                    enabled = recording,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Stop test")
                }
                Text(
                    "Recording is visible on this device. Tell the other participant " +
                        "and obtain their consent before recording a call.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.weight(1f))
                Text("Designed by MD MISHAD", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
