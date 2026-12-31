# Pivocut Android

In the full Pivocut workspace, read [the shared guide](../AGENTS.md) once and use [the current handoff](../TODO.md#current-handoff) for planned work. If those files are absent in a standalone clone, follow the current request and the local checks below. Run commands here from this repo root. Protect unrelated edits.

## Follow one job

- Start at `app/src/main/java/dev/pivocut/android/`. `ui/PivocutApp.kt` handles imports, Make clips, project restoration and Exports. `ui/StudioWelcome.kt` handles link retries. Check both local files and links.
- Follow `integration/MakeClipsWorker.kt` through `source/LinkImporter.kt`, `integration/AutomaticCaptions.kt`, `integration/GeminiPivocutAnalyzer.kt` and `media/MediaExportWorker.kt`. `media/MediaExporter.kt` encodes the file. Check publication, reopening and playback as separate steps.
- Compare `storage/JobRecord.kt` and `JobDao.kt` with WorkManager by job tag. Check unique studio work and the serial export chain. An export waiting on another clip can be legitimately blocked. The queue can return worker success for an individual failed clip so later clips still run. Inspect the database result and output URI. WorkManager prunes finished nodes. Compare the worker IDs before and after reuse and check the saved URI, bytes and edit settings. A finished job can have no remaining scheduler history.
- For read-only device checks, take a consistent snapshot of each database with its `-wal` file when present. The WAL has its own header. Filtering it by the main database header can hide recent job updates.
- Preserve explicit cancellation, partial results and scoped source permissions. Validate a relink with the temporary picker grant before retaining access. Check both the rejected file and the restored original after a restart. Distinguish a missing worker, scheduled retry, interrupted process, expired grant and missing file. Validate any reused transcript or selection against its inputs. Keep Room migrations in `storage/PivocutDatabase.kt` and exercise the old database when changing storage.
- Preserve the legacy classes under `dev.hooky.android`: WorkManager stores worker class names, and existing launcher and notification components must still resolve. Keep application IDs, `hooky.db`, preference names, keystore alias, queue/channel IDs and FileProvider authority/root names stable. New exports use Pivocut folders; old Hooky exports and encoded staging files remain readable without moving them.

## Check the change

- Use the existing local `Hooky34` Android 14 emulator for routine agent-run checks. Start it on demand and continue there when the owner's phone is unavailable. The AVD home is `C:/Users/Pranav/.codex/tooling/hooky-android/avd` and the SDK is the adjacent `android-sdk` directory. Keep the baseline intact with `-read-only -no-window -no-snapshot -port 5582`; run the emulator in a managed shell session. Use T3 Device tools and the returned bound command for app launches and UI. The owner's Xiaomi also has remembered Wi-Fi pairing with this PC. Reuse it when available without requesting a new code unless pairing was actually revoked. Android 14 can disable wireless debugging after network changes or reboot, so physical-device availability must not block routine checks.

Use JDK 17, Android SDK 35 and Build Tools 35.0.0 for this checkout. Check [the build file](app/build.gradle.kts) and [CI](.github/workflows/android.yml) when versions change. On Windows use the wrapper below, or `./gradlew` on Unix.

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:assembleDebugAndroidTest :app:lintDebug
```

- Start with the matching test class. Device tests include `MediaExportQueueTest` and `StorageRoundTripTest` in `app/src/androidTest/`. Building an instrumentation APK does not execute it. Use `:app:connectedDebugAndroidTest` only on a disposable device with no other targets attached. Use isolated projects, fake requests and a private test queue for interruptions.
- For a release candidate, run `:app:testReleaseUnitTest :app:lintRelease :app:assembleRelease` and exercise the signed candidate on a real device. Gradle produces an unsigned release here unless separately configured. Keep signing material outside the repo.
- Debug uses `dev.hooky.android`. Public release uses `dev.hooky.android.studio` with separate storage. For an authorized in-place update verify serial, package, compatible signer and version code first. Record a baseline of projects, settings presence and output access. Use `adb -s <serial> install -r <apk>` only on the matching target. Never uninstall or clear user data to resolve a mismatch. Reopen and check retained data and playable exports afterward.
- Preserve [third-party notices](app/src/main/assets/third-party/NOTICE.txt), [distribution instructions](README.md) and the user's control of physical devices. Never print a Gemini key or copy real app data into fixtures.
