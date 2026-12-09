# Hooky Android

A standalone Android video studio written in Kotlin and Jetpack Compose.

Import a local video and its SRT/WebVTT subtitles, then find moments with Gemini or create clips manually. Analysis uses timed subtitle text; the video and audio stay on the device. Review suggested ranges against the local video, trim with precise timecodes, position a portrait crop or fit the original frame, and edit timed captions. The portrait preview and exported video share their crop and caption effects.

Save drafts, render a ten-second preview, or queue selected clips as 1080×1920 H.264/AAC MP4s. Exports run serially; canceling or failing one cut does not cancel later cuts. Finished videos can be played or shared from Exports and are published to Movies/Hooky on Android 10 and later.

## Setup

Add your Gemini key in Settings. It is encrypted with Android Keystore and is never bundled in the app. Finding moments sends imported subtitle text, source timecodes, video title/duration and your focus to Gemini. Analysis requires subtitles and does not upload media. Existing drafts remain available if analysis fails. The model can be changed in Settings if the current model is unavailable; no model is switched silently.

YouTube downloading and direct Instagram publishing are unavailable on Android. Import a video already stored on the device. Source files remain at their Android content URI and must remain available to resume editing or export. Subtitle files must be UTF-8 SRT or WebVTT, at most 8 MiB and 20,000 cues; a clip supports at most 200 cues.

## Build and checks

Requires JDK 17, Android SDK Platform 35, and Build Tools 35.0.0. Set ANDROID_HOME or local.properties for your local SDK. Accept the SDK licenses locally before installing packages.

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Use `./gradlew` on Linux/macOS. Gradle builds the Kotlin app and runs the JVM tests; CI assembles the debug APK and runs the same tests.

Run `:app:connectedDebugAndroidTest` on a disposable test device. For an emulator with existing projects and keys, install the app and test APK using `adb -s <serial> install -r` and invoke Android instrumentation directly, preserving app data instead of letting a test runner uninstall the app. Storage regressions use isolated test databases/preferences.

## Platform boundary

Kotlin owns clip/project validation, subtitle parsing and structured Gemini analysis. Android APIs provide file grants, playback, Room persistence, Keystore storage, Media3 effects/export, WorkManager, notifications and sharing.

Media bytes are never stored in Room. Schema migrations preserve projects and export history. Caption analysis cannot assess visual action, delivery or transcription accuracy; review suggestions locally before exporting. AI analysis requires provider availability; export speed and codec support depend on the device. Previewing and rendering on the desktop Android emulator can be slow.
