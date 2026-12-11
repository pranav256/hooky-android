# Hooky Android

A standalone Android video studio written in Kotlin and Jetpack Compose.

Choose a local video, or paste a public YouTube/direct HTTPS video link and tap **Make clips**. Hooky prepares missing captions from audio, scans overlapping transcript sections, ranks non-overlapping moments across the full source, checks two preview images per chosen clip for framing, and queues exports. Existing captions and completed analysis stages are reused when retrying. A focus prompt and subtitle file are optional under Advanced options.

Review suggested ranges against the local video, trim with precise timecodes, position a portrait crop or fit the original frame, and edit timed captions. The portrait preview and exported video share their crop and caption effects. Tablets use a navigation rail; phones use bottom navigation.

Save drafts, render a ten-second preview, or queue selected clips as 1080×1920 H.264/AAC MP4s. Exports run serially; canceling or failing one cut does not cancel later cuts. Finished videos can be played or shared from Exports and are published to Movies/Hooky on Android 10 and later.

## Setup

Add your Gemini key in Settings. It is encrypted with Android Keystore and is never bundled in the app. Gemini receives caption text, source timecodes, metadata, an optional selection preference, and two JPEG previews per selected clip. When captions are missing, Hooky sends five-minute audio segments to generate timed captions. The original video is not uploaded. Requests use the configured model and the key's usage limits; no model is switched silently. AI captions and selections may be inaccurate. Existing drafts and exports remain available when analysis fails.

Public YouTube and direct HTTPS links download into app-private source storage. Available provider subtitles are reused where supported. YouTube availability depends on upstream extraction; restricted or unsupported links may require a local import. Downloads are capped at 8 GB. Direct Instagram publishing is unavailable; share the exported MP4 instead. Local source files retain their Android content URI and must remain available. Optional subtitle files must be UTF-8 SRT or WebVTT, at most 8 MiB and 20,000 cues; a clip supports at most 200 cues.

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

Media bytes are never stored in Room. Schema migrations preserve projects and export history. Caption selection grounds ranges and text; sampled images inform a static crop, not a full audiovisual review or speaker tracking. Review results locally. AI analysis requires provider availability; export speed and codec support depend on the device. The requested 1080×1920 H.264 bitrate is 12 Mbps and AAC is 192 kbps; encoding cannot recover detail absent from the source. Speed improvements and new workflow quality need measurement on a physical device.

YouTube extraction uses NewPipeExtractor v0.27.1 (GPL-3.0). Hooky's existing MIT notice covers its original source; it does not replace dependency licenses. A combined app distribution must satisfy the extractor's GPL terms, including corresponding source and notices. This development build is not a public release. See the bundled third-party notices and upstream source at https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1.
