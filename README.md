# MxCallCapture

**MISHAD EDITION** — Android-native call and screen capture research project.

Developer: **MD MISHAD**  
Application ID: `com.mishad.mxcallcapture`  
Primary language: Kotlin

## Current milestone: Screen video + separate audio tracks

When Android grants MediaProjection access, the prototype attempts to save:

- `screen_video.mp4` — H.264 screen video encoded with MediaCodec and muxed into an MP4 container.
- `microphone.wav` — microphone input.
- `playback_allowed_by_android.wav` — eligible playback usages that the source app allows to be captured.

**Important:** The MP4 currently contains video only. Audio remains in separate WAV files. AAC encoding, combining the audio tracks, and accurate audio/video timestamp synchronization are still pending. This is not yet a finished call recorder.

It does **not** guarantee remote-call audio. Android playback capture is limited to eligible playback usages and is subject to the source app's capture policy and manifest settings. Communication audio is not an eligible usage for this API. This project does not bypass Android or app-level restrictions.

## Where recordings are saved

The app first saves each session in its app-specific external files directory:

`Android/data/com.mishad.mxcallcapture/files/MxCallCapture/sessions/<session-id>/`

If external app storage is unavailable, Android's internal app files directory is used instead.

The app includes a **Saved recordings** library. It scans completed session folders, lists WAV and MP4 tracks, plays WAV audio inside the app, and opens MP4 video in an installed video player. Use the export icon to copy files into shared device storage:

- Audio: `Music/MxCallCapture/`
- Video: `Movies/MxCallCapture/`

Exported files can then be found through the phone's Files app, Gallery, or a media player. Android 11+ restricts direct browsing of many `Android/data` folders, so exporting is the recommended way to access recordings outside the app.

Recordings remain local. This prototype does not upload them.

## Build and test

Open the project in Android Studio with JDK 17 and Android SDK 36, allow Gradle sync, then run the `app` configuration on a physical Android 10+ device.

1. Start the app and tap **Start**.
2. Grant microphone permission.
3. Accept Android's screen-capture prompt.
4. Speak into the microphone and play ordinary media audio.
5. Tap **Stop**. The video encoder is finalized and WAV headers are patched.
6. Open **Saved recordings**. Play WAV tracks in-app, open MP4 video, or export tracks to shared storage.

Test ordinary media playback first. Then, with the other participant informed and consenting, test supported call scenarios on speakerphone. A silent playback track does not prove that the call can be recorded; many calling apps use restricted communication audio.

## Engineering status

- [x] Kotlin + Compose starter project
- [x] Separate microphone and permitted-playback WAV tracks
- [x] Foreground-service type handling for Android 14+
- [x] MediaProjection stop callback and cleanup
- [x] In-app saved-recording library
- [x] WAV playback and WAV/MP4 export
- [x] H.264 screen-video encoder using MediaProjection + MediaCodec + MediaMuxer
- [x] Secure FileProvider for opening saved MP4 files
- [x] Safer capture-reader shutdown and WAV finalization
- [ ] Compile and physical-device validation of video and recording library
- [ ] AAC audio encoding and synchronized MP4 muxing
- [ ] Audio routing diagnostics and capture-source reporting
- [ ] WhatsApp/Messenger and Motorola Edge 60 Pro testing

## Privacy

Recording is visibly indicated on the device. Tell the other call participant and obtain their consent before recording. The app does not hide its recording activity or bypass Android capture policies.
