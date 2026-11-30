# MxCallCapture

**MISHAD EDITION** — Android-native call and screen capture research project.

Developer: **MD MISHAD**  
Application ID: `com.mishad.mxcallcapture`  
Primary language: Kotlin

## Current milestone: Audio Engine PoC

The current prototype saves two separate WAV tracks when Android permits:

- `microphone.wav` — microphone input.
- `playback_allowed_by_android.wav` — eligible playback usages that the source app allows to be captured.

It does **not** record video, mix tracks, or guarantee remote-call audio. Android playback capture is limited to eligible playback usages and is subject to the source app's capture policy and manifest settings. Communication audio is not an eligible usage for this API. This project does not bypass Android or app-level restrictions.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 36, allow Gradle sync, then run the `app` configuration on a physical Android 10+ device.

The app requests microphone permission and the system MediaProjection confirmation. Start the test while the app is visible. On Android 14+, the capture service declares and starts with the required media-projection and microphone foreground-service types.

## Test procedure

1. Start the app and tap **Start audio test**.
2. Grant microphone permission.
3. Accept Android's screen-capture prompt.
4. Play ordinary media audio and speak into the microphone.
5. Stop the test.
6. Find the session under the app-specific external files directory:
   `Android/data/com.mishad.mxcallcapture/files/MxCallCapture/sessions/`

Test ordinary media playback first. Then, with the other participant informed and consenting, test supported call scenarios on speakerphone. A silent playback track does not prove that the call can be recorded; many calling apps use restricted communication audio.

## Current engineering status

- [x] Kotlin + Compose starter project
- [x] Separate microphone and permitted-playback WAV tracks
- [x] Foreground-service type handling for Android 14+
- [x] MediaProjection stop callback and cleanup
- [x] UI status feedback for permission, recording and stop states
- [ ] Compile and device validation
- [ ] Video capture with MediaProjection + MediaCodec + MediaMuxer
- [ ] Audio routing diagnostics and synchronized audio/video muxing

## Privacy

Recording is visibly indicated on the device. Inform other call participants and obtain their consent before recording. Recordings stay in app-specific local storage; this prototype does not upload them.
