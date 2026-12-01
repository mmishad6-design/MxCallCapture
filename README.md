# MxCallCapture

**MISHAD EDITION** — Android-native call and screen capture research project.

Developer: **MD MISHAD**  
Application ID: `com.mishad.mxcallcapture`  
Primary language: Kotlin

## Current milestone: Separate capture tracks + AAC MP4 muxing prototype

The prototype attempts to save these files per recording session:

- `microphone.wav` — microphone input, PCM16 mono at 48 kHz.
- `playback_allowed_by_android.wav` — eligible playback usages Android and the source app permit, PCM16 stereo at 48 kHz.
- `screen_video.mp4` — H.264 screen video.
- `screen_video_with_audio.mp4` — generated after stopping: the available WAV tracks are mixed to stereo AAC and muxed with the H.264 video.

The original WAV files and video-only MP4 are preserved. If AAC encoding or muxing fails, those separate files remain available for recovery and diagnostics.

The mix currently duplicates mono microphone audio to stereo and combines it with stereo playback using conservative gains to reduce clipping. Audio start offsets are measured against the screen-capture start clock and leading silence is retained in the mixed track to reduce start-time drift. This is an initial synchronization implementation and still requires real-device A/V sync testing.

**Remote-call audio is not guaranteed.** Android playback capture is limited to eligible playback usages and is subject to the source app's capture policy and manifest settings. Communication audio is not an eligible usage for this API. This project does not bypass Android or app-level restrictions.

## Where recordings are saved

The app first saves each session in its app-specific external files directory:

`Android/data/com.mishad.mxcallcapture/files/MxCallCapture/sessions/<session-id>/`

If external app storage is unavailable, Android's internal app files directory is used instead.

The **Saved recordings** library scans WAV and MP4 files, plays WAV audio inside the app, and opens MP4 video in an installed video player. Use the export icon to copy files into shared device storage:

- Audio: `Music/MxCallCapture/`
- Video: `Movies/MxCallCapture/`

Exported files can then be found through the phone's Files app, Gallery, or a media player. Android 11+ restricts direct browsing of many `Android/data` folders, so exporting is the recommended way to access recordings outside the app.

Recordings remain local. This prototype does not upload them.

## Build and test

Open the project in Android Studio with JDK 17 and Android SDK 36, allow Gradle sync, then run the `app` configuration on a physical Android 10+ device.

1. Start the app and accept Android's screen-capture prompt.
2. Grant microphone permission.
3. Record a short test with ordinary media playback and microphone speech.
4. Tap **Stop** and wait for the final MP4 mux step.
5. Open **Saved recordings**. The final combined file is `screen_video_with_audio.mp4`; original source tracks remain listed too.
6. Export audio to `Music/MxCallCapture` or video to `Movies/MxCallCapture`.

Test ordinary media playback first. Then, with the other participant informed and consenting, test supported call scenarios on speakerphone. A silent playback track does not prove that the call can be recorded; many calling apps use restricted communication audio.

## Engineering status

- [x] Kotlin + Compose starter project
- [x] Separate microphone and permitted-playback WAV tracks
- [x] Foreground-service type handling for Android 14+
- [x] MediaProjection screen capture with H.264 encoding
- [x] In-app saved-recording library, WAV playback and media export
- [x] PCM WAV parsing and stereo mixing
- [x] AAC-LC encoding with MediaCodec
- [x] MP4 audio/video muxing with MediaExtractor + MediaMuxer
- [x] Per-source audio start-offset capture and normalized video PTS
- [ ] Fresh CI build of this AAC/muxing milestone
- [ ] Physical-device A/V sync, long-recording and codec compatibility tests
- [ ] Audio routing diagnostics and capture-source reporting
- [ ] WhatsApp/Messenger and Motorola Edge 60 Pro Android 17 testing

## Privacy

Recording is visibly indicated on the device. Tell the other call participant and obtain their consent before recording. The app does not hide its recording activity or bypass Android capture policies.
