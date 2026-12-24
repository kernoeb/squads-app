# Optional Teams calling

The normal Gradle invocation omits `:calling`. Existing release tasks and output paths stay the same. Pass `-PwithCalling` to enable two product flavors:

```sh
./gradlew -PwithCalling :app:assembleStandardReleaseDev :app:assembleCallingReleaseDev
./gradlew -PwithCalling :app:testStandardDebugUnitTest :app:testCallingDebugUnitTest :calling:testDebugUnitTest
```

Both `releaseDev` APKs use R8 and resource shrinking. They share `com.squads.app.dev`, so installing one replaces the other if signatures match. Use a separate device or profile for tests. The default production package is separate.

`app/src/standard` supplies empty call hooks. `app/src/calling` connects the app's account, transport, chat and calendar to the library through `CallHost`. The library owns signaling, media, call UI, notifications, services, permissions and WebRTC keep rules. The app owns the Trouter connection. Background incoming calls require background notifications to be enabled.

## Device checks

1. In Standard, verify the absence of call controls, microphone and camera permissions. Check ordinary messages, presence and push notifications.
2. In Calling, open a one-to-one chat. Deny microphone access, then grant it and make an audio call. Check mute, speaker and hang-up on both devices.
3. Start a video call, toggle the camera, switch audio routes and send a screen share from the desktop client. Verify rotation and zoom on Android.
4. Join a Teams meeting from Calendar. Check the lobby, participant list and hang-up.
5. Receive a call in the foreground and with the phone locked. Test decline, answer and notification cleanup. Check logout and tenant switching during a call.
