# Tuber for Android phones

The Android phone source includes experimental browser-based YouTube sign-in, identity selection, and separate read-only Home and History feeds for the selected identity. The native bottom bar is **Home → Subscriptions → History**. Home uses the same YouTube TV recommendations feed as Windows. Swipe across **Recommended**, **Shorts**, and other shelves when supplied, and scroll vertically between shelves. Home loads more rows automatically at the bottom when available. If a page fails, use **Retry loading more rows**. Home never substitutes History for recommendations. History keeps compact rows, local search, and manual paging. Pull down at the top of either feed to refresh it. Video cards show relative publication ages when available, not when you watched them. Use the top-right gear to open **Settings → Account** to switch identities or sign out. Subscriptions has an explicit unavailable state until the Android feed is ported. See [Android sign-in acceptance](ANDROID-SIGN-IN.md) for account-owner testing.

Home, Shorts, History (including search results), Now playing, and the mini player show publication age when known. If the feed omits it, visible cards and the player can look up the date on YouTube using only the video ID, without account credentials, cookies, search terms, or watch progress. Dates stay in memory; unavailable dates are omitted.

Home and History cards open **Now playing** inside Tuber. This first playback slice supports on-demand videos with directly available H.264/AAC tracks. Resolution sends the selected video ID without account tokens or browser cookies; signed media URLs stay in memory. It uses an unsupported YouTube interface, so some videos and networks will be unavailable. The player offers **Retry** and **Open in YouTube** on failure, without automatically opening another app. Playback does not report watch activity to YouTube History.

Tap the picture to play or pause in portrait or windowed landscape. The paused picture shows skip controls, and the timeline stays along the bottom of the video while playing. In portrait, the current chapter and four controls sit below the picture, above the title, channel and description. **Playback speed**, **Video quality**, and **Closed captioning** each open a flyout next to their button, to the left of **Share**. The chapter pill opens a scrollable list without pausing; choosing a chapter seeks the same player and closes the list. Descriptions and creator chapters come from the existing validated public player response. Missing chapters leave an ordinary timeline; Tuber does not discover YouTube’s automatic chapters. Quality and captions use tracks already available to Media3; the current public resolver supplies one video rendition and does not fetch YouTube caption tracks. **Share** opens Android’s share sheet with the canonical YouTube link.

The hamburger button opens a **Playback progress** flyout with per-attempt native startup timings; the **×** dismisses the video and returns to the previous screen. Windowed landscape centers the picture and keeps Android system bars visible. Tap **Fullscreen** for the Windows-style dock: the seek bar is above the transport, play/volume/time sit on the left, and actions on the right. The bottom-right button exits fullscreen without replacing the player. **Like**, **Save**, and **Download** remain unavailable.

**Continue without signing in** on Welcome still opens the local player, which plays files selected in Android's file picker without broad storage permission. Close releases the player. As before, leaving the app releases playback and returns paused at the checkpoint during the same activity lifetime. The illustrated Windows-parity features in the [Android study](../mockups/android-client-study/index.html) are design targets, not Android release claims.

Open **Settings → Appearance theme** from the top-right gear. **Root Cellar** is the default and **Ember Yam** is the alternate. Changes apply immediately inside Tuber without restarting the activity or replacing playback, account, or History state. The choice is stored on the phone, independently of sign-in. The Android launcher also gets the matching adaptive icon; some launchers take a moment to refresh or require re-adding a pinned home-screen icon. The application ID, production signing identity, and existing account storage stay the same.

**Settings → Current Version** shows the running APK’s version. Tuber checks the Android entry of its public release index in the background on launch. If GitHub asks Tuber to wait, background checks honor that delay across launches, up to one day; **Check for updates** remains available. Neither action contacts YouTube or downloads an APK. For a newer build, **Download Android update** fetches the APK and verifies its size, checksum, package, version, and signing identity. **Install Android update** is a separate action. If Android asks you to allow installs from Tuber, return to Tuber and tap **Install Android update** again. Android asks you to confirm the install. **Open Android release** still opens the selected Android tag on GitHub.

## Build and verify

Use JDK 17 or newer and Android SDK Platform 36. The Gradle wrapper pins the tooling. Android application ID: `com.everyonesoftware.yourtube`; minimum API 26.

Gradle resolves Android Common `updates-ui:0.1.15`, its transitive `apk-transfer:0.1.15` dependency, and `launcher-icons:0.1.15` from its public Maven feed. To override the default feed, set `ANDROID_COMMON_MAVEN_MIRROR` to a public HTTPS mirror. Gradle scopes that mirror to those three modules in both local and CI builds.

```sh
bash apps/android/gradlew -p apps/android :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb -s <task-owned-serial> install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
adb -s <task-owned-serial> install -r apps/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s <task-owned-serial> shell am instrument -w -r com.everyonesoftware.yourtube.test/androidx.test.runner.AndroidJUnitRunner
```

Require a successful JUnit result, not only a zero `adb` exit code. The test APK packages the existing synthetic H.264/AAC DASH tracks; the application APK does not. Playback tests cover first rendered frame, selection of both tracks, clock advancement, paused seek and resume, plus player release on backgrounding and paused return at the checkpoint. Appearance tests check the launcher label, persistence across relaunch, and a live switch with the same advancing native player and the same signed-in History view. These fixtures do not authenticate a real YouTube account or prove a production-signed upgrade. A development APK is not the public release identity.

For an optional live provider check, add `-e publicPlayback true -e class 'com.everyonesoftware.yourtube.SignInFlowTest#publicVideoLivePlayback'` to the instrumentation command before the runner name. This uses a test Home card and the real public resolver and player; it is not a release gate or proof of real account access.

## Next acceptance gates

1. Verify browser consent, identity selection, restoration, and the read-only Home and History feeds (including refresh and paging) with the account owner. Next, port Subscriptions (including channel filters), Likes, and Playlists. Keep private feed search local to loaded rows; future public Home search and link lookup should use a separate credential-free transport.
2. Verify public playback, available creator chapters, and audible sound on a physical phone. Then add watch-progress resume, expanded quality selection, captions, and seek previews as supported by native playback. Local file playback remains available without an account.
3. Add explicit Like, playlist, and subscription changes only after validating selected-identity scope and readback. Verify playback History reporting separately; playback and read-only browsing must not depend on reporting. Extend account management to multiple saved logins and identity preferences.
4. Port media export and Downloads using Android's file APIs and native lifecycle. Android TV remains a separate platform and acceptance target.

## Android releases

The main **Build and release** workflow calls the pinned `workflows-common` Android build. It compares Android sources, build tooling, the main workflow, and the shared playback fixture with the source of the newest verified public Android APK. A missing or unverified baseline selects a build. A docs-only push or dispatch does not rebuild an unchanged platform.

For the trusted `main` branch, the Android job runs lint and the native fixture suite. It signs the release APK with the existing production key and installs and launches that exact APK on an API 29 emulator before staging the APK, checksum, and `build.json` as `android-signed-<source-sha>`. The emulator checks do not use a real YouTube account.

The serialized release job independently verifies the signed artifact and its provenance and publishes it as a full GitHub release (`v0.1.N-android` for Android-only releases). For new releases, `N` is the full Git commit count reachable from the built source SHA, including merged commits; older published versions retain their original run-based numbers. The job reads the uploaded bytes back before promotion and retains links to the existing Windows downloads. It never replaces published binaries. Use **Re-run failed jobs** to retry the same build or release; check the exact release tag and downloads rather than assuming an Actions artifact is public.
