# Pivocut Android

A standalone Android video studio written in Kotlin and Jetpack Compose.

[Android releases, source and SHA-256](https://github.com/pranav256/pivocut-android/releases)

Existing releases keep their original Hooky APK names. Future Pivocut releases use `Pivocut-<version>.apk`.

On Android 6.0 or newer, open the APK and follow the installation prompts. If Android asks, allow installation from the browser or file manager you used. The signed app (`dev.hooky.android.studio`) installs alongside development builds (`dev.hooky.android`). Each has its own projects and settings. Keep your development build installed to access its data. Pivocut keeps these application IDs and the existing database, settings and queued work so a build signed with the same key can update the corresponding Hooky installation in place.

Choose a local video, or paste a public YouTube/direct HTTPS video link and tap **Make clips**. Pivocut prepares missing captions from audio, scans overlapping transcript sections, ranks non-overlapping moments across the full source, and queues exports. New clips start centered. Previously saved crops are reused when valid. Existing captions and completed analysis stages are reused when retrying. A focus prompt and subtitle file are optional under Advanced options.

Review suggested ranges against the local video, trim with precise timecodes, position a portrait crop or fit the original frame, and edit timed captions. The portrait preview and exported video share their crop and caption effects. Tablets use a navigation rail; phones use bottom navigation.

In the caption editor, **Save SRT** saves the current corrected captions through Android's file picker. Captions are trimmed to the current cut and timed from zero, with gaps and Unicode preserved. It works offline and does not render a video. Subtitle styling stays in the MP4. Cancelling the picker leaves the draft unchanged.

Save drafts, render a ten-second preview, or queue selected clips as 1080×1920 H.264/AAC MP4s. Exports run serially; canceling or failing one cut does not cancel later cuts. Finished videos can be played or shared from Exports and are published to Movies/Pivocut on Android 10 and later. Existing Movies/Hooky videos and shared file URIs remain available in their original locations.

## Setup

For cloud analysis, add your Gemini key in Settings. It is encrypted with Android Keystore and is never bundled in the app. Gemini receives caption text, source timecodes, the title, duration and an optional selection preference. With the English model installed, Pivocut transcribes missing captions on the device. Otherwise, if you have a key and no subtitles, Pivocut sends up to five minutes of audio at a time. After a temporary failure it can retry in 30-second sections. The original video is not uploaded. Requests use the configured model and the key's usage limits; a backup model is used only if you configure one. AI captions and selections may be inaccurate. Existing drafts and exports remain available when analysis fails.

Public YouTube and direct HTTPS links download into app-private source storage. Available provider subtitles are reused where supported. YouTube availability depends on upstream extraction; restricted or unsupported links may require a local import. Downloads are capped at 8 GB. Direct Instagram publishing is unavailable; share the exported MP4 instead. Local source files retain their Android content URI and must remain available. Optional subtitle files must be UTF-8 SRT or WebVTT, at most 8 MiB and 20,000 cues; a clip supports at most 200 cues.

### Working without Gemini

Import SRT or VTT in Advanced options, or download the optional English speech model in Settings before going offline (41 MB download, allow 120 MB free). Once installed, the English model handles missing captions even if a Gemini key is saved. Gemini can still select clips from text. Without a key or when selection hits a rate limit, Pivocut selects clips locally. For other languages use matching subtitles. Links still need a connection. Local selection uses timing, questions, pauses and focus words. Check the default centered crop and captions before sharing. Identical video edits render once, even if their covers differ.

## Build and checks

Requires JDK 17, Android SDK Platform 35, and Build Tools 35.0.0. Set ANDROID_HOME or local.properties for your local SDK. Accept the SDK licenses locally before installing packages.

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Use `./gradlew` on Linux/macOS. Gradle builds the Kotlin app and runs the JVM tests; CI assembles the debug APK and runs the same tests.

To build the release from source, check out the release tag and run `./gradlew :app:assembleRelease`. The unsigned APK is in `app/build/outputs/apk/release/`. Sign your own builds with your own Android signing key.

Run `:app:connectedDebugAndroidTest` on a disposable test device. For an emulator with existing projects and keys, install the app and test APK using `adb -s <serial> install -r` and invoke Android instrumentation directly, preserving app data instead of letting a test runner uninstall the app. Storage regressions use isolated test databases/preferences.

## Platform boundary

Kotlin owns clip/project validation, subtitle parsing and structured Gemini analysis. Android APIs provide file grants, playback, Room persistence, Keystore storage, Media3 effects/export, WorkManager, notifications and sharing.

Media bytes are never stored in Room. Schema migrations preserve projects and export history. Caption selection grounds ranges and text; sampled images inform a static crop, not a full audiovisual review or speaker tracking. Review results locally. AI analysis requires provider availability; export speed and codec support depend on the device. The requested 1080×1920 H.264 bitrate is 12 Mbps and AAC is 192 kbps; encoding cannot recover detail absent from the source. Speed improvements and new workflow quality need measurement on a physical device.

The combined app is distributed under [GPLv3](app/src/main/assets/third-party/NewPipe-LICENSE.txt). The original code retains its [MIT license](LICENSE) and Hooky contributor notice. See the [third-party notices](app/src/main/assets/third-party/NOTICE.txt). The signed APK, matching app source and unmodified [NewPipeExtractor v0.27.1](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1) source are available together on the [release page](https://github.com/pranav256/pivocut-android/releases).
