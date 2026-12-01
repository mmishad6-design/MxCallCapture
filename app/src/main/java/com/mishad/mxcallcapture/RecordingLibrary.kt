package com.mishad.mxcallcapture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecordingTrack(
    val sessionName: String,
    val file: File,
    val modifiedAt: Long
) {
    val title: String
        get() = when (file.name) {
            "microphone.wav" -> "Microphone audio (WAV)"
            "playback_allowed_by_android.wav" -> "Permitted playback audio (WAV)"
            "screen_video.mp4" -> "Screen video (video only)"
            "screen_video_with_audio.mp4" -> "Screen recording (video + mixed audio)"
            else -> file.name
        }
}

@Composable
fun RecordingLibrary(
    tracks: List<RecordingTrack>,
    status: String,
    playingPath: String?,
    onRefresh: () -> Unit,
    onPlay: (RecordingTrack) -> Unit,
    onStop: () -> Unit,
    onExport: (RecordingTrack) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Saved recordings", style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh recordings")
            }
        }
        Text(
            "Recordings stay on this device. Export audio to Music/MxCallCapture or screen video to Movies/MxCallCapture.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (tracks.isEmpty()) {
            Card(colors = CardDefaults.cardColors()) {
                Text(
                    "No recordings yet. Start a capture and stop it to save the session.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tracks, key = { it.file.absolutePath }) { track ->
                    Card {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(track.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${formatSessionDate(track.sessionName, track.modifiedAt)} • ${formatBytes(track.file.length())}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                IconButton(onClick = {
                                    if (playingPath == track.file.absolutePath) onStop()
                                    else onPlay(track)
                                }) {
                                    Icon(
                                        if (playingPath == track.file.absolutePath) Icons.Default.Stop
                                        else Icons.Default.PlayArrow,
                                        contentDescription = if (playingPath == track.file.absolutePath) "Stop playback" else "Play recording"
                                    )
                                }
                                IconButton(onClick = { onExport(track) }) {
                                    Icon(Icons.Default.FileDownload, contentDescription = "Export recording")
                                }
                            }
                        }
                    }
                }
            }
        }
        Text(status, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    return String.format("%.1f MB", kb / 1024.0)
}

private fun formatSessionDate(sessionName: String, fallback: Long): String {
    val timestamp = sessionName.toLongOrNull() ?: fallback
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
}
