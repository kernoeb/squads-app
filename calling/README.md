# Optional Teams calling

The normal Gradle invocation omits `:calling`. Existing release tasks and output paths stay the same. Pass `-PwithCalling` to enable two product flavors:

```sh
./gradlew -PwithCalling :app:assembleStandardReleaseDev :app:assembleCallingReleaseDev
./gradlew -PwithCalling :app:testStandardDebugUnitTest :app:testCallingDebugUnitTest :calling:testDebugUnitTest
```

Both `releaseDev` APKs use R8 and resource shrinking. They share `com.squads.app.dev`, so installing one replaces the other if signatures match. Use a separate device or profile for tests. The default production package is separate.

Add `-Parm64Only` for ARM64-only test builds. Omit it for universal APKs.

The calling flavor uses Jetpack Core-Telecom for system call controls and audio endpoints. Grant microphone access before testing headset answer. If microphone permission is missing, the notification opens the app to request it. Background calls also require notifications and background push.

## Recovery checks

- Switch Wi-Fi to mobile data while sending a chat message. After the default route validates and stays stable for 750 ms, check Trouter registration and subsequent delivery. Repeat with a brief DNS outage.
- Repeat during a meeting. Check whether media resumes directly or through a new ICE offer. A sustained disconnect allows one restart per outage if the original offer, signaling link and registered callback address are available. Incoming answer-only sessions do not have a local offer to restart.
- Pause a desktop presentation on a static slide. A share with no new packets should not cause repeated subscriptions. A subscribed camera with unchanged frame counters for 12 seconds should be retried, with a 30-second cooldown.
- Mute in the app, then mute and unmute from the headset. The app mute must remain in effect. End a call while offline and confirm local capture stops without waiting for a server response.

`app/src/standard` supplies empty call hooks. `app/src/calling` connects the app's account, transport, chat and calendar to the library through `CallHost`. The library owns signaling, media, call UI, notifications, services, permissions and WebRTC keep rules. The app owns the Trouter connection. Background incoming calls require background notifications to be enabled.

## Device checks

1. In Standard, verify the absence of call controls, microphone and camera permissions. Check ordinary messages, presence and push notifications.
2. In Calling, open a one-to-one chat. Deny microphone access, then grant it and make an audio call. Check mute, speaker and hang-up on both devices.
3. Start a video call, toggle the camera, switch audio routes and send a screen share from the desktop client. Verify rotation and zoom on Android.
4. Join a Teams meeting from Calendar. Check the lobby, participant list and hang-up.
5. Receive a call in the foreground and with the phone locked. Test decline, answer and notification cleanup. Check logout and tenant switching during a call.

## Picture-in-picture, notification and network checks

- With a full-screen video call open, press Home. On devices allowing PiP, check that a presentation takes priority over a remote camera and then the local camera. Return to full screen. Audio-only calls and the minimized in-app banner should stay out of PiP.
- Expand the ongoing call notification. Check mute/unmute, speaker/earpiece where available, and hang-up. Confirm the controls reflect changes from the call screen and that an old notification cannot control a new session.
- Limit the uplink and inspect `Camera output profile` in logcat. The output ceilings are 720p30, 480p20 and 240p12. Two consecutive degraded samples lower the ceiling; four stable improvement samples raise it one level. WebRTC may send less. Check that audio remains usable.
- Leave background push enabled on a quiet connection. Check message delivery after 10 minutes, during Doze, and after a network switch. Compare wakeups and delivery latency against the previous build before drawing conclusions about battery life.

## H.264 decoder checks

- Join a meeting with a desktop camera already streaming. Compare `AVC output: HW` / `SW` with `AndroidVideoDecoder: initDecodeInternal name` and rendered frame counts. On hardware with a 96×96 minimum, a 140×78 preview should use software. A supported keyframe (for example 424×236) should restore hardware. A stream starting at a supported size can go straight to HW.
- Repeat with a desktop presentation, PiP and camera toggles. The stats pill summarizes AVC decoders that have produced a frame (`HW+SW` for mixed streams). A driver failure allows another hardware attempt on a keyframe after 15 seconds. Other codec families use the default WebRTC factory.
- When upgrading stream-webrtc verify `org.webrtc.PlatformDecoderAccess` against the package-private platform software factory and retest on a device.
