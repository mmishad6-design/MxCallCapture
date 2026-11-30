# MxCallCapture

**MISHAD EDITION** — Android-native call and screen capture research project.

Developer: **MD MISHAD**  
Application ID: `com.mishad.mxcallcapture`  
Primary language: Kotlin

## Current milestone: Audio Engine PoC

This first scaffold is an audio diagnostic prototype. It attempts to save two separate WAV tracks:

- `microphone.wav` — microphone input.
- `playback_allowed_by_android.wav` — playback streams that Android and the source app permit to be captured.

It does **not** currently record video, mix tracks, or guarantee remote-call audio. Android's playback-capture API excludes communication audio usages and can be further restricted by the source app/device. This project does not bypass those platform protections.

## Build

Open the project in Android Studio (JDK 17; Android SDK 36), allow Gradle sync, then run the `app` configuration on a physical Android 10+ device.

The prototype requests microphone permission and the system MediaProjection confirmation. Keep the app visible when starting the test. Android may also require notification permission for the foreground-service notification.

## Test procedure

1. Start the app and tap **Start audio test**.
2. Accept Android's screen-capture prompt.
3. Play ordinary media audio and speak into the microphone.
4. Stop the test.
5. Find the session under the app-specific external files directory:
   `Android/data/com.mishad.mxcallcapture/files/MxCallCapture/sessions/`

Test a normal media playback session first. Then, with the other participant informed and consenting, test supported call scenarios on speakerphone. Do not assume a silent playback WAV means the call is recordable.

## Next engineering tasks

- Add a real capture-state model and UI feedback from the service.
- Validate API 29–36 behavior and foreground-service requirements.
- Add screen video capture using MediaProjection + MediaCodec + MediaMuxer.
- Add per-device diagnostics, audio level meters, routing checks and safe fallbacks.
- Implement synchronized track muxing only after source behavior is understood.

## Privacy

Recording must be visible to the device user. Inform other call participants and obtain their consent before recording. The app does not send recordings to a server.
