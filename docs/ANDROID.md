# YourTube for Android phones

The Android phone source includes native playback for files selected in Android's file picker, without broad storage permission. It also includes experimental browser-based YouTube sign-in, identity selection, and read-only History for the selected identity. See [Android sign-in acceptance](ANDROID-SIGN-IN.md) for account-owner testing. These are source capabilities, not a claim about an installed or published Android version.

## Build and verify

Use JDK 17 or newer and Android SDK Platform 36. The Gradle wrapper pins the tooling. Android application ID: `com.everyonesoftware.yourtube`; minimum API 26.

```sh
bash apps/android/gradlew -p apps/android :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb -s <task-owned-serial> install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
adb -s <task-owned-serial> install -r apps/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s <task-owned-serial> shell am instrument -w -r com.everyonesoftware.yourtube.test/androidx.test.runner.AndroidJUnitRunner
```

Require a successful JUnit result, not only a zero `adb` exit code. The test APK packages the existing synthetic H.264/AAC DASH tracks; the application APK does not. The tests cover first rendered frame, selection of both tracks, clock advancement, paused seek and resume, plus player release on backgrounding and paused return at the checkpoint. They do not exercise a YouTube watch URL, physical speaker output, or activity recreation. A development APK is not the public release identity.

## Next acceptance gates

1. Verify browser consent, identity selection, restoration, and read-only History (including refresh and paging) with the account owner. Next, port read-only Home, Subscriptions (including channel filters), Likes, and Playlists. Keep private feed search local to loaded rows; public Home search and link lookup use a separate credential-free transport.
2. Pass validated public video IDs to credential-free resolution, attach only resolver-owned resources to the native player, and test public playback on a real phone. Preserve the signed-URL, redirect, range, cancellation, and sanitized-error boundaries. Then add resume, quality and speed, captions, and chapter/seek previews as supported by native playback. Local file playback remains available without an account.
3. Add explicit Like, playlist, and subscription changes only after validating selected-identity scope and readback. Verify playback History reporting separately; playback and read-only browsing must not depend on reporting. Extend account management to multiple saved logins and identity preferences.
4. Port media export and Downloads using Android's file APIs and native lifecycle. Establish a verified Android release feed and update flow without reusing the Windows feed or Windows FFmpeg setup. Android TV remains a separate platform and acceptance target.

## CI artifact (not a public release)

The main **Build and release** workflow calls the pinned `workflows-common` Android job. It runs Android lint, compiles the instrumentation APK, and packages a release-variant **unsigned** APK. On pushes it compares Android sources, build tooling, the main workflow, and the shared playback fixture with the newest ancestral source found in the ten most recent successful main workflow runs that had an exact, non-expired Android artifact. If no baseline qualifies, it builds. Manual dispatch always selects Android. Use **Re-run failed jobs** to retry a failed CI build. The Windows publisher does not download or publish Android artifacts.

Normal CI retains `android-unsigned-<source-sha>` with `YourTube-0.1.<run number>-unsigned.apk`, its checksum, and `build.json`. That artifact is for validation, not installation, and ordinary runs receive no signing secrets. CI compiles the emulator tests but does not execute them.

For a signed candidate, dispatch **Build and release** on `main` with `sign_android=true`. Retrieve `android-signed-<source-sha>` from that exact successful run. Verify the source, package, version, checksum, and expected signer (repository variable `ANDROID_SIGNING_CERT_SHA256`), and install and launch that exact APK before publishing. This dispatch stages a candidate only; it does not automatically publish. Publish verified APKs as full releases and retain links to the existing Windows downloads when an Android release becomes Latest.
